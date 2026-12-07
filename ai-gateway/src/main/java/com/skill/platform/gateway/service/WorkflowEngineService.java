package com.skill.platform.gateway.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.skill.platform.gateway.common.BizException;
import com.skill.platform.gateway.common.ErrorCode;
import com.skill.platform.gateway.common.Ids;
import com.skill.platform.gateway.dal.entity.Agent;
import com.skill.platform.gateway.dal.entity.AppKey;
import com.skill.platform.gateway.dal.entity.Execution;
import com.skill.platform.gateway.dal.entity.ModelCall;
import com.skill.platform.gateway.dal.entity.WorkflowDefinition;
import com.skill.platform.gateway.dal.entity.WorkflowNodeRun;
import com.skill.platform.gateway.dal.entity.WorkflowRun;
import com.skill.platform.gateway.dal.mapper.AppKeyMapper;
import com.skill.platform.gateway.dal.mapper.ExecutionMapper;
import com.skill.platform.gateway.dal.mapper.ModelCallMapper;
import com.skill.platform.gateway.dal.mapper.WorkflowDefinitionMapper;
import com.skill.platform.gateway.dal.mapper.WorkflowNodeRunMapper;
import com.skill.platform.gateway.dal.mapper.WorkflowRunMapper;
import com.skill.platform.gateway.security.CallerContext;
import com.skill.platform.gateway.service.AgentDtos.AgentExecuteRequest;
import com.skill.platform.gateway.service.WorkflowDtos.Graph;
import com.skill.platform.gateway.service.WorkflowDtos.NodeRunView;
import com.skill.platform.gateway.service.WorkflowDtos.RunRequest;
import com.skill.platform.gateway.service.WorkflowDtos.RunView;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 画布编排引擎（V3.1，自研轻量——零新增部署组件）：
 * DAG 状态机落 MySQL，tick 周期推进；AGENT 节点 = 一次既有受理（五关全复用）；
 * INTENT 节点 = 内置意图识别（引擎直调模型网关，同步执行）；
 * 条件边（condition.intent，支持通配 *）= 自动路由。
 *
 * <p>并发不变量：节点状态迁移一律条件更新（WHERE status=期望值），tick 与同步推进
 * 可并发，双消费由条件更新消化（对齐受理侧防双消费哲学）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkflowEngineService {

    /** 引擎受理用的系统 AppKey（五关：限流/冻结挂此账户；缺失时 AGENT 节点失败并明示） */
    @Value("${skill-platform.workflow.system-appkey:sk-workflow-system}")
    private String systemAppKeyId;

    /** INTENT 节点默认模型 alias（节点 config.alias 可覆盖） */
    @Value("${skill-platform.workflow.intent-alias:llm-text}")
    private String defaultIntentAlias;

    private final WorkflowRunMapper runMapper;
    private final WorkflowNodeRunMapper nodeMapper;
    private final WorkflowDefinitionMapper definitionMapper;
    private final ExecutionMapper executionMapper;
    private final ModelCallMapper modelCallMapper;
    private final AppKeyMapper appKeyMapper;
    private final AgentService agentService;
    private final com.skill.platform.gateway.service.SysConfigService sysConfigService;
    private final AgentExecuteService agentExecuteService;
    private final ExecutionQueryService executionQueryService;
    private final IntentModelClient intentModelClient;
    private final com.googlecode.aviator.AviatorEvaluatorInstance aviator = com.googlecode.aviator.AviatorEvaluator.getInstance();
    private final com.skill.platform.gateway.dal.mapper.AgentVersionMapper agentVersionMapper;
    private final com.skill.platform.gateway.remote.RemoteAgentExecutionService remoteExecutionService;
    private final McpGatewayService mcpGatewayService;
    private final PromptSanitizer promptSanitizer;

    // ------------------------------------------------------------------
    // 触发与查询
    // ------------------------------------------------------------------

    /** 触发运行：仅已发布编排；建 run + 全节点 PENDING，START 立即完成，同步推进一轮 */
    public RunView start(String workflowCode, RunRequest request, String operator) {
        WorkflowDefinition definition = definitionMapper.selectOne(
                new LambdaQueryWrapper<WorkflowDefinition>()
                        .eq(WorkflowDefinition::getWorkflowCode, workflowCode).last("LIMIT 1"));
        if (definition == null) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "编排不存在: " + workflowCode);
        }
        if (definition.getStatus() == null || definition.getStatus() != WorkflowDefinition.STATUS_PUBLISHED) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "编排未发布（草稿/停用不可运行）: " + workflowCode);
        }
        Graph graph = parseGraph(definition.getGraph());

        String runId = Ids.next("run_");
        WorkflowRun run = new WorkflowRun();
        run.setRunId(runId);
        run.setWorkflowId(definition.getId());
        run.setWorkflowCode(workflowCode);
        run.setGraphSnapshot(definition.getGraph());
        run.setInstructions(request == null ? null : request.instructions());
        run.setWfContext("{}");
        run.setStatus(WorkflowRun.STATUS_RUNNING);
        run.setTriggeredBy(operator);
        runMapper.insert(run);

        int seq = 0;
        for (Graph.Node node : graph.nodes()) {
            WorkflowNodeRun nodeRun = new WorkflowNodeRun();
            nodeRun.setRunId(runId);
            nodeRun.setNodeKey(node.key());
            nodeRun.setNodeType(node.type());
            nodeRun.setNodeName(node.name());
            nodeRun.setAgentCode(node.config() == null ? null : node.config().agentCode());
            nodeRun.setStatus(WorkflowNodeRun.STATUS_PENDING);
            nodeRun.setSeq(seq++);
            nodeRun.setAttempts(0);
            nodeMapper.insert(nodeRun);
        }
        // START 直接完成（受理即触发）
        markStatus(runId, "START", WorkflowNodeRun.STATUS_PENDING, WorkflowNodeRun.STATUS_SUCCEEDED,
                null, null);
        advance(runId);
        return runView(runId);
    }

    /** 运行列表（后管筛选；workflowCode 可选） */
    public com.skill.platform.gateway.service.WorkflowDtos.RunPage runs(String workflowCode,
                                                                        int pageNo, int pageSize) {
        LambdaQueryWrapper<WorkflowRun> wrapper = new LambdaQueryWrapper<>();
        if (workflowCode != null && !workflowCode.isBlank()) {
            wrapper.eq(WorkflowRun::getWorkflowCode, workflowCode);
        }
        wrapper.orderByDesc(WorkflowRun::getId);
        var page = runMapper.selectPage(
                new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(
                        Math.max(pageNo, 1), Math.min(Math.max(pageSize, 1), 100)), wrapper);
        List<RunView> items = page.getRecords().stream()
                .map(r -> new RunView(r.getRunId(), r.getWorkflowCode(), r.getStatus(),
                        r.getInstructions(), r.getErrorMessage(), r.getTriggeredBy(),
                        r.getCreatedAt() == null ? null : r.getCreatedAt().toString(),
                        r.getFinishedAt() == null ? null : r.getFinishedAt().toString(),
                        List.of())).toList();
        return new com.skill.platform.gateway.service.WorkflowDtos.RunPage(
                page.getTotal(), page.getCurrent(), page.getSize(), items);
    }

    /** 运行详情（画布实时点亮数据源） */
    public RunView runView(String runId) {
        WorkflowRun run = mustGetRun(runId);
        List<NodeRunView> nodes = nodeMapper.selectList(new LambdaQueryWrapper<WorkflowNodeRun>()
                        .eq(WorkflowNodeRun::getRunId, runId).orderByAsc(WorkflowNodeRun::getId))
                .stream().map(WorkflowEngineService::toNodeView).toList();
        return new RunView(run.getRunId(), run.getWorkflowCode(), run.getStatus(),
                run.getInstructions(), run.getErrorMessage(), run.getTriggeredBy(),
                run.getCreatedAt() == null ? null : run.getCreatedAt().toString(),
                run.getFinishedAt() == null ? null : run.getFinishedAt().toString(), nodes);
    }

    /** 终止运行：RUNNING 的 AGENT 节点走管理台强制终止链路；PENDING 节点 SKIPPED */
    public RunView cancel(String runId) {
        WorkflowRun run = mustGetRun(runId);
        if (WorkflowRun.STATUS_RUNNING.equals(run.getStatus())) {
            int updated = runMapper.update(null, new LambdaUpdateWrapper<WorkflowRun>()
                    .eq(WorkflowRun::getRunId, runId)
                    .eq(WorkflowRun::getStatus, WorkflowRun.STATUS_RUNNING)
                    .set(WorkflowRun::getStatus, WorkflowRun.STATUS_CANCELLED)
                    .set(WorkflowRun::getFinishedAt, LocalDateTime.now()));
            if (updated == 1) {
                for (WorkflowNodeRun node : liveNodes(runId)) {
                    if (WorkflowNodeRun.STATUS_RUNNING.equals(node.getStatus())
                            && node.getTaskId() != null) {
                        try {
                            executionQueryService.forceCancelForAdmin(node.getTaskId());
                        } catch (Exception e) {
                            log.warn("cancel node execution failed: run={}, task={}", runId,
                                    node.getTaskId(), e);
                        }
                    }
                    if (WorkflowNodeRun.STATUS_PENDING.equals(node.getStatus())
                            || WorkflowNodeRun.STATUS_RUNNING.equals(node.getStatus())) {
                        markStatus(runId, node.getNodeKey(), node.getStatus(),
                                WorkflowNodeRun.STATUS_SKIPPED, "run 已终止", null);
                    }
                }
            }
        }
        return runView(runId);
    }

    // ------------------------------------------------------------------
    // 状态机核心
    // ------------------------------------------------------------------

    /**
     * 推进一个 run：循环直至无状态变化（同步级联）。幂等——
     * 节点迁移全为条件更新，重复调用安全。
     */
    public void advance(String runId) {
        WorkflowRun run = mustGetRun(runId);
        if (!WorkflowRun.STATUS_RUNNING.equals(run.getStatus())) {
            return;
        }
        Graph graph = parseGraph(run.getGraphSnapshot());
        boolean changed = true;
        while (changed) {
            changed = advanceOnce(runId, graph);
        }
        finalizeIfDone(runId, graph);
        syncContext(runId);
    }

    /** 将所有节点输出合并到 wf_context 字段（下游模板/条件可引用） */
    private void syncContext(String runId) {
        try {
            List<WorkflowNodeRun> nodes = liveNodes(runId);
            Map<String, Object> ctx = new HashMap<>();
            for (WorkflowNodeRun node : nodes) {
                if (node.getOutput() != null && !node.getOutput().isBlank()) {
                    try {
                        ctx.put(node.getNodeKey(), JsonCodec.tree(node.getOutput()));
                    } catch (Exception ignore) {
                        ctx.put(node.getNodeKey(), node.getOutput());
                    }
                }
            }
            runMapper.update(null, new LambdaUpdateWrapper<WorkflowRun>()
                    .eq(WorkflowRun::getRunId, runId)
                    .set(WorkflowRun::getWfContext, JsonCodec.write(ctx)));
        } catch (Exception e) {
            log.debug("syncContext failed: run={}", runId, e);
        }
    }

    /**
     * 引擎 tick：推进所有在途 run + 远程任务超时清扫（零新增组件的调度方式）。
     * 多实例安全：节点状态迁移全为条件更新（WHERE status=期望值），
     * 多实例并发 tick 由条件更新互斥——先到者胜，后到者 return false。无需分布式锁。
     */
    @Scheduled(fixedDelayString = "${skill-platform.workflow.tick-ms:3000}")
    public void tick() {
        List<WorkflowRun> running = runMapper.selectList(new LambdaQueryWrapper<WorkflowRun>()
                .eq(WorkflowRun::getStatus, WorkflowRun.STATUS_RUNNING)
                .orderByAsc(WorkflowRun::getId).last("LIMIT 50"));
        for (WorkflowRun run : running) {
            try {
                advance(run.getRunId());
            } catch (Exception e) {
                log.error("workflow tick advance failed: run={}", run.getRunId(), e);
            }
        }
        sweepRemoteTimeouts();
    }

    /** 远程任务超时清扫：RUNNING 且 started_at 早于 (now - timeout) 的 MCP 任务强制失败（触发节点推进） */
    private void sweepRemoteTimeouts() {
        List<Execution> stale = executionMapper.selectList(new LambdaQueryWrapper<Execution>()
                .eq(Execution::getStatus, Execution.STATUS_RUNNING)
                .eq(Execution::getPackageSha256,
                        com.skill.platform.gateway.remote.RemoteAgentExecutionService
                                .REMOTE_PACKAGE_SENTINEL)
                .isNotNull(Execution::getStartedAt)
                .lt(Execution::getStartedAt, LocalDateTime.now().minusMinutes(1))
                .last("LIMIT 50"));
        for (Execution execution : stale) {
            long timeoutMs = 120_000L;
            try {
                JsonNode snapshot = JsonCodec.treeOrEmpty(execution.getOutputConfigSnapshot());
                if (snapshot.path("timeoutSeconds").isNumber()) {
                    timeoutMs = snapshot.path("timeoutSeconds").asLong() * 1000L;
                }
            } catch (Exception ignore) {
                // 默认超时
            }
            LocalDateTime deadline = execution.getStartedAt()
                    .plusSeconds(Math.max(timeoutMs / 1000, 10));
            if (LocalDateTime.now().isAfter(deadline)) {
                log.warn("remote execution sweep timeout: task={}, startedAt={}",
                        execution.getTaskId(), execution.getStartedAt());
                remoteExecutionService.failTimeout(execution.getTaskId(), timeoutMs);
            }
        }
    }

    /** 单轮推进：收割 RUNNING 的 AGENT 节点 + 触发就绪的 PENDING 节点。返回是否有变化。 */
    private boolean advanceOnce(String runId, Graph graph) {
        boolean changed = false;
        List<WorkflowNodeRun> nodes = liveNodes(runId);
        Map<String, WorkflowNodeRun> byKey = new HashMap<>();
        for (WorkflowNodeRun node : nodes) {
            byKey.put(node.getNodeKey(), node);
        }

        // 1) 收割：RUNNING 的 AGENT 节点 → execution 终态
        for (WorkflowNodeRun node : nodes) {
            if (!WorkflowNodeRun.STATUS_RUNNING.equals(node.getStatus())
                    || !WorkflowNodeRun.TYPE_AGENT.equals(node.getNodeType())
                    || node.getTaskId() == null) {
                continue;
            }
            Execution execution = executionMapper.selectOne(new LambdaQueryWrapper<Execution>()
                    .eq(Execution::getTaskId, node.getTaskId()).last("LIMIT 1"));
            if (execution == null || !Execution.isTerminal(execution.getStatus())) {
                continue;
            }
            changed = true;
            switch (execution.getStatus()) {
                case Execution.STATUS_SUCCEEDED -> {
                    String output = agentOutput(execution);
                    markStatus(runId, node.getNodeKey(), WorkflowNodeRun.STATUS_RUNNING,
                            WorkflowNodeRun.STATUS_SUCCEEDED, null, output);
                }
                case Execution.STATUS_CANCELLED ->
                        markStatus(runId, node.getNodeKey(), WorkflowNodeRun.STATUS_RUNNING,
                                WorkflowNodeRun.STATUS_SKIPPED, "任务被取消", null);
                default -> markStatus(runId, node.getNodeKey(), WorkflowNodeRun.STATUS_RUNNING,
                        WorkflowNodeRun.STATUS_FAILED,
                        execution.getErrorMessage() == null ? execution.getErrorCode()
                                : execution.getErrorMessage(), null);
            }
        }
        if (changed) {
            nodes = liveNodes(runId);
            byKey.clear();
            for (WorkflowNodeRun node : nodes) {
                byKey.put(node.getNodeKey(), node);
            }
        }

        // 2) 触发：PENDING 节点就绪判定（条件边 = 自动路由）
        for (WorkflowNodeRun node : nodes) {
            if (!WorkflowNodeRun.STATUS_PENDING.equals(node.getStatus())) {
                continue;
            }
            Readiness readiness = readinessOf(node, graph, byKey);
            switch (readiness.kind) {
                case BLOCKED -> {
                    markStatus(runId, node.getNodeKey(), WorkflowNodeRun.STATUS_PENDING,
                            WorkflowNodeRun.STATUS_SKIPPED, readiness.reason, null);
                    changed = true;
                }
                case READY -> {
                    if (executeNode(runId, node, graph, byKey)) {
                        changed = true;
                    }
                }
                default -> { /* WAITING：等上游 */ }
            }
        }
        return changed;
    }

    private enum Kind { READY, WAITING, BLOCKED }

    private record Readiness(Kind kind, String reason) {
    }

    /**
     * 就绪判定：FAILED 上游 → BLOCKED（失败传播）；上游在途 → WAITING；
     * 全部上游就绪且至少一条入边激活 → READY；无一激活 → BLOCKED。
     * SKIPPED 上游（路由未选中/上游失败传播的跳过）= 不参与汇聚——不激活不阻塞；
     * 若最终无任何激活边，本节点随之 SKIPPED（跳过级联）。
     */
    private Readiness readinessOf(WorkflowNodeRun node, Graph graph,
                                  Map<String, WorkflowNodeRun> byKey) {
        List<Graph.Edge> incoming = graph.edges().stream()
                .filter(e -> e.to().equals(node.getNodeKey())).toList();
        if (incoming.isEmpty()) {
            return new Readiness(Kind.READY, null); // START 或悬空节点（校验已保证 START 到 END 可达）
        }
        boolean anyBlocked = false;
        boolean anyWaiting = false;
        boolean anyActive = false;
        String inactiveNote = null;
        for (Graph.Edge edge : incoming) {
            WorkflowNodeRun pred = byKey.get(edge.from());
            if (pred == null) {
                return new Readiness(Kind.BLOCKED, "上游节点缺失: " + edge.from());
            }
            boolean conditional = edge.condition() != null && edge.condition().intent() != null;
            switch (pred.getStatus()) {
                case WorkflowNodeRun.STATUS_SUCCEEDED -> {
                    if (conditional && !conditionMatches(edge.condition().intent(), pred)) {
                        inactiveNote = "条件不命中: %s（来自 %s）"
                                .formatted(edge.condition().intent(), edge.from());
                    } else {
                        anyActive = true;
                    }
                }
                case WorkflowNodeRun.STATUS_FAILED -> anyBlocked = true;
                case WorkflowNodeRun.STATUS_SKIPPED -> {
                    // 不参与：不激活不阻塞（跳过级联由「无激活边 → SKIPPED」完成）
                }
                default -> anyWaiting = true;
            }
        }
        if (anyBlocked) {
            return new Readiness(Kind.BLOCKED, "上游分支失败");
        }
        if (anyWaiting) {
            return new Readiness(Kind.WAITING, null);
        }
        if (anyActive) {
            return new Readiness(Kind.READY, null);
        }
        return new Readiness(Kind.BLOCKED,
                (inactiveNote == null ? "上游均未参与（跳过级联）" : inactiveNote)
                        + "（可增设 * 兜底边）");
    }

    /** 条件匹配：pred 输出 JSON 的 intent 字段 == 条件值；通配 * = 仅当未命中任何候选（unknown/缺失）时兜底 */
    private boolean conditionMatches(String conditionIntent, WorkflowNodeRun pred) {
        JsonNode output = JsonCodec.treeOrEmpty(pred.getOutput());
        String intent = output.path("intent").asText(null);
        if ("*".equals(conditionIntent)) {
            return intent == null || "unknown".equals(intent);
        }
        return conditionIntent.equals(intent);
    }

    /** 执行就绪节点：先条件更新占位（防 tick 与同步推进双提交），再按类型分派 */
    private boolean executeNode(String runId, WorkflowNodeRun node, Graph graph,
                                Map<String, WorkflowNodeRun> byKey) {
        String running = WorkflowNodeRun.STATUS_RUNNING;
        boolean occupied = switch (node.getNodeType()) {
            // START/END 无外部副作用，直接落终态
            case WorkflowNodeRun.TYPE_START, WorkflowNodeRun.TYPE_END ->
                    markStatus(runId, node.getNodeKey(), WorkflowNodeRun.STATUS_PENDING,
                            WorkflowNodeRun.STATUS_SUCCEEDED, null, null);
            case WorkflowNodeRun.TYPE_INTENT, WorkflowNodeRun.TYPE_TOOL,
                    WorkflowNodeRun.TYPE_LLM, WorkflowNodeRun.TYPE_CODE ->
                    markStatus(runId, node.getNodeKey(), WorkflowNodeRun.STATUS_PENDING, running,
                            null, null);
            case WorkflowNodeRun.TYPE_AGENT ->
                    markStatus(runId, node.getNodeKey(), WorkflowNodeRun.STATUS_PENDING, running,
                            null, null);
            default -> false;
        };
        if (!occupied) {
            return false; // 已被并发 tick 推进
        }
        switch (node.getNodeType()) {
            case WorkflowNodeRun.TYPE_START, WorkflowNodeRun.TYPE_END -> { /* 已落终态 */ }
            case WorkflowNodeRun.TYPE_INTENT -> executeIntent(runId, node, graph);
            case WorkflowNodeRun.TYPE_TOOL -> executeToolNode(runId, node, graph, byKey);
            case WorkflowNodeRun.TYPE_LLM -> executeLlmNode(runId, node, graph, byKey);
            case WorkflowNodeRun.TYPE_CODE -> executeCodeNode(runId, node, graph, byKey);
            case WorkflowNodeRun.TYPE_AGENT -> submitAgent(runId, node, graph, byKey);
            default -> markStatus(runId, node.getNodeKey(), running,
                    WorkflowNodeRun.STATUS_FAILED, "未知节点类型: " + node.getNodeType(), null);
        }
        return true;
    }

    // ------------------------------------------------------------------
    // TOOL：MCP 工具直调（经注册中心网关代理，同步）
    // ------------------------------------------------------------------

    private void executeToolNode(String runId, WorkflowNodeRun node, Graph graph,
                                 Map<String, WorkflowNodeRun> byKey) {
        Graph.Node definition = graphNode(graph, node.getNodeKey());
        String serverCode = definition == null || definition.config() == null
                ? null : definition.config().serverCode();
        String toolName = definition == null || definition.config() == null
                ? null : definition.config().toolName();
        if (serverCode == null || toolName == null) {
            markStatus(runId, node.getNodeKey(), WorkflowNodeRun.STATUS_RUNNING,
                    WorkflowNodeRun.STATUS_FAILED, "节点未绑定 MCP 工具", null);
            return;
        }
        WorkflowRun run = mustGetRun(runId);
        String instructions = renderInstructions(definition, run, byKey);
        try {
            long timeoutMs = 60_000L;
            com.skill.platform.gateway.remote.McpHttpClient.McpResult result = mcpGatewayService.invoke(
                    serverCode, toolName, instructions, null, timeoutMs, null);
            if (result.isError()) {
                markStatus(runId, node.getNodeKey(), WorkflowNodeRun.STATUS_RUNNING,
                        WorkflowNodeRun.STATUS_FAILED,
                        "工具返回错误: " + truncate(result.text(), 300), null);
            } else {
                markStatus(runId, node.getNodeKey(), WorkflowNodeRun.STATUS_RUNNING,
                        WorkflowNodeRun.STATUS_SUCCEEDED, null, JsonCodec.write(java.util.Map.of(
                                "serverCode", serverCode, "tool", toolName,
                                "text", truncate(result.text(), 800))));
            }
        } catch (Exception e) {
            log.error("tool node failed: run={}, node={}", runId, node.getNodeKey(), e);
            markStatus(runId, node.getNodeKey(), WorkflowNodeRun.STATUS_RUNNING,
                    WorkflowNodeRun.STATUS_FAILED, "工具调用失败: " + truncate(
                            e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), 200),
                    null);
        }
    }

    // ------------------------------------------------------------------
    // LLM：轻量模型调用节点（system+user prompt 模板，{{上游}} 插值）
    // ------------------------------------------------------------------

    private void executeLlmNode(String runId, WorkflowNodeRun node, Graph graph,
                                Map<String, WorkflowNodeRun> byKey) {
        Graph.Node def = graphNode(graph, node.getNodeKey());
        String alias = def != null && def.config() != null && def.config().alias() != null
                && !def.config().alias().isBlank() ? def.config().alias() : defaultIntentAlias;
        WorkflowRun run = mustGetRun(runId);
        String systemPrompt = def != null && def.config() != null
                ? def.config().systemPrompt() : null;
        String userPrompt = promptSanitizer.sanitize(
                renderInstructions(def, run, byKey));
        try {
            var messages = new ArrayList<Map<String, String>>();
            if (systemPrompt != null && !systemPrompt.isBlank()) {
                messages.add(Map.of("role", "system", "content", systemPrompt));
            }
            messages.add(Map.of("role", "user", "content",
                    userPrompt == null || userPrompt.isBlank() ? "（空）" : userPrompt));
            String body = JsonCodec.write(Map.of(
                    "model", alias, "temperature", 0, "messages", messages));
            var result = intentModelClient.chat(body);
            if (result.status() != 200) {
                throw new IllegalStateException("模型网关返回 " + result.status()
                        + ": " + truncate(new String(result.body(), StandardCharsets.UTF_8), 200));
            }
            JsonNode reply = JsonCodec.treeOrEmpty(
                    new String(result.body(), StandardCharsets.UTF_8));
            String text = reply.path("choices").path(0).path("message").path("content").asText("");
            markStatus(runId, node.getNodeKey(), WorkflowNodeRun.STATUS_RUNNING,
                    WorkflowNodeRun.STATUS_SUCCEEDED, null, JsonCodec.write(Map.of(
                            "text", truncate(text, 1000), "alias", alias)));
        } catch (Exception e) {
            log.error("LLM node failed: run={}, node={}", runId, node.getNodeKey(), e);
            markStatus(runId, node.getNodeKey(), WorkflowNodeRun.STATUS_RUNNING,
                    WorkflowNodeRun.STATUS_FAILED, "LLM 调用失败: " + truncate(
                            e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), 200),
                    null);
        }
    }

    // ------------------------------------------------------------------
    // CODE：Aviator 表达式节点（上游输出聚合 → 表达式求值 → JSON 输出）
    // ------------------------------------------------------------------

    private void executeCodeNode(String runId, WorkflowNodeRun node, Graph graph,
                                 Map<String, WorkflowNodeRun> byKey) {
        Graph.Node def = graphNode(graph, node.getNodeKey());
        String expression = def != null && def.config() != null
                ? def.config().expression() : null;
        if (expression == null || expression.isBlank()) {
            markStatus(runId, node.getNodeKey(), WorkflowNodeRun.STATUS_RUNNING,
                    WorkflowNodeRun.STATUS_FAILED, "节点未配置表达式", null);
            return;
        }
        try {
            // 上游输出聚合为 env Map：key = nodeKey, value = 输出摘要
            Map<String, Object> env = new HashMap<>();
            for (WorkflowNodeRun upstream : byKey.values()) {
                if (!WorkflowNodeRun.STATUS_SUCCEEDED.equals(upstream.getStatus())
                        || WorkflowNodeRun.TYPE_START.equals(upstream.getNodeType())) {
                    continue;
                }
                env.put(upstream.getNodeKey(), JsonCodec.treeOrEmpty(upstream.getOutput()));
            }
            env.put("input", mustGetRun(runId).getInstructions());
            Object result = com.googlecode.aviator.AviatorEvaluator.execute(expression, env);
            String output = result == null ? "null" : result instanceof Map ? JsonCodec.write(result)
                    : String.valueOf(result);
            markStatus(runId, node.getNodeKey(), WorkflowNodeRun.STATUS_RUNNING,
                    WorkflowNodeRun.STATUS_SUCCEEDED, null, JsonCodec.write(Map.of(
                            "text", truncate(output, 1000))));
        } catch (Exception e) {
            log.error("code node failed: run={}, node={}", runId, node.getNodeKey(), e);
            markStatus(runId, node.getNodeKey(), WorkflowNodeRun.STATUS_RUNNING,
                    WorkflowNodeRun.STATUS_FAILED, "表达式求值失败: " + truncate(
                            e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), 300),
                    null);
        }
    }

    // ------------------------------------------------------------------
    // INTENT：内置意图识别（直调模型网关，同步）
    // ------------------------------------------------------------------

    private void executeIntent(String runId, WorkflowNodeRun node, Graph graph) {
        Graph.Node definition = graphNode(graph, node.getNodeKey());
        String alias = definition != null && definition.config() != null
                && definition.config().alias() != null && !definition.config().alias().isBlank()
                ? definition.config().alias() : defaultIntentAlias;
        List<Graph.Node.IntentOption> intents = definition != null && definition.config() != null
                ? definition.config().intents() : List.of();
        WorkflowRun run = mustGetRun(runId);
        String userInput = promptSanitizer.sanitize(run.getInstructions());
        try {
            String prompt = buildIntentPrompt(intents, userInput);
            String body = JsonCodec.write(java.util.Map.of(
                    "model", alias,
                    "temperature", 0,
                    "messages", List.of(
                            java.util.Map.of("role", "system", "content",
                                    "你是意图分类器。只输出一个 JSON 对象 {\"intent\":\"<标签>\"}，"
                                            + "标签必须从候选意图中选择，不要输出任何其他内容。"),
                            java.util.Map.of("role", "user", "content", prompt))));
            ModelGatewayService.GatewayResult result = intentModelClient.chat(body);
            String content = new String(result.body(), StandardCharsets.UTF_8);
            if (result.status() != 200) {
                throw new IllegalStateException("模型网关返回 " + result.status() + ": "
                        + truncate(content, 200));
            }
            String intent = extractIntent(content, intents);
            recordIntentModelCall(runId, node, alias, content, result.status());
            if (intent == null) {
                // 无法归类：置 FAILED（* 兜底边仍可接管——FAILED 不触发任何边，
                // 因此这里选择归类为成功但 intent=unknown 让 * 边兜底）
                markStatus(runId, node.getNodeKey(), WorkflowNodeRun.STATUS_RUNNING,
                        WorkflowNodeRun.STATUS_SUCCEEDED, null,
                        JsonCodec.write(java.util.Map.of("intent", "unknown",
                                "raw", truncate(content, 400))));
                return;
            }
            markStatus(runId, node.getNodeKey(), WorkflowNodeRun.STATUS_RUNNING,
                    WorkflowNodeRun.STATUS_SUCCEEDED, null,
                    JsonCodec.write(java.util.Map.of("intent", intent,
                            "raw", truncate(content, 400))));
        } catch (Exception e) {
            log.error("intent node failed: run={}, node={}", runId, node.getNodeKey(), e);
            markStatus(runId, node.getNodeKey(), WorkflowNodeRun.STATUS_RUNNING,
                    WorkflowNodeRun.STATUS_FAILED, "意图识别失败: " + truncate(
                            e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), 200),
                    null);
        }
    }

    private String buildIntentPrompt(List<Graph.Node.IntentOption> intents, String userInput) {
        StringBuilder sb = new StringBuilder("候选意图：\n");
        for (Graph.Node.IntentOption option : intents) {
            sb.append("- ").append(option.label());
            if (option.description() != null && !option.description().isBlank()) {
                sb.append("：").append(option.description());
            }
            sb.append('\n');
        }
        sb.append("\n用户输入：\n").append(userInput == null || userInput.isBlank()
                ? "（空）" : userInput);
        return sb.toString();
    }

    /** 从模型回复提取意图标签：JSON 解析优先，正则兜底；不在候选内返回 null（unknown 兜底） */
    private String extractIntent(String content, List<Graph.Node.IntentOption> intents) {
        Set<String> labels = new HashSet<>();
        for (Graph.Node.IntentOption option : intents) {
            labels.add(option.label());
        }
        String text = content == null ? "" : content;
        // 1) 提取首个 JSON 对象
        java.util.regex.Matcher json = java.util.regex.Pattern
                .compile("\\{[^}]*\\}").matcher(text);
        while (json.find()) {
            try {
                JsonNode node = JsonCodec.tree(json.group());
                String intent = node.path("intent").asText(null);
                if (intent != null && labels.contains(intent)) {
                    return intent;
                }
            } catch (Exception ignore) {
                // 继续尝试下一个
            }
        }
        // 2) 兜底：候选标签在文本中的首次出现
        for (String label : labels) {
            if (text.contains(label)) {
                return label;
            }
        }
        return null;
    }

    /** INTENT 调用落 model_call（task_id=runId，观测检索口径与执行任务一致） */
    private void recordIntentModelCall(String runId, WorkflowNodeRun node, String alias,
                                       String content, int httpStatus) {
        try {
            JsonNode root = JsonCodec.treeOrEmpty(content);
            JsonNode usage = root.path("usage");
            ModelCall call = new ModelCall();
            call.setTaskId(runId);
            call.setSeq(0);
            call.setKind("intent");
            call.setAlias(alias);
            if (usage.hasNonNull("prompt_tokens")) {
                call.setPromptTokens(usage.path("prompt_tokens").asInt());
            }
            if (usage.hasNonNull("completion_tokens")) {
                call.setCompletionTokens(usage.path("completion_tokens").asInt());
            }
            call.setTotalTokens((call.getPromptTokens() == null ? 0 : call.getPromptTokens())
                    + (call.getCompletionTokens() == null ? 0 : call.getCompletionTokens()));
            call.setStatus(httpStatus == 200 ? "OK" : "FAILED");
            modelCallMapper.insert(call);
        } catch (Exception e) {
            log.warn("intent model_call record failed: run={}, node={}", runId, node.getNodeKey(), e);
        }
    }

    // ------------------------------------------------------------------
    // AGENT：一次既有受理（五关全复用，系统 AppKey 承载）
    // ------------------------------------------------------------------

    /** 引擎受理分派（V3.2）：按 Agent 版本运行时路由——SANDBOX 走沙箱受理，REMOTE_MCP 走远程执行 */
    private void submitAgent(String runId, WorkflowNodeRun node, Graph graph,
                             Map<String, WorkflowNodeRun> byKey) {
        Graph.Node definition = graphNode(graph, node.getNodeKey());
        String agentCode = definition == null || definition.config() == null
                ? null : definition.config().agentCode();
        if (agentCode == null || agentCode.isBlank()) {
            markStatus(runId, node.getNodeKey(), WorkflowNodeRun.STATUS_RUNNING,
                    WorkflowNodeRun.STATUS_FAILED, "节点未绑定 Agent", null);
            return;
        }
        AppKey systemKey = systemAppKey();
        if (systemKey == null) {
            markStatus(runId, node.getNodeKey(), WorkflowNodeRun.STATUS_RUNNING,
                    WorkflowNodeRun.STATUS_FAILED,
                    "引擎系统 AppKey 未配置：请在「AppKey 与账户」页签发一个 AppKey，"
                            + "再在「系统配置」页将 key「workflow.system-appkey」设为该 AppKey", null);
            return;
        }
        WorkflowRun run = mustGetRun(runId);
        String instructions = renderInstructions(definition, run, byKey);
        CallerContext caller = new CallerContext(systemKey.getAppKeyId(), systemKey.getTenantId());
        try {
            Agent agent = agentService.resolveForCaller(caller.tenantId(), agentCode);
            ExecuteService.AgentExecContext ctx = agentService.resolveExecContext(agent);
            AgentExecuteRequest request = new AgentExecuteRequest(
                    null, null, "wf-" + runId + "-" + node.getNodeKey(),
                    null, instructions, null, null);
            if (com.skill.platform.gateway.dal.entity.AgentVersion.RUNTIME_REMOTE_MCP
                    .equals(ctx.runtimeType())) {
                // ---- 远程 MCP：受理即 RUNNING，异步调用，终态回调回填节点并推进 ----
                final String[] taskIdHolder = new String[1];
                String taskId = remoteExecutionService.submit(caller, ctx, request,
                        (output, error) -> onRemoteTerminal(runId, node.getNodeKey(),
                                taskIdHolder[0], output, error));
                taskIdHolder[0] = taskId;
                nodeMapper.update(null, new LambdaUpdateWrapper<WorkflowNodeRun>()
                        .eq(WorkflowNodeRun::getRunId, runId)
                        .eq(WorkflowNodeRun::getNodeKey, node.getNodeKey())
                        .eq(WorkflowNodeRun::getStatus, WorkflowNodeRun.STATUS_RUNNING)
                        .set(WorkflowNodeRun::getTaskId, taskId)
                        .set(WorkflowNodeRun::getAttempts,
                                (node.getAttempts() == null ? 0 : node.getAttempts()) + 1));
                log.info("remote agent node submitted: run={}, node={}, task={}, agent={}",
                        runId, node.getNodeKey(), taskId, agentCode);
                return;
            }
            // ---- 沙箱：既有受理（五关） ----
            var result = agentExecuteService.execute(caller, agentCode, request);
            int updated = nodeMapper.update(null, new LambdaUpdateWrapper<WorkflowNodeRun>()
                    .eq(WorkflowNodeRun::getRunId, runId)
                    .eq(WorkflowNodeRun::getNodeKey, node.getNodeKey())
                    .eq(WorkflowNodeRun::getStatus, WorkflowNodeRun.STATUS_RUNNING)
                    .set(WorkflowNodeRun::getTaskId, result.taskId())
                    .set(WorkflowNodeRun::getAgentCode, agentCode)
                    .set(WorkflowNodeRun::getAttempts,
                            (node.getAttempts() == null ? 0 : node.getAttempts()) + 1)
                    .set(WorkflowNodeRun::getStartedAt, LocalDateTime.now()));
            if (updated != 1) {
                // 节点已不在 RUNNING（run 被取消）→ 取消刚受理的任务
                try {
                    executionQueryService.forceCancelForAdmin(result.taskId());
                } catch (Exception ignore) {
                    // 收敛由 watchdog 兜底
                }
            }
        } catch (Exception e) {
            log.error("agent node submit failed: run={}, node={}", runId, node.getNodeKey(), e);
            markStatus(runId, node.getNodeKey(), WorkflowNodeRun.STATUS_RUNNING,
                    WorkflowNodeRun.STATUS_FAILED, "受理失败: " + truncate(
                            e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), 200),
                    null);
        }
    }

    /** 远程节点终态回调（invoker 线程）：execution 已先落终态，此处回填节点输出并推进 run */
    private void onRemoteTerminal(String runId, String nodeKey, String taskId,
                                  String output, String error) {
        if (error != null) {
            markStatus(runId, nodeKey, WorkflowNodeRun.STATUS_RUNNING,
                    WorkflowNodeRun.STATUS_FAILED, truncate(error, 400), null);
        } else {
            markStatus(runId, nodeKey, WorkflowNodeRun.STATUS_RUNNING,
                    WorkflowNodeRun.STATUS_SUCCEEDED, null, JsonCodec.write(java.util.Map.of(
                            "taskId", taskId == null ? "" : taskId,
                            "text", output == null ? "" : truncate(output, 800))));
        }
        try {
            advance(runId);
        } catch (Exception e) {
            log.warn("advance after remote terminal failed: run={}, node={}", runId, nodeKey, e);
        }
    }

    /** 指令渲染：模板 {{upstream.nodeKey}} 替换为上游输出摘要；无模板 = 运行指令 + 上游摘要拼接 */
    private String renderInstructions(Graph.Node definition, WorkflowRun run,
                                      Map<String, WorkflowNodeRun> byKey) {
        String template = definition == null || definition.config() == null
                ? null : definition.config().instructionsTemplate();
        Map<String, String> upstream = new HashMap<>();
        for (WorkflowNodeRun node : byKey.values()) {
            if (WorkflowNodeRun.STATUS_SUCCEEDED.equals(node.getStatus())) {
                upstream.put(node.getNodeKey(), summarizeOutput(node));
            }
        }
        if (template == null || template.isBlank()) {
            StringBuilder sb = new StringBuilder(
                    run.getInstructions() == null ? "" : run.getInstructions());
            String last = lastUpstreamSummary(byKey);
            if (last != null) {
                sb.append("\n\n上游输出：\n").append(last);
            }
            return sb.toString();
        }
        String rendered = template;
        for (Map.Entry<String, String> entry : upstream.entrySet()) {
            rendered = rendered.replace("{{" + entry.getKey() + "}}", entry.getValue());
        }
        return rendered.replaceAll("\\{\\{[a-zA-Z0-9_-]+\\}\\}", "");
    }

    private String lastUpstreamSummary(Map<String, WorkflowNodeRun> byKey) {
        return byKey.values().stream()
                .filter(n -> WorkflowNodeRun.STATUS_SUCCEEDED.equals(n.getStatus()))
                .filter(n -> !WorkflowNodeRun.TYPE_START.equals(n.getNodeType()))
                .filter(n -> !WorkflowNodeRun.TYPE_END.equals(n.getNodeType()))
                .max(java.util.Comparator.comparing(n -> n.getSeq() == null ? 0 : n.getSeq()))
                .map(this::summarizeOutput).orElse(null);
    }

    /** 节点输出摘要（供下游模板注入）：INTENT=intent 标签；AGENT=说明/产物计数 */
    private String summarizeOutput(WorkflowNodeRun node) {
        JsonNode output = JsonCodec.treeOrEmpty(node.getOutput());
        if (WorkflowNodeRun.TYPE_INTENT.equals(node.getNodeType())) {
            return output.path("intent").asText("unknown");
        }
        StringBuilder sb = new StringBuilder();
        String message = output.path("message").asText(null);
        if (message != null && !message.isBlank()) {
            sb.append(message);
        }
        int artifacts = output.path("artifactCount").asInt(0);
        if (artifacts > 0) {
            sb.append(sb.isEmpty() ? "" : "；").append("产物 ").append(artifacts).append(" 个");
        }
        String text = output.path("text").asText(null);
        if (text != null && !text.isBlank()) {
            sb.append(sb.isEmpty() ? "" : "；").append(truncate(text, 500));
        }
        return sb.isEmpty() ? "（无输出）" : sb.toString();
    }

    /** AGENT 节点完成：产物摘要落 output（画布展示与下游模板数据源） */
    private String agentOutput(Execution execution) {
        Map<String, Object> output = new HashMap<>();
        output.put("taskId", execution.getTaskId());
        output.put("status", execution.getStatus());
        output.put("modelCalls", execution.getModelCalls());
        output.put("tokensUsed", execution.getTokensUsed());
        if (execution.getErrorCode() != null) {
            output.put("message", execution.getErrorCode());
        }
        return JsonCodec.write(output);
    }

    // ------------------------------------------------------------------
    // 终态判定
    // ------------------------------------------------------------------

    private void finalizeIfDone(String runId, Graph graph) {
        List<WorkflowNodeRun> nodes = liveNodes(runId);
        for (WorkflowNodeRun node : nodes) {
            if (WorkflowNodeRun.STATUS_PENDING.equals(node.getStatus())
                    || WorkflowNodeRun.STATUS_RUNNING.equals(node.getStatus())) {
                return; // 仍有在途/待触发
            }
        }
        String endKey = graph.nodes().stream()
                .filter(n -> "END".equals(n.type())).map(Graph.Node::key)
                .findFirst().orElse(null);
        WorkflowNodeRun end = nodes.stream()
                .filter(n -> n.getNodeKey().equals(endKey)).findFirst().orElse(null);
        boolean endSucceeded = end != null
                && WorkflowNodeRun.STATUS_SUCCEEDED.equals(end.getStatus());
        boolean anyFailed = nodes.stream().anyMatch(n ->
                WorkflowNodeRun.STATUS_FAILED.equals(n.getStatus()));
        String terminal = !endSucceeded ? WorkflowRun.STATUS_FAILED
                : anyFailed ? WorkflowRun.STATUS_PARTIAL : WorkflowRun.STATUS_SUCCEEDED;
        int updated = runMapper.update(null, new LambdaUpdateWrapper<WorkflowRun>()
                .eq(WorkflowRun::getRunId, runId)
                .eq(WorkflowRun::getStatus, WorkflowRun.STATUS_RUNNING)
                .set(WorkflowRun::getStatus, terminal)
                .set(WorkflowRun::getErrorMessage, WorkflowRun.STATUS_FAILED.equals(terminal)
                        ? "END 未达成（分支失败或路由未命中）" : null)
                .set(WorkflowRun::getFinishedAt, LocalDateTime.now()));
        if (updated == 1) {
            log.info("workflow run finalized: run={}, status={}", runId, terminal);
        }
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    /** 条件更新节点状态：WHERE status=期望；写终态时同时落 output/错误/时间列 */
    private boolean markStatus(String runId, String nodeKey, String expect, String target,
                               String errorMessage, String output) {
        LambdaUpdateWrapper<WorkflowNodeRun> wrapper = new LambdaUpdateWrapper<WorkflowNodeRun>()
                .eq(WorkflowNodeRun::getRunId, runId)
                .eq(WorkflowNodeRun::getNodeKey, nodeKey)
                .eq(WorkflowNodeRun::getStatus, expect)
                .set(WorkflowNodeRun::getStatus, target);
        if (WorkflowNodeRun.STATUS_RUNNING.equals(target)) {
            wrapper.set(WorkflowNodeRun::getStartedAt, LocalDateTime.now());
        }
        if (isTerminal(target)) {
            wrapper.set(WorkflowNodeRun::getFinishedAt, LocalDateTime.now());
        }
        if (errorMessage != null) {
            wrapper.set(WorkflowNodeRun::getErrorMessage, errorMessage);
        }
        if (output != null) {
            wrapper.set(WorkflowNodeRun::getOutput, output);
        }
        return nodeMapper.update(null, wrapper) == 1;
    }

    private static boolean isTerminal(String status) {
        return WorkflowNodeRun.STATUS_SUCCEEDED.equals(status)
                || WorkflowNodeRun.STATUS_FAILED.equals(status)
                || WorkflowNodeRun.STATUS_SKIPPED.equals(status);
    }

    private List<WorkflowNodeRun> liveNodes(String runId) {
        return nodeMapper.selectList(new LambdaQueryWrapper<WorkflowNodeRun>()
                .eq(WorkflowNodeRun::getRunId, runId).orderByAsc(WorkflowNodeRun::getId));
    }

    /**
     * 引擎系统 AppKey 解析：sys_config「workflow.system-appkey」（系统配置页运行时可改）
     * 优先，回落 application 配置默认值。任意签发的 AppKey 均可作为引擎账户。
     */
    private AppKey systemAppKey() {
        String configured = sysConfigService.get("workflow.system-appkey");
        String keyId = configured == null || configured.isBlank() ? systemAppKeyId : configured.trim();
        return appKeyMapper.selectOne(new LambdaQueryWrapper<AppKey>()
                .eq(AppKey::getAppKeyId, keyId)
                .eq(AppKey::getStatus, 1).last("LIMIT 1"));
    }

    private WorkflowRun mustGetRun(String runId) {
        WorkflowRun run = runMapper.selectOne(new LambdaQueryWrapper<WorkflowRun>()
                .eq(WorkflowRun::getRunId, runId).last("LIMIT 1"));
        if (run == null) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "运行不存在: " + runId);
        }
        return run;
    }

    private Graph parseGraph(String graphJson) {
        try {
            return JsonCodec.read(graphJson, Graph.class);
        } catch (Exception e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "图 DSL 解析失败");
        }
    }

    private Graph.Node graphNode(Graph graph, String nodeKey) {
        for (Graph.Node node : graph.nodes()) {
            if (node.key().equals(nodeKey)) {
                return node;
            }
        }
        return null;
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }

    private static NodeRunView toNodeView(WorkflowNodeRun n) {
        return new NodeRunView(n.getNodeKey(), n.getNodeType(), n.getNodeName(),
                n.getAgentCode(), n.getStatus(), n.getSeq(), n.getTaskId(), n.getOutput(),
                n.getErrorMessage(), n.getAttempts(),
                n.getStartedAt() == null ? null : n.getStartedAt().toString(),
                n.getFinishedAt() == null ? null : n.getFinishedAt().toString());
    }
}
