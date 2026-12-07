package com.skill.platform.gateway.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.JsonNode;
import com.skill.platform.gateway.common.BizException;
import com.skill.platform.gateway.common.ErrorCode;
import com.skill.platform.gateway.dal.entity.WorkflowDefinition;
import com.skill.platform.gateway.dal.mapper.WorkflowDefinitionMapper;
import com.skill.platform.gateway.service.WorkflowDtos.Detail;
import com.skill.platform.gateway.service.WorkflowDtos.Graph;
import com.skill.platform.gateway.service.WorkflowDtos.SaveRequest;
import com.skill.platform.gateway.service.WorkflowDtos.Summary;
import com.skill.platform.gateway.service.WorkflowDtos.SummaryPage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 画布编排定义管理（V3.1）：CRUD + 图校验（结构/DAG 无环/绑定 Agent 存在）+ 发布状态机。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkflowService {

    private final WorkflowDefinitionMapper workflowMapper;
    private final com.skill.platform.gateway.dal.mapper.AgentMapper agentMapper;
    private final com.skill.platform.gateway.dal.mapper.AgentVersionMapper agentVersionMapper;
    private final McpRegistryService mcpRegistryService;

    // ------------------------------------------------------------------
    // CRUD
    // ------------------------------------------------------------------

    public SummaryPage list(String keyword, Integer status, int pageNo, int pageSize) {
        LambdaQueryWrapper<WorkflowDefinition> wrapper = new LambdaQueryWrapper<>();
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim();
            wrapper.and(w -> w.like(WorkflowDefinition::getWorkflowCode, kw)
                    .or().like(WorkflowDefinition::getName, kw));
        }
        if (status != null) {
            wrapper.eq(WorkflowDefinition::getStatus, status);
        }
        wrapper.orderByDesc(WorkflowDefinition::getId);
        Page<WorkflowDefinition> page = workflowMapper.selectPage(
                new Page<>(Math.max(pageNo, 1), Math.min(Math.max(pageSize, 1), 100)), wrapper);
        return new SummaryPage(page.getTotal(), page.getCurrent(), page.getSize(),
                page.getRecords().stream().map(WorkflowService::toSummary).toList());
    }

    public Detail detail(String workflowCode) {
        return new Detail(toSummary(mustGet(workflowCode)), graphOf(mustGet(workflowCode)));
    }

    /** 创建（code 唯一）；图可选（允许先建壳再在画布编辑） */
    public Summary create(String operator, String workflowCode, SaveRequest request) {
        if (workflowCode == null || workflowCode.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "workflowCode 不能为空");
        }
        if (request.name() == null || request.name().isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "name 不能为空");
        }
        if (workflowMapper.selectCount(new LambdaQueryWrapper<WorkflowDefinition>()
                .eq(WorkflowDefinition::getWorkflowCode, workflowCode)) > 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "编排已存在: " + workflowCode);
        }
        Graph graph = request.graph() == null ? emptyGraph() : request.graph();
        validateGraph(graph);
        WorkflowDefinition definition = new WorkflowDefinition();
        definition.setWorkflowCode(workflowCode);
        definition.setName(request.name());
        definition.setDescription(request.description());
        definition.setGraph(JsonCodec.write(graph));
        definition.setStatus(WorkflowDefinition.STATUS_DRAFT);
        definition.setRevision(1);
        definition.setCreatedBy(operator);
        workflowMapper.insert(definition);
        log.info("workflow created: code={}, operator={}", workflowCode, operator);
        return toSummary(definition);
    }

    /** 保存（graph 全量覆盖；revision+1；已发布的编排保存后回到草稿，需重新发布——画布迭代语义） */
    public Summary save(String workflowCode, SaveRequest request) {
        WorkflowDefinition definition = mustGet(workflowCode);
        if (request.name() != null && !request.name().isBlank()) {
            definition.setName(request.name());
        }
        if (request.description() != null) {
            definition.setDescription(request.description());
        }
        if (request.graph() != null) {
            validateGraph(request.graph());
            definition.setGraph(JsonCodec.write(request.graph()));
            definition.setRevision(definition.getRevision() == null ? 2 : definition.getRevision() + 1);
            definition.setStatus(WorkflowDefinition.STATUS_DRAFT);
        }
        workflowMapper.updateById(definition);
        return toSummary(definition);
    }

    /** 发布（图校验 + 唯一 START/END + 绑定 Agent 均已发布） */
    public Summary publish(String workflowCode) {
        WorkflowDefinition definition = mustGet(workflowCode);
        validateGraph(graphOf(definition));
        definition.setStatus(WorkflowDefinition.STATUS_PUBLISHED);
        workflowMapper.updateById(definition);
        return toSummary(definition);
    }

    public Summary setStatus(String workflowCode, boolean enabled) {
        WorkflowDefinition definition = mustGet(workflowCode);
        definition.setStatus(enabled ? WorkflowDefinition.STATUS_PUBLISHED
                : WorkflowDefinition.STATUS_DISABLED);
        workflowMapper.updateById(definition);
        return toSummary(definition);
    }

    public void delete(String workflowCode) {
        workflowMapper.delete(new LambdaQueryWrapper<WorkflowDefinition>()
                .eq(WorkflowDefinition::getWorkflowCode, workflowCode));
        log.info("workflow deleted: code={}", workflowCode);
    }

    // ------------------------------------------------------------------
    // 图校验（保存与发布共用）
    // ------------------------------------------------------------------

    /** 校验：结构完整 / 唯一 START、END / DAG 无环 / AGENT 节点绑定已发布 Agent / INTENT 候选非空 */
    public void validateGraph(Graph graph) {
        if (graph == null || graph.nodes() == null || graph.edges() == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "图不完整：nodes/edges 必填");
        }
        if (graph.nodes().isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "图至少需要一个节点");
        }
        Map<String, Graph.Node> byKey = new HashMap<>();
        Set<String> seen = new HashSet<>();
        for (Graph.Node node : graph.nodes()) {
            if (node.key() == null || node.key().isBlank()) {
                throw new BizException(ErrorCode.PARAM_INVALID, "存在缺 key 的节点");
            }
            if (!seen.add(node.key())) {
                throw new BizException(ErrorCode.PARAM_INVALID, "节点 key 重复: " + node.key());
            }
            byKey.put(node.key(), node);
        }
        List<String> types = graph.nodes().stream().map(n -> n.type() == null ? "" : n.type()).toList();
        if (types.stream().filter("START"::equals).count() != 1
                || types.stream().filter("END"::equals).count() != 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "图必须恰好有一个 START 与一个 END 节点");
        }
        for (Graph.Node node : graph.nodes()) {
            switch (node.type() == null ? "" : node.type()) {
                case "START", "END" -> { /* 无配置 */ }
                case "AGENT" -> {
                    String agentCode = node.config() == null ? null : node.config().agentCode();
                    if (agentCode == null || agentCode.isBlank()) {
                        throw new BizException(ErrorCode.PARAM_INVALID,
                                "AGENT 节点未绑定 Agent: " + node.key());
                    }
                    if (!publishedAgentExists(agentCode)) {
                        throw new BizException(ErrorCode.PARAM_INVALID,
                                "AGENT 节点绑定的 Agent 不存在或未发布: " + agentCode);
                    }
                }
                case "TOOL" -> {
                    String serverCode = node.config() == null ? null : node.config().serverCode();
                    String toolName = node.config() == null ? null : node.config().toolName();
                    if (serverCode == null || serverCode.isBlank()
                            || toolName == null || toolName.isBlank()) {
                        throw new BizException(ErrorCode.PARAM_INVALID,
                                "TOOL 节点需绑定 MCP 工具（serverCode/toolName）: " + node.key());
                    }
                    try {
                        mcpRegistryService.mustGetEnabledTool(serverCode, toolName);
                    } catch (BizException e) {
                        throw new BizException(ErrorCode.PARAM_INVALID,
                                "TOOL 节点引用不可用: " + serverCode + "/" + toolName
                                        + "（" + e.getMessage() + "）");
                    }
                }
                case "LLM" -> {
                    String userPrompt = node.config() == null ? null : node.config().userPrompt();
                    if (userPrompt == null || userPrompt.isBlank()) {
                        throw new BizException(ErrorCode.PARAM_INVALID,
                                "LLM 节点需配置 userPrompt: " + node.key());
                    }
                }
                case "CODE" -> {
                    String expression = node.config() == null ? null : node.config().expression();
                    if (expression == null || expression.isBlank()) {
                        throw new BizException(ErrorCode.PARAM_INVALID,
                                "CODE 节点需配置 expression: " + node.key());
                    }
                    try {
                        com.googlecode.aviator.AviatorEvaluator.compile(expression);
                    } catch (Exception e) {
                        throw new BizException(ErrorCode.PARAM_INVALID,
                                "CODE 节点表达式编译失败: " + node.key()
                                        + " — " + truncate(e.getMessage(), 100));
                    }
                }
                case "INTENT" -> {
                    List<Graph.Node.IntentOption> intents = node.config() == null
                            ? null : node.config().intents();
                    // ≥1 即可（单意图 + * 兜底边 = 二分类门是合法形态）
                    if (intents == null || intents.isEmpty()) {
                        throw new BizException(ErrorCode.PARAM_INVALID,
                                "INTENT 节点至少配置 1 个候选意图: " + node.key());
                    }
                    Set<String> labels = new HashSet<>();
                    for (Graph.Node.IntentOption option : intents) {
                        if (option.label() == null || option.label().isBlank()
                                || !labels.add(option.label())) {
                            throw new BizException(ErrorCode.PARAM_INVALID,
                                    "INTENT 节点候选意图缺失或重复: " + node.key());
                        }
                    }
                }
                default -> throw new BizException(ErrorCode.PARAM_INVALID,
                        "未知节点类型: " + node.type());
            }
        }
        for (Graph.Edge edge : graph.edges()) {
            if (!byKey.containsKey(edge.from()) || !byKey.containsKey(edge.to())) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "边引用了不存在的节点: " + edge.from() + "→" + edge.to());
            }
        }
        // DAG 无环（Kahn 拓扑）
        Map<String, Integer> indegree = new HashMap<>();
        Map<String, List<String>> adj = new HashMap<>();
        for (String key : byKey.keySet()) {
            indegree.put(key, 0);
            adj.put(key, new ArrayList<>());
        }
        for (Graph.Edge edge : graph.edges()) {
            adj.get(edge.from()).add(edge.to());
            indegree.merge(edge.to(), 1, Integer::sum);
        }
        java.util.Deque<String> queue = new java.util.ArrayDeque<>();
        indegree.forEach((k, d) -> {
            if (d == 0) queue.add(k);
        });
        int visited = 0;
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            visited++;
            for (String next : adj.get(cur)) {
                if (indegree.merge(next, -1, Integer::sum) == 0) {
                    queue.add(next);
                }
            }
        }
        if (visited != byKey.size()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "图中存在环：仅支持 DAG（有向无环图）");
        }
        // 可达性：START 必须能到 END
        if (!reachable(byKey, graph.edges())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "START 无法到达 END，请检查连线");
        }
    }

    private boolean reachable(Map<String, Graph.Node> byKey, List<Graph.Edge> edges) {
        String start = byKey.entrySet().stream()
                .filter(e -> "START".equals(e.getValue().type())).map(Map.Entry::getKey)
                .findFirst().orElse(null);
        String end = byKey.entrySet().stream()
                .filter(e -> "END".equals(e.getValue().type())).map(Map.Entry::getKey)
                .findFirst().orElse(null);
        if (start == null || end == null) {
            return false;
        }
        Map<String, List<String>> adj = new HashMap<>();
        for (Graph.Edge edge : edges) {
            adj.computeIfAbsent(edge.from(), k -> new ArrayList<>()).add(edge.to());
        }
        Set<String> seen = new HashSet<>();
        java.util.Deque<String> stack = new java.util.ArrayDeque<>(List.of(start));
        while (!stack.isEmpty()) {
            String cur = stack.pop();
            if (!seen.add(cur)) continue;
            if (cur.equals(end)) return true;
            stack.addAll(adj.getOrDefault(cur, List.of()));
        }
        return false;
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private WorkflowDefinition mustGet(String workflowCode) {
        WorkflowDefinition definition = workflowMapper.selectOne(
                new LambdaQueryWrapper<WorkflowDefinition>()
                        .eq(WorkflowDefinition::getWorkflowCode, workflowCode)
                        .last("LIMIT 1"));
        if (definition == null) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "编排不存在: " + workflowCode);
        }
        return definition;
    }

    private Graph graphOf(WorkflowDefinition definition) {
        try {
            return JsonCodec.read(definition.getGraph(), Graph.class);
        } catch (Exception e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "图 DSL 解析失败: " + workflowCodeOf(definition));
        }
    }

    private String workflowCodeOf(WorkflowDefinition definition) {
        return definition.getWorkflowCode();
    }

    private static Graph emptyGraph() {
        return new Graph(List.of(), List.of());
    }

    private static Summary toSummary(WorkflowDefinition d) {
        return new Summary(d.getWorkflowCode(), d.getName(), d.getDescription(),
                d.getStatus(), d.getRevision(), d.getCreatedBy(),
                d.getCreatedAt() == null ? null : d.getCreatedAt().toString(),
                d.getUpdatedAt() == null ? null : d.getUpdatedAt().toString());
    }

    /** 绑定 Agent 校验：启用 ∧ 默认版本已发布 */
    private static String truncate(String text, int max) {
        if (text == null) return null;
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }

    private boolean publishedAgentExists(String agentCode) {
        var agent = agentMapper.selectOne(new LambdaQueryWrapper<com.skill.platform.gateway.dal.entity.Agent>()
                .eq(com.skill.platform.gateway.dal.entity.Agent::getAgentCode, agentCode)
                .eq(com.skill.platform.gateway.dal.entity.Agent::getStatus, 1)
                .last("LIMIT 1"));
        if (agent == null || agent.getDefaultVersion() == null) {
            return false;
        }
        return agentVersionMapper.selectCount(new LambdaQueryWrapper<com.skill.platform.gateway.dal.entity.AgentVersion>()
                .eq(com.skill.platform.gateway.dal.entity.AgentVersion::getAgentId, agent.getId())
                .eq(com.skill.platform.gateway.dal.entity.AgentVersion::getVersion, agent.getDefaultVersion())
                .eq(com.skill.platform.gateway.dal.entity.AgentVersion::getStatus,
                        com.skill.platform.gateway.dal.entity.AgentVersion.STATUS_PUBLISHED)) > 0;
    }
}
