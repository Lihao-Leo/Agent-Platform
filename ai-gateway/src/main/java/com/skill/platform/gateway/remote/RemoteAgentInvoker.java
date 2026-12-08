package com.skill.platform.gateway.remote;

import com.fasterxml.jackson.databind.JsonNode;
import com.skill.platform.gateway.service.JsonCodec;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Map;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;

/**
 * 远程 Agent 异步调用器（V3.2）：MCP Streamable HTTP，专用线程池，
 * 超时即失败；完成/失败经 callback 回传（引擎回填 execution 终态与节点输出）。
 *
 * <p>端点解析：config.endpointOverride 直连（本地/测试）优先；
 * 否则 Nacos 按服务名发现（约定 MCP 端点 = baseUrl + /mcp）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RemoteAgentInvoker {

    /** 解析后的调用目标 */
    public record McpTarget(String endpoint, String tool, long timeoutMs) {
    }

    private final McpHttpClient mcpHttpClient;
    private final NacosAgentDiscovery discovery;
    private final ServiceCircuitBreakers breakers;

    /**
     * 平台调用身份（V3.8 信任边界）：配置后所有远程 Agent 调用自动带
     * X-Platform-Token 头——Agent 侧 SDK（agentgate-sdk PlatformAuth）校验，
     * 防止绕过平台治理（授权/配额/审计）直连 Agent。与运行侧遥测
     * X-Agent-Token 同源共享密钥。
     */
    @Value("${skill-platform.remote-agent.internal-token:}")
    private String internalToken;

    /** 平台身份头（未配置共享密钥 = 本地/测试模式，不带头） */
    private Map<String, String> callerHeaders() {
        return internalToken == null || internalToken.isBlank()
                ? null : Map.of("X-Platform-Token", internalToken);
    }

    private final ExecutorService executor = Executors.newFixedThreadPool(8, (Runnable r) -> {
        Thread t = new Thread(r, "remote-agent-invoker-" + COUNTER.incrementAndGet());
        t.setDaemon(true);
        return t;
    });

    private static final AtomicInteger COUNTER = new AtomicInteger();

    /**
     * 异步发起 MCP 调用。
     *
     * @param callback (outputText, errorMessage)：成功时 error 为 null；失败时 output 为 null
     */
    public void submit(McpTarget target, String instructions, JsonNode context,
                       BiConsumer<String, String> callback) {
        executor.submit(() -> {
            try {
                McpHttpClient.McpResult result = mcpHttpClient.callTool(
                        target.endpoint(), target.tool(), instructions, context,
                        target.timeoutMs(), callerHeaders());
                if (result.isError()) {
                    callback.accept(null, "Agent 返回错误: " + result.text());
                } else {
                    callback.accept(result.text(), null);
                }
            } catch (Exception e) {
                log.error("remote agent invoke failed: endpoint={}, tool={}",
                        target.endpoint(), target.tool(), e);
                callback.accept(null, "远程调用失败: " + (e.getMessage() == null
                        ? e.getClass().getSimpleName() : e.getMessage()));
            }
        });
    }

    /** 同步调用（对话契约等任意入参形态）：熔断 fail-fast + 结果回灌状态机 */
    public McpHttpClient.McpResult callToolSync(McpTarget target, String argumentsJson,
                                                long timeoutMs) {
        String breakerKey = "remote-agent:" + target.endpoint();
        if (!breakers.tryAcquire(breakerKey)) {
            throw new com.skill.platform.gateway.common.BizException(
                    com.skill.platform.gateway.common.ErrorCode.SERVICE_UNAVAILABLE,
                    "远程 Agent 熔断中（" + target.endpoint() + "），请稍后重试");
        }
        try {
            JsonNode arguments = com.skill.platform.gateway.service.JsonCodec.tree(argumentsJson);
            McpHttpClient.McpResult result = mcpHttpClient.callToolRaw(target.endpoint(),
                    target.tool(), arguments, timeoutMs, callerHeaders());
            breakers.record(breakerKey, !result.isError() && result.text() != null);
            return result;
        } catch (com.skill.platform.gateway.common.BizException e) {
            // 连接/超时类异常计入失败（业务 4xx 语义异常不计）
            boolean connectivity = e.errorCode() == com.skill.platform.gateway.common.ErrorCode.INTERNAL_ERROR
                    || e.errorCode() == com.skill.platform.gateway.common.ErrorCode.SERVICE_UNAVAILABLE;
            breakers.record(breakerKey, !connectivity);
            throw e;
        } catch (Exception e) {
            breakers.record(breakerKey, false);
            throw new com.skill.platform.gateway.common.BizException(
                    com.skill.platform.gateway.common.ErrorCode.INTERNAL_ERROR,
                    "远程调用失败: " + (e.getMessage() == null
                            ? e.getClass().getSimpleName() : e.getMessage()));
        }
    }

    /** 端点解析（提交前同步调用，便于失败快速落节点） */
    public McpTarget resolve(String serviceName, String endpointOverride, String tool,
                             Long timeoutMs) {
        String base = endpointOverride != null && !endpointOverride.isBlank()
                ? endpointOverride.trim()
                : discovery.resolveBaseUrl(serviceName);
        String endpoint = base.endsWith("/mcp") ? base : base + "/mcp";
        return new McpTarget(endpoint,
                tool == null || tool.isBlank() ? "run" : tool,
                timeoutMs == null || timeoutMs <= 0 ? 120_000L : timeoutMs);
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }
}
