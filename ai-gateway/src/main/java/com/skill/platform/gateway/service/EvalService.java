package com.skill.platform.gateway.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.JsonNode;
import com.skill.platform.gateway.common.BizException;
import com.skill.platform.gateway.common.ErrorCode;
import com.skill.platform.gateway.common.Ids;
import com.skill.platform.gateway.dal.entity.Agent;
import com.skill.platform.gateway.dal.entity.AgentVersion;
import com.skill.platform.gateway.dal.entity.Artifact;
import com.skill.platform.gateway.dal.entity.EvalCase;
import com.skill.platform.gateway.dal.entity.EvalCaseResult;
import com.skill.platform.gateway.dal.entity.EvalDataset;
import com.skill.platform.gateway.dal.entity.EvalRun;
import com.skill.platform.gateway.dal.entity.Execution;
import com.skill.platform.gateway.dal.entity.ModelCall;
import com.skill.platform.gateway.dal.mapper.AgentMapper;
import com.skill.platform.gateway.dal.mapper.AgentVersionMapper;
import com.skill.platform.gateway.dal.mapper.ArtifactMapper;
import com.skill.platform.gateway.dal.mapper.EvalCaseMapper;
import com.skill.platform.gateway.dal.mapper.EvalCaseResultMapper;
import com.skill.platform.gateway.dal.mapper.EvalDatasetMapper;
import com.skill.platform.gateway.dal.mapper.EvalRunMapper;
import com.skill.platform.gateway.dal.mapper.ExecutionMapper;
import com.skill.platform.gateway.dal.mapper.ModelCallMapper;
import com.skill.platform.gateway.infra.ObjectStorage;
import com.skill.platform.gateway.remote.McpHttpClient;
import com.skill.platform.gateway.remote.RemoteAgentInvoker;
import com.skill.platform.gateway.security.CallerContext;
import com.skill.platform.gateway.service.ExecuteService.AgentExecContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * 评测体系（V3.5）：评测集/用例管理 + 批量运行编排 + 评分聚合 + 发布门禁。
 *
 * <p>执行模型：触发即建 RUNNING run 与全部用例结果（PENDING）→ 异步并发执行
 * （Semaphore 控并发、CompletableFuture 超时）→ 每用例独立评分落库（错误隔离，
 * ERROR 不入通过率分母）→ 全部终态后聚合汇总。
 *
 * <p>被测调用：REMOTE_MCP = MCP 同步直调（message 契约）；SANDBOX = 受理 + 轮询终态
 * + 首个文本产物为输出（受理经引擎系统 AppKey，计费语义与常规执行一致）。
 *
 * <p>发布门禁：gate_enabled 评测集在 Agent 发布该目标版本时校验最新达标 run。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EvalService {

    @Value("${skill-platform.workflow.system-appkey:sk-workflow-system}")
    private String systemAppKeyId;

    private final EvalDatasetMapper datasetMapper;
    private final EvalCaseMapper caseMapper;
    private final EvalRunMapper runMapper;
    private final EvalCaseResultMapper resultMapper;
    private final AgentMapper agentMapper;
    private final AgentVersionMapper agentVersionMapper;
    private final ExecutionMapper executionMapper;
    private final ArtifactMapper artifactMapper;
    private final ObjectStorage objectStorage;
    private final ModelCallMapper modelCallMapper;
    private final AgentService agentService;
    private final ExecuteService executeService;
    private final RemoteAgentInvoker remoteInvoker;
    private final EvalScorer evalScorer;
    private final com.skill.platform.gateway.service.SysConfigService sysConfigService;
    private final com.skill.platform.gateway.dal.mapper.AppKeyMapper appKeyMapper;

    private final ExecutorService executor = Executors.newFixedThreadPool(8, (Runnable r) -> {
        Thread t = new Thread(r, "eval-exec");
        t.setDaemon(true);
        return t;
    });

    // ------------------------------------------------------------------
    // 评测集 CRUD
    // ------------------------------------------------------------------

    public Map<String, Object> saveDataset(String operator, String datasetCode,
                                           EvalDtos.DatasetSaveRequest request) {
        if (datasetCode == null || datasetCode.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "datasetCode 不能为空");
        }
        if (request.name() == null || request.name().isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "name 不能为空");
        }
        if (request.targetAgentCode() == null || request.targetAgentCode().isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "targetAgentCode 不能为空");
        }
        Long agentCount = agentMapper.selectCount(new LambdaQueryWrapper<Agent>()
                .eq(Agent::getAgentCode, request.targetAgentCode()));
        if (agentCount == null || agentCount == 0) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "目标 Agent 不存在: " + request.targetAgentCode());
        }
        EvalDataset dataset = datasetMapper.selectOne(new LambdaQueryWrapper<EvalDataset>()
                .eq(EvalDataset::getDatasetCode, datasetCode).last("LIMIT 1"));
        boolean isNew = dataset == null;
        if (isNew) {
            dataset = new EvalDataset();
            dataset.setDatasetCode(datasetCode);
            dataset.setStatus(1);
            dataset.setCreatedBy(operator);
        }
        dataset.setName(request.name());
        dataset.setDescription(request.description());
        dataset.setTargetAgentCode(request.targetAgentCode());
        dataset.setJudgeAlias(request.judgeAlias());
        dataset.setPassThreshold(request.passThreshold() == null ? 60
                : Math.min(Math.max(request.passThreshold(), 0), 100));
        dataset.setGateEnabled(request.gateEnabled() == null ? 0
                : (request.gateEnabled() ? 1 : 0));
        dataset.setMinPassRate(request.minPassRate() == null ? 80
                : Math.min(Math.max(request.minPassRate(), 0), 100));
        if (isNew) {
            datasetMapper.insert(dataset);
        } else {
            datasetMapper.updateById(dataset);
        }
        log.info("eval dataset saved: code={}, operator={}, new={}", datasetCode, operator, isNew);
        return datasetView(dataset);
    }

    public Map<String, Object> datasetView(EvalDataset d) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("datasetCode", d.getDatasetCode());
        out.put("name", d.getName());
        out.put("description", d.getDescription());
        out.put("targetAgentCode", d.getTargetAgentCode());
        out.put("judgeAlias", d.getJudgeAlias());
        out.put("passThreshold", d.getPassThreshold());
        out.put("gateEnabled", d.getGateEnabled());
        out.put("minPassRate", d.getMinPassRate());
        out.put("status", d.getStatus());
        out.put("createdBy", d.getCreatedBy());
        out.put("createdAt", d.getCreatedAt() == null ? null : d.getCreatedAt().toString());
        return out;
    }

    public Map<String, Object> listDatasets(String keyword, int pageNo, int pageSize) {
        LambdaQueryWrapper<EvalDataset> wrapper = new LambdaQueryWrapper<>();
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim();
            wrapper.and(w -> w.like(EvalDataset::getDatasetCode, kw)
                    .or().like(EvalDataset::getName, kw));
        }
        wrapper.orderByDesc(EvalDataset::getId);
        Page<EvalDataset> page = datasetMapper.selectPage(
                new Page<>(Math.max(pageNo, 1), Math.min(Math.max(pageSize, 1), 100)), wrapper);
        List<Map<String, Object>> rows = page.getRecords().stream().map(this::datasetView).toList();
        return Map.of("total", page.getTotal(), "pageNo", page.getCurrent(),
                "pageSize", page.getSize(), "rows", rows);
    }

    public void deleteDataset(String datasetCode) {
        EvalDataset dataset = mustGetDataset(datasetCode);
        if (hasRunningRun(dataset.getId())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "评测集存在进行中的运行，不可删除");
        }
        caseMapper.delete(new LambdaQueryWrapper<EvalCase>()
                .eq(EvalCase::getDatasetId, dataset.getId()));
        datasetMapper.deleteById(dataset.getId());
    }

    public void setDatasetStatus(String datasetCode, boolean enabled) {
        EvalDataset dataset = mustGetDataset(datasetCode);
        dataset.setStatus(enabled ? 1 : 0);
        datasetMapper.updateById(dataset);
    }

    // ------------------------------------------------------------------
    // 用例 CRUD
    // ------------------------------------------------------------------

    public Map<String, Object> saveCase(String datasetCode, Long caseId,
                                        EvalDtos.CaseSaveRequest request) {
        EvalDataset dataset = mustGetDataset(datasetCode);
        if (request.name() == null || request.name().isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "name 不能为空");
        }
        if (request.input() == null || request.input().isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "input 不能为空");
        }
        String scoringType = request.scoringType() == null
                ? EvalDataset.SCORING_CONTAINS_ALL : request.scoringType();
        if (!List.of(EvalDataset.SCORING_CONTAINS_ALL, EvalDataset.SCORING_CONTAINS_ANY,
                EvalDataset.SCORING_REGEX, EvalDataset.SCORING_LLM_JUDGE).contains(scoringType)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "scoringType 仅支持 CONTAINS_ALL/CONTAINS_ANY/REGEX/LLM_JUDGE");
        }
        if (request.expected() != null && !request.expected().isBlank()
                && !JsonCodec.isValidJson(request.expected())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "expected 必须为合法 JSON");
        }
        EvalCase evalCase;
        if (caseId != null) {
            evalCase = caseMapper.selectById(caseId);
            if (evalCase == null) {
                throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "用例不存在");
            }
            if (!evalCase.getDatasetId().equals(dataset.getId())) {
                throw new BizException(ErrorCode.PARAM_INVALID, "用例不属于该评测集");
            }
        } else {
            evalCase = new EvalCase();
        }
        evalCase.setDatasetId(dataset.getId());
        evalCase.setName(request.name());
        evalCase.setSortNo(request.sortNo() == null ? 0 : request.sortNo());
        evalCase.setInput(request.input());
        evalCase.setExpected(request.expected());
        evalCase.setScoringType(scoringType);
        evalCase.setEnabled(request.enabled() == null ? 1 : request.enabled());
        if (evalCase.getId() == null) {
            caseMapper.insert(evalCase);
        } else {
            caseMapper.updateById(evalCase);
        }
        return caseView(evalCase);
    }

    public Map<String, Object> caseView(EvalCase c) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", c.getId());
        out.put("name", c.getName());
        out.put("sortNo", c.getSortNo());
        out.put("input", c.getInput());
        out.put("expected", c.getExpected());
        out.put("scoringType", c.getScoringType());
        out.put("enabled", c.getEnabled());
        return out;
    }

    public List<Map<String, Object>> listCases(String datasetCode) {
        EvalDataset dataset = mustGetDataset(datasetCode);
        return caseMapper.selectList(new LambdaQueryWrapper<EvalCase>()
                        .eq(EvalCase::getDatasetId, dataset.getId())
                        .orderByAsc(EvalCase::getSortNo).orderByAsc(EvalCase::getId))
                .stream().map(this::caseView).toList();
    }

    public void deleteCase(String datasetCode, Long caseId) {
        EvalDataset dataset = mustGetDataset(datasetCode);
        EvalCase evalCase = caseMapper.selectById(caseId);
        if (evalCase == null || !evalCase.getDatasetId().equals(dataset.getId())) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "用例不存在");
        }
        caseMapper.deleteById(caseId);
    }

    // ------------------------------------------------------------------
    // 触发与执行
    // ------------------------------------------------------------------

    /** 触发评测：同数据集互斥（存在 RUNNING 拒绝）；返回 run 视图 */
    public Map<String, Object> start(String datasetCode, EvalDtos.RunTriggerRequest request,
                                     String operator) {
        EvalDataset dataset = mustGetDataset(datasetCode);
        if (dataset.getStatus() == null || dataset.getStatus() != 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "评测集已停用");
        }
        if (hasRunningRun(dataset.getId())) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "该评测集存在进行中的运行，请等待完成或取消后再触发");
        }
        String targetAgentCode = request != null && request.targetAgentCode() != null
                && !request.targetAgentCode().isBlank()
                ? request.targetAgentCode() : dataset.getTargetAgentCode();
        Agent agent = agentMapper.selectOne(new LambdaQueryWrapper<Agent>()
                .eq(Agent::getAgentCode, targetAgentCode).last("LIMIT 1"));
        if (agent == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "被测 Agent 不存在: " + targetAgentCode);
        }
        String targetVersion = request != null && request.targetVersion() != null
                && !request.targetVersion().isBlank()
                ? request.targetVersion() : agent.getDefaultVersion();
        if (targetVersion == null || targetVersion.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "被测 Agent 未设置默认版本");
        }
        AgentVersion agentVersion = agentVersionMapper.selectOne(
                new LambdaQueryWrapper<AgentVersion>()
                        .eq(AgentVersion::getAgentId, agent.getId())
                        .eq(AgentVersion::getVersion, targetVersion).last("LIMIT 1"));
        if (agentVersion == null) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "被测版本不存在: " + targetVersion);
        }
        List<EvalCase> cases = caseMapper.selectList(new LambdaQueryWrapper<EvalCase>()
                .eq(EvalCase::getDatasetId, dataset.getId())
                .eq(EvalCase::getEnabled, 1)
                .orderByAsc(EvalCase::getSortNo).orderByAsc(EvalCase::getId));
        if (cases.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "评测集无启用的用例");
        }

        int concurrency = request != null && request.concurrency() != null
                ? Math.min(Math.max(request.concurrency(), 1), 8) : 3;
        long timeoutMs = request != null && request.timeoutMs() != null
                ? Math.min(Math.max(request.timeoutMs(), 5000), 600_000L) : 60_000L;
        String judgeAlias = request != null && request.judgeAlias() != null
                && !request.judgeAlias().isBlank() ? request.judgeAlias() : dataset.getJudgeAlias();

        String runId = Ids.next("evalr_");
        EvalRun run = new EvalRun();
        run.setRunId(runId);
        run.setDatasetId(dataset.getId());
        run.setDatasetCode(dataset.getDatasetCode());
        run.setTargetAgentCode(targetAgentCode);
        run.setTargetVersion(targetVersion);
        run.setRuntimeType(agentVersion.getRuntimeType() == null
                ? AgentVersion.RUNTIME_SANDBOX : agentVersion.getRuntimeType());
        run.setConcurrency(concurrency);
        run.setTimeoutMs(timeoutMs);
        run.setJudgeAlias(judgeAlias);
        run.setStatus(EvalRun.STATUS_RUNNING);
        run.setTotal(cases.size());
        run.setTriggeredBy(operator);
        runMapper.insert(run);

        int seq = 0;
        for (EvalCase evalCase : cases) {
            EvalCaseResult result = new EvalCaseResult();
            result.setRunId(runId);
            result.setCaseId(evalCase.getId());
            result.setCaseName(evalCase.getName());
            result.setSeq(seq++);
            result.setStatus(EvalCaseResult.STATUS_PENDING);
            result.setInput(evalCase.getInput());
            result.setExpected(evalCase.getExpected());
            resultMapper.insert(result);
        }

        executeRunAsync(runId, dataset, agentVersion, cases, concurrency, timeoutMs, judgeAlias);
        return runView(runId);
    }

    /** 异步执行：每用例一个任务（并发信号量 + 超时），全部终态后聚合 */
    private void executeRunAsync(String runId, EvalDataset dataset, AgentVersion agentVersion,
                                 List<EvalCase> cases, int concurrency, long timeoutMs,
                                 String judgeAlias) {
        executor.submit(() -> {
            Semaphore permits = new Semaphore(concurrency);
            List<CompletableFuture<Void>> futures = new ArrayList<>();
            int seq = 0;
            for (EvalCase evalCase : cases) {
                final int caseSeq = seq++;
                futures.add(CompletableFuture.runAsync(() -> {
                    try {
                        permits.acquire();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    try {
                        runCase(runId, evalCase, caseSeq, agentVersion, timeoutMs, judgeAlias);
                    } finally {
                        permits.release();
                    }
                }, executor));
            }
            // 总闸超时 = 单用例超时 × 用例数 / 并发 + 缓冲
            long totalBudgetMs = timeoutMs * (cases.size() / Math.max(concurrency, 1) + 1)
                    + 30_000L;
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new))
                    .orTimeout(totalBudgetMs, TimeUnit.MILLISECONDS)
                    .whenComplete((v, e) -> {
                        if (e != null) {
                            log.error("eval run total budget exceeded: run={}", runId);
                            // 兜底：将仍处 PENDING/RUNNING 的用例置 ERROR
                            resultMapper.update(null, new LambdaUpdateWrapper<EvalCaseResult>()
                                    .eq(EvalCaseResult::getRunId, runId)
                                    .in(EvalCaseResult::getStatus,
                                            EvalCaseResult.STATUS_PENDING,
                                            EvalCaseResult.STATUS_RUNNING)
                                    .set(EvalCaseResult::getStatus, EvalCaseResult.STATUS_ERROR)
                                    .set(EvalCaseResult::getErrorMessage, "评测总预算超时")
                                    .set(EvalCaseResult::getFinishedAt, LocalDateTime.now()));
                        }
                        finalizeRun(runId);
                    });
        });
    }

    /** 单用例：RUNNING 占位 → 被测调用 → 评分 → 终态（全程错误隔离） */
    private void runCase(String runId, EvalCase evalCase, int seq, AgentVersion agentVersion,
                         long timeoutMs, String judgeAlias) {
        int updated = resultMapper.update(null, new LambdaUpdateWrapper<EvalCaseResult>()
                .eq(EvalCaseResult::getRunId, runId)
                .eq(EvalCaseResult::getCaseId, evalCase.getId())
                .eq(EvalCaseResult::getStatus, EvalCaseResult.STATUS_PENDING)
                .set(EvalCaseResult::getStatus, EvalCaseResult.STATUS_RUNNING)
                .set(EvalCaseResult::getStartedAt, LocalDateTime.now()));
        if (updated != 1) {
            return; // 已被推进（取消/兜底）
        }
        long start = System.currentTimeMillis();
        try {
            String output = invokeTarget(agentVersion, evalCase.getInput(), timeoutMs);
            long latency = System.currentTimeMillis() - start;
            JsonNode expected = JsonCodec.treeOrEmpty(evalCase.getExpected());
            EvalScorer.ScoreResult score = evalScorer.score(evalCase.getScoringType(), output,
                    expected, evalCase.getInput(), judgeAlias, 60);
            markCase(runId, evalCase.getId(), EvalCaseResult.STATUS_RUNNING,
                    score.passed() ? EvalCaseResult.STATUS_PASSED : EvalCaseResult.STATUS_FAILED,
                    null, truncate(output, 4000),
                    JsonCodec.write(score.detail()), score.score(), latency);
        } catch (Exception e) {
            log.warn("eval case failed: run={}, case={}", runId, evalCase.getName(), e);
            long latency = System.currentTimeMillis() - start;
            markCase(runId, evalCase.getId(), EvalCaseResult.STATUS_RUNNING,
                    EvalCaseResult.STATUS_ERROR,
                    truncate(e.getMessage() == null ? e.getClass().getSimpleName()
                            : e.getMessage(), 500),
                    null, null, null, latency);
        }
    }

    /** 被测调用：REMOTE_MCP 同步直调 / SANDBOX 受理+轮询+产物提取 */
    private String invokeTarget(AgentVersion agentVersion, String input, long timeoutMs) {
        var agent = agentMapper.selectById(agentVersion.getAgentId());
        String agentCode = agent == null ? "?" : agent.getAgentCode();
        AgentExecContext ctx = new AgentExecContext(
                agentVersion.getAgentId(), agentCode, agentVersion.getVersion(),
                agentVersion.getRuntimeType() == null ? AgentVersion.RUNTIME_SANDBOX
                        : agentVersion.getRuntimeType(),
                agentVersion.getConfig(),
                agentVersion.getBindSkillTenant(), agentVersion.getBindSkillCode(),
                agentVersion.getBindSkillVersion());

        if (AgentVersion.RUNTIME_REMOTE_MCP.equals(ctx.runtimeType())) {
            JsonNode config = JsonCodec.treeOrEmpty(ctx.config());
            RemoteAgentInvoker.McpTarget target = remoteInvoker.resolve(
                    config.path("serviceName").asText("mcp-agent-" + agentCode),
                    config.path("endpointOverride").asText(null),
                    config.path("tool").asText(null),
                    config.path("timeoutMs").isNumber() ? config.path("timeoutMs").asLong()
                            : timeoutMs);
            String arguments = JsonCodec.write(Map.of(
                    "message", input, "history", List.of(), "context", Map.of()));
            McpHttpClient.McpResult result = remoteInvoker.callToolSync(target, arguments, timeoutMs);
            if (result.isError()) {
                throw new IllegalStateException("Agent 返回错误: " + result.text());
            }
            return result.text();
        }

        // SANDBOX：受理（系统 Key，FREE/计费语义与常规一致）+ 轮询终态 + 产物提取
        AppKeyGuard guard = systemKey();
        CallerContext caller = new CallerContext(guard.appKeyId(), guard.tenantId());
        var result = executeService.submitForAgent(caller, new com.skill.platform.gateway.service
                .ExecuteDtos.ExecuteRequest(
                ctx.bindSkillCode(), ctx.bindSkillVersion(), null, null,
                "eval-" + Ids.next("x"), null, input, null, null), ctx);
        String taskId = result.taskId();
        long deadline = System.currentTimeMillis() + timeoutMs;
        String output = null;
        String finalStatus = null;
        while (System.currentTimeMillis() < deadline) {
            Execution execution = executionMapper.selectOne(new LambdaQueryWrapper<Execution>()
                    .eq(Execution::getTaskId, taskId).last("LIMIT 1"));
            if (execution != null && Execution.isTerminal(execution.getStatus())) {
                finalStatus = execution.getStatus();
                if (Execution.STATUS_SUCCEEDED.equals(execution.getStatus())) {
                    output = firstTextArtifact(execution.getTaskId());
                } else {
                    throw new IllegalStateException("任务失败: " + execution.getErrorCode());
                }
                break;
            }
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        if (finalStatus == null) {
            throw new IllegalStateException("任务超时（" + timeoutMs + "ms）");
        }
        return output == null ? "" : output;
    }

    private record AppKeyGuard(String appKeyId, String tenantId) {
    }

    private AppKeyGuard systemKey() {
        String configured = sysConfigService.get("workflow.system-appkey");
        String keyId = configured == null || configured.isBlank() ? systemAppKeyId : configured.trim();
        var appKey = appKeyMapper.selectOne(new LambdaQueryWrapper<com.skill.platform.gateway.dal.entity.AppKey>()
                .eq(com.skill.platform.gateway.dal.entity.AppKey::getAppKeyId, keyId)
                .eq(com.skill.platform.gateway.dal.entity.AppKey::getStatus, 1)
                .last("LIMIT 1"));
        if (appKey == null) {
            throw new BizException(ErrorCode.INTERNAL_ERROR,
                    "引擎系统 AppKey 未配置（workflow.system-appkey / " + keyId + "）");
        }
        return new AppKeyGuard(appKey.getAppKeyId(), appKey.getTenantId());
    }

    /** 首个文本产物内容（截断 4000 字符） */
    private String firstTextArtifact(String taskId) {
        List<Artifact> artifacts = artifactMapper.selectList(new LambdaQueryWrapper<Artifact>()
                .eq(Artifact::getTaskId, taskId).orderByAsc(Artifact::getId));
        for (Artifact artifact : artifacts) {
            String type = artifact.getType() == null ? "" : artifact.getType().toLowerCase();
            String contentType = artifact.getContentType() == null ? "" : artifact.getContentType();
            boolean textual = type.equals("text") || type.equals("json") || type.equals("markdown")
                    || contentType.startsWith("text/") || contentType.contains("json");
            if (!textual) {
                continue;
            }
            try {
                byte[] bytes = objectStorage.get(artifact.getOssKey());
                if (bytes != null) {
                    return new String(bytes, StandardCharsets.UTF_8);
                }
            } catch (Exception ignore) {
                // 读取失败继续下一个产物
            }
        }
        return "";
    }

    private void markCase(String runId, Long caseId, String expect, String target,
                          String errorMessage, String actualOutput, String judgeDetail,
                          Double score, Long latencyMs) {
        LambdaUpdateWrapper<EvalCaseResult> wrapper = new LambdaUpdateWrapper<EvalCaseResult>()
                .eq(EvalCaseResult::getRunId, runId)
                .eq(EvalCaseResult::getCaseId, caseId)
                .eq(EvalCaseResult::getStatus, expect)
                .set(EvalCaseResult::getStatus, target)
                .set(EvalCaseResult::getFinishedAt, LocalDateTime.now());
        if (errorMessage != null) {
            wrapper.set(EvalCaseResult::getErrorMessage, errorMessage);
        }
        if (actualOutput != null) {
            wrapper.set(EvalCaseResult::getActualOutput, actualOutput);
        }
        if (judgeDetail != null) {
            wrapper.set(EvalCaseResult::getJudgeDetail, judgeDetail);
        }
        if (score != null) {
            wrapper.set(EvalCaseResult::getScore, BigDecimal.valueOf(score)
                    .setScale(1, RoundingMode.HALF_UP));
        }
        if (latencyMs != null) {
            wrapper.set(EvalCaseResult::getLatencyMs, latencyMs);
        }
        resultMapper.update(null, wrapper);
    }

    // ------------------------------------------------------------------
    // 汇总 / 取消 / 视图
    // ------------------------------------------------------------------

    /** 聚合：passed/failed/error/pass_rate/avg/p95 → 终态（条件更新，仅 RUNNING 可终态） */
    private void finalizeRun(String runId) {
        EvalRun run = runMapper.selectOne(new LambdaQueryWrapper<EvalRun>()
                .eq(EvalRun::getRunId, runId).last("LIMIT 1"));
        if (run == null || !EvalRun.STATUS_RUNNING.equals(run.getStatus())) {
            return;
        }
        List<EvalCaseResult> results = resultMapper.selectList(
                new LambdaQueryWrapper<EvalCaseResult>()
                        .eq(EvalCaseResult::getRunId, runId));
        int passed = 0, failed = 0, error = 0;
        List<Long> latencies = new ArrayList<>();
        double scoreSum = 0;
        int scoreCount = 0;
        for (EvalCaseResult r : results) {
            switch (r.getStatus() == null ? "" : r.getStatus()) {
                case EvalCaseResult.STATUS_PASSED -> passed++;
                case EvalCaseResult.STATUS_FAILED -> failed++;
                case EvalCaseResult.STATUS_ERROR -> error++;
                default -> { /* SKIPPED/PENDING */ }
            }
            if (r.getLatencyMs() != null) {
                latencies.add(r.getLatencyMs());
            }
            if (r.getScore() != null) {
                scoreSum += r.getScore().doubleValue();
                scoreCount++;
            }
        }
        int total = run.getTotal() == null ? results.size() : run.getTotal();
        Integer passRate = (total - error) <= 0 ? null
                : (int) Math.round(passed * 100.0 / (total - error));
        BigDecimal avgScore = scoreCount == 0 ? null
                : BigDecimal.valueOf(scoreSum / scoreCount).setScale(1, RoundingMode.HALF_UP);
        BigDecimal p95 = null;
        if (!latencies.isEmpty()) {
            latencies.sort(Long::compareTo);
            int idx = Math.min((int) Math.ceil(latencies.size() * 0.95) - 1, latencies.size() - 1);
            p95 = BigDecimal.valueOf(latencies.get(Math.max(idx, 0)));
        }
        String terminal;
        if (passed == total) {
            terminal = EvalRun.STATUS_SUCCEEDED;
        } else if (passed == 0) {
            terminal = EvalRun.STATUS_FAILED;
        } else {
            terminal = EvalRun.STATUS_PARTIAL;
        }
        int fin = runMapper.update(null, new LambdaUpdateWrapper<EvalRun>()
                .eq(EvalRun::getRunId, runId)
                .eq(EvalRun::getStatus, EvalRun.STATUS_RUNNING)
                .set(EvalRun::getStatus, terminal)
                .set(EvalRun::getPassed, passed)
                .set(EvalRun::getFailed, failed)
                .set(EvalRun::getErrorCount, error)
                .set(EvalRun::getPassRate, passRate)
                .set(EvalRun::getAvgScore, avgScore)
                .set(EvalRun::getP95LatencyMs, p95 == null ? null : p95.longValue())
                .set(EvalRun::getFinishedAt, LocalDateTime.now()));
        if (fin == 1) {
            log.info("eval run finalized: run={}, status={}, passRate={}", runId, terminal, passRate);
        }
    }

    /** 取消：RUNNING → CANCELLED；未终态用例 SKIPPED（在途用例自然收敛后不再覆盖汇总） */
    public Map<String, Object> cancel(String runId) {
        int updated = runMapper.update(null, new LambdaUpdateWrapper<EvalRun>()
                .eq(EvalRun::getRunId, runId)
                .eq(EvalRun::getStatus, EvalRun.STATUS_RUNNING)
                .set(EvalRun::getStatus, EvalRun.STATUS_CANCELLED)
                .set(EvalRun::getFinishedAt, LocalDateTime.now()));
        if (updated == 1) {
            resultMapper.update(null, new LambdaUpdateWrapper<EvalCaseResult>()
                    .eq(EvalCaseResult::getRunId, runId)
                    .in(EvalCaseResult::getStatus, EvalCaseResult.STATUS_PENDING)
                    .set(EvalCaseResult::getStatus, EvalCaseResult.STATUS_SKIPPED)
                    .set(EvalCaseResult::getFinishedAt, LocalDateTime.now()));
        }
        return runView(runId);
    }

    public Map<String, Object> runView(String runId) {
        EvalRun run = runMapper.selectOne(new LambdaQueryWrapper<EvalRun>()
                .eq(EvalRun::getRunId, runId).last("LIMIT 1"));
        if (run == null) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "评测运行不存在: " + runId);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("runId", run.getRunId());
        out.put("datasetCode", run.getDatasetCode());
        out.put("targetAgentCode", run.getTargetAgentCode());
        out.put("targetVersion", run.getTargetVersion());
        out.put("runtimeType", run.getRuntimeType());
        out.put("status", run.getStatus());
        out.put("total", run.getTotal());
        out.put("passed", run.getPassed());
        out.put("failed", run.getFailed());
        out.put("errorCount", run.getErrorCount());
        out.put("passRate", run.getPassRate());
        out.put("avgScore", run.getAvgScore());
        out.put("p95LatencyMs", run.getP95LatencyMs());
        out.put("errorMessage", run.getErrorMessage());
        out.put("triggeredBy", run.getTriggeredBy());
        out.put("createdAt", run.getCreatedAt() == null ? null : run.getCreatedAt().toString());
        out.put("finishedAt", run.getFinishedAt() == null ? null : run.getFinishedAt().toString());
        return out;
    }

    public Map<String, Object> listRuns(String datasetCode, String targetAgentCode,
                                        int pageNo, int pageSize) {
        LambdaQueryWrapper<EvalRun> wrapper = new LambdaQueryWrapper<>();
        if (datasetCode != null && !datasetCode.isBlank()) {
            wrapper.eq(EvalRun::getDatasetCode, datasetCode);
        }
        if (targetAgentCode != null && !targetAgentCode.isBlank()) {
            wrapper.eq(EvalRun::getTargetAgentCode, targetAgentCode);
        }
        wrapper.orderByDesc(EvalRun::getId);
        Page<EvalRun> page = runMapper.selectPage(
                new Page<>(Math.max(pageNo, 1), Math.min(Math.max(pageSize, 1), 100)), wrapper);
        List<Map<String, Object>> rows = page.getRecords().stream()
                .map(r -> runView(r.getRunId())).toList();
        return Map.of("total", page.getTotal(), "pageNo", page.getCurrent(),
                "pageSize", page.getSize(), "rows", rows);
    }

    public List<Map<String, Object>> caseResults(String runId) {
        return resultMapper.selectList(new LambdaQueryWrapper<EvalCaseResult>()
                .eq(EvalCaseResult::getRunId, runId).orderByAsc(EvalCaseResult::getSeq))
                .stream().map(r -> {
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("caseName", r.getCaseName());
                    out.put("status", r.getStatus());
                    out.put("score", r.getScore());
                    out.put("input", r.getInput());
                    out.put("actualOutput", r.getActualOutput());
                    out.put("expected", r.getExpected());
                    out.put("judgeDetail", r.getJudgeDetail());
                    out.put("latencyMs", r.getLatencyMs());
                    out.put("errorMessage", r.getErrorMessage());
                    return out;
                }).toList();
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private EvalDataset mustGetDataset(String datasetCode) {
        EvalDataset dataset = datasetMapper.selectOne(new LambdaQueryWrapper<EvalDataset>()
                .eq(EvalDataset::getDatasetCode, datasetCode).last("LIMIT 1"));
        if (dataset == null) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "评测集不存在: " + datasetCode);
        }
        return dataset;
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }

    private boolean hasRunningRun(Long datasetId) {
        return runMapper.selectCount(new LambdaQueryWrapper<EvalRun>()
                .eq(EvalRun::getDatasetId, datasetId)
                .eq(EvalRun::getStatus, EvalRun.STATUS_RUNNING)) > 0;
    }
}
