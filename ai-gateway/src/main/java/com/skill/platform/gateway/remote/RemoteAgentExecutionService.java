package com.skill.platform.gateway.remote;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.skill.platform.gateway.common.Ids;
import com.skill.platform.gateway.dal.entity.Artifact;
import com.skill.platform.gateway.dal.entity.Execution;
import com.skill.platform.gateway.dal.mapper.ArtifactMapper;
import com.skill.platform.gateway.dal.mapper.ExecutionMapper;
import com.skill.platform.gateway.infra.ObjectStorage;
import com.skill.platform.gateway.service.ExecuteService;
import com.skill.platform.gateway.service.AgentDtos.AgentExecuteRequest;
import com.skill.platform.gateway.service.JsonCodec;
import com.skill.platform.gateway.security.CallerContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Map;

/**
 * 远程 Agent 执行编排（V3.2）：保持「一次调用 = 一个 execution」不变量——
 * 受理即创建 RUNNING 执行记录（观测/查询/归因与沙箱任务同构），
 * 经 Nacos 发现 + MCP 协议调用业务服务，终态回填 execution，
 * 输出落 OSS artifacts（复用产物预览/下载链路）。
 *
 * <p>哨兵约定：skill_code=agentCode、package_sha256="REMOTE-MCP"、hold_id=NULL（不计费）。
 * 本路径不经五关（无 Skill 定价可冻结）；远程治理配额为后续阶段项。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RemoteAgentExecutionService {

    public static final String REMOTE_PACKAGE_SENTINEL = "REMOTE-MCP";
    public static final String DEFAULT_MCP_PATH = "/mcp";

    private final ExecutionMapper executionMapper;
    private final ArtifactMapper artifactMapper;
    private final ObjectStorage objectStorage;
    private final RemoteAgentInvoker invoker;

    /**
     * 受理并异步发起远程调用。
     *
     * @param onTerminal 终态回调 (output, error)：引擎回填节点输出并推进 run；开放面传 null
     * @return taskId（RUNNING）
     */
    public String submit(CallerContext caller, ExecuteService.AgentExecContext ctx,
                         AgentExecuteRequest request,
                         java.util.function.BiConsumer<String, String> onTerminal) {
        JsonNode config = JsonCodec.treeOrEmpty(ctx.config());
        String serviceName = config.path("serviceName").asText(null);
        String endpointOverride = config.path("endpointOverride").asText(null);
        String tool = config.path("tool").asText(null);
        Long timeoutMs = config.path("timeoutMs").isNumber()
                ? config.path("timeoutMs").asLong() : null;

        RemoteAgentInvoker.McpTarget target = invoker.resolve(
                serviceName == null || serviceName.isBlank()
                        ? "mcp-agent-" + ctx.agentCode() : serviceName,
                endpointOverride, tool, timeoutMs);

        String taskId = Ids.next("task_");
        String instructions = request == null ? null : request.instructions();
        JsonNode context = request == null ? null : request.context();
        String contextJson = context == null ? null : context.toString();

        // 入参存档（对齐沙箱惯例：input_ref 指向 OSS input.json，排查/retry 数据源）
        String inputRef = caller.tenantId() + "/inputs/" + taskId + ".json";
        objectStorage.put(inputRef, JsonCodec.write(java.util.Map.of(
                        "skillCode", ctx.agentCode(),
                        "version", ctx.agentVersion(),
                        "count", 1,
                        "materials", java.util.List.of(),
                        "instructions", instructions == null ? "" : instructions,
                        "context", context == null ? Map.of() : context))
                .getBytes(StandardCharsets.UTF_8), "application/json");

        Execution execution = new Execution();
        execution.setTaskId(taskId);
        execution.setClientRequestId(request == null ? null : request.clientRequestId());
        execution.setAppKeyId(caller.appKeyId());
        execution.setTenantId(caller.tenantId());
        execution.setSkillCode(ctx.agentCode()); // 哨兵：远程任务以 Agent 编码为检索主体
        execution.setSkillVersion(ctx.agentVersion());
        execution.setAgentId(ctx.agentId());
        execution.setAgentCode(ctx.agentCode());
        execution.setAgentVersion(ctx.agentVersion());
        execution.setPackageSha256(REMOTE_PACKAGE_SENTINEL);
        execution.setInputRef(inputRef);
        execution.setContext(contextJson);
        execution.setExpectedCount(1);
        execution.setCountOverridden(0);
        execution.setOutputConfigSnapshot("{\"timeoutSeconds\":" + (target.timeoutMs() / 1000) + "}");
        execution.setPricingSnapshot("{\"mode\":\"FREE\",\"runtime\":\"REMOTE_MCP\"}");
        execution.setStatus(Execution.STATUS_RUNNING);
        execution.setCallbackStatus("NO_CALLBACK");
        execution.setModelCalls(0);
        execution.setTokensUsed(0);
        execution.setCreatedBy(caller.appKeyId());
        execution.setStartedAt(LocalDateTime.now());
        executionMapper.insert(execution);

        invoker.submit(target, instructions, context, (output, error) ->
                complete(taskId, caller.tenantId(), output, error));
        // onTerminal 经注册表在终态落库后执行（见 withTerminalCallback/complete）
        return withTerminalCallback(taskId, onTerminal);
    }

    /** 终态回调注册（taskId → 回调）；complete 完成落库后执行 */
    private final java.util.concurrent.ConcurrentHashMap<String,
            java.util.function.BiConsumer<String, String>> terminalCallbacks =
            new java.util.concurrent.ConcurrentHashMap<>();

    private String withTerminalCallback(String taskId,
                                        java.util.function.BiConsumer<String, String> onTerminal) {
        if (onTerminal != null) {
            terminalCallbacks.put(taskId, onTerminal);
        }
        return taskId;
    }

    /** 终态回填：SUCCEEDED 落产物（OSS + artifact 表）；FAILED 落错误。幂等（条件更新 RUNNING）。 */
    private void complete(String taskId, String tenantId, String output, String error) {
        String targetStatus = error == null ? Execution.STATUS_SUCCEEDED : Execution.STATUS_FAILED;
        LambdaUpdateWrapper<Execution> wrapper = new LambdaUpdateWrapper<Execution>()
                .eq(Execution::getTaskId, taskId)
                .eq(Execution::getStatus, Execution.STATUS_RUNNING)
                .set(Execution::getStatus, targetStatus)
                .set(Execution::getFinishedAt, LocalDateTime.now());
        if (error != null) {
            wrapper.set(Execution::getErrorCode, "REMOTE_FAILED")
                    .set(Execution::getErrorMessage, truncate(error, 1800));
        }
        int updated = executionMapper.update(null, wrapper);
        if (updated == 0) {
            log.warn("remote execution already terminal (cancel race): task={}", taskId);
        } else if (error == null) {
            try {
                saveOutputArtifact(taskId, tenantId, output);
            } catch (Exception e) {
                log.error("remote output artifact save failed: task={}", taskId, e);
            }
        }
        java.util.function.BiConsumer<String, String> callback = terminalCallbacks.remove(taskId);
        if (callback != null) {
            try {
                callback.accept(output, error);
            } catch (Exception e) {
                log.warn("remote terminal callback failed: task={}", taskId, e);
            }
        }
    }

    /** 输出文本落 OSS + artifact 表（ExecutionView 终态产物预览/下载自动带出） */
    private void saveOutputArtifact(String taskId, String tenantId, String output) {
        if (output == null || output.isBlank()) {
            return;
        }
        String artifactId = Ids.next("art_");
        String ossKey = tenantId + "/artifacts/" + taskId + "/output.txt";
        byte[] bytes = output.getBytes(StandardCharsets.UTF_8);
        objectStorage.put(ossKey, bytes, "text/plain");
        Artifact artifact = new Artifact();
        artifact.setArtifactId(artifactId);
        artifact.setTaskId(taskId);
        artifact.setTenantId(tenantId);
        artifact.setType("text");
        artifact.setOssKey(ossKey);
        artifact.setFileSize((long) bytes.length);
        artifact.setContentType("text/plain");
        artifact.setMeta("{\"runtime\":\"REMOTE_MCP\"}");
        artifactMapper.insert(artifact);
    }

    /** 远程任务直接取消（画布终止/开放面取消复用既有取消链路时无需此方法——保留给超时清扫） */
    public void failTimeout(String taskId, long timeoutMs) {
        int updated = executionMapper.update(null, new LambdaUpdateWrapper<Execution>()
                .eq(Execution::getTaskId, taskId)
                .eq(Execution::getStatus, Execution.STATUS_RUNNING)
                .set(Execution::getStatus, Execution.STATUS_FAILED)
                .set(Execution::getErrorCode, "TIMEOUT")
                .set(Execution::getErrorMessage, "远程调用超时（"
                        + Duration.ofMillis(timeoutMs).toSeconds() + "s）")
                .set(Execution::getFinishedAt, LocalDateTime.now()));
        if (updated == 1) {
            java.util.function.BiConsumer<String, String> callback = terminalCallbacks.remove(taskId);
            if (callback != null) {
                try {
                    callback.accept(null, "远程调用超时（"
                            + Duration.ofMillis(timeoutMs).toSeconds() + "s）");
                } catch (Exception ignore) {
                    // 推进失败由下轮 tick 收敛
                }
            }
        }
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }
}
