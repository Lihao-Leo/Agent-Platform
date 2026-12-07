package com.skill.platform.gateway.remote;

import com.fasterxml.jackson.databind.JsonNode;
import com.skill.platform.gateway.common.BizException;
import com.skill.platform.gateway.common.ErrorCode;
import com.skill.platform.gateway.service.JsonCodec;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 极简 MCP 客户端（V3.2，Streamable HTTP 传输，零额外依赖）：
 * initialize（取 Mcp-Session-Id）→ notifications/initialized → tools/list → tools/call。
 * 响应兼容 JSON 与 SSE 帧（data: 行）两种回包形态。
 *
 * <p>约定契约：Agent 侧暴露一个工具（默认取 tools/list 首个），入参
 * {"instructions":"...","context":{...}}，出参 content[].text 拼接为输出。
 */
@Slf4j
@Component
public class McpHttpClient {

    public static final String PROTOCOL_VERSION = "2025-06-18";

    /** 强制 HTTP/1.1：JDK HttpClient 默认对明文连接发 h2c Upgrade,而多数 MCP 服务端
     *  (uvicorn/Node) 对带 Upgrade 头的请求会丢 body —— 显式 1.1 保证 body 可靠送达。 */
    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    /** endpoint → 已建立的 Mcp-Session-Id（initialize 一次复用；服务端 404/400 时重建） */
    private final Map<String, String> sessions = new ConcurrentHashMap<>();

    /** 调用结果 */
    public record McpResult(String tool, String text, boolean isError, String raw) {
    }

    /** 全流程调用：initialize（会话失效自动重握手一次）→ tools/call */
    public McpResult callTool(String endpoint, String tool, String instructions,
                              JsonNode context, long timeoutMs) {
        return callTool(endpoint, tool, instructions, context, timeoutMs, null);
    }

    /** 同上，附额外鉴权头（注册中心 auth_type 注入） */
    public McpResult callTool(String endpoint, String tool, String instructions,
                              JsonNode context, long timeoutMs,
                              Map<String, String> extraHeaders) {
        JsonNode arguments = JsonCodec.tree(JsonCodec.write(toolArguments(instructions, context)));
        return callToolRaw(endpoint, tool, arguments, timeoutMs, extraHeaders);
    }

    /** 任意入参契约调用（对话契约 {message,history,context} 等非默认形态使用） */
    public McpResult callToolRaw(String endpoint, String tool, JsonNode arguments,
                                 long timeoutMs, Map<String, String> extraHeaders) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        try {
            String args = JsonCodec.write(arguments);
            McpResult result = callOnce(endpoint, tool, args, timeoutMs, false, extraHeaders);
            if (result == null) {
                // 会话失效 → 重握手重试一次
                sessions.remove(endpoint);
                result = callOnce(endpoint, tool, args, timeoutMs, true, extraHeaders);
            }
            if (result == null) {
                throw new BizException(ErrorCode.INTERNAL_ERROR, "MCP 调用失败：会话重握手后仍无响应");
            }
            return result;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR,
                    "MCP 调用异常: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        } finally {
            log.debug("mcp call done: endpoint={}, tool={}, budgetLeftMs={}",
                    endpoint, tool, Math.max(0, deadline - System.currentTimeMillis()));
        }
    }

    /** tools/list（注册中心刷新聚合用）：返回 [{name,description,inputSchema}] 原始 JSON 文本 */
    public String listTools(String endpoint, long timeoutMs, Map<String, String> extraHeaders) {
        try {
            String sessionId = ensureSession(endpoint, false, extraHeaders);
            var builder = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(Math.max(timeoutMs / 1000, 10)))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json, text/event-stream")
                    .header("MCP-Protocol-Version", PROTOCOL_VERSION)
                    .POST(HttpRequest.BodyPublishers.ofString(JsonCodec.write(Map.of(
                            "jsonrpc", "2.0", "id", 3, "method", "tools/list",
                            "params", Map.of()))));
            if (!sessionId.isEmpty()) {
                builder.header("Mcp-Session-Id", sessionId);
            }
            if (extraHeaders != null) {
                extraHeaders.forEach(builder::header);
            }
            HttpResponse<String> resp = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                throw new BizException(ErrorCode.INTERNAL_ERROR,
                        "tools/list 返回 " + resp.statusCode() + ": " + truncate(resp.body(), 200));
            }
            JsonNode reply = parseReply(resp);
            JsonNode tools = reply == null ? null : reply.path("result").path("tools");
            if (tools == null || !tools.isArray()) {
                throw new BizException(ErrorCode.INTERNAL_ERROR, "tools/list 无有效结果");
            }
            return JsonCodec.write(tools);
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR,
                    "tools/list 异常: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
    }

    /** 存活探测（ping） */
    public boolean ping(String endpoint) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(5))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json, text/event-stream")
                    .header("MCP-Protocol-Version", PROTOCOL_VERSION)
                    .POST(HttpRequest.BodyPublishers.ofString(JsonCodec.write(Map.of(
                            "jsonrpc", "2.0", "id", 1, "method", "ping"))))
                    .build();
            HttpResponse<String> resp = http.send(request, HttpResponse.BodyHandlers.ofString());
            return resp.statusCode() == 200;
        } catch (Exception e) {
            return false;
        }
    }

    // ------------------------------------------------------------------
    // internals
    // ------------------------------------------------------------------

    /** 单次尝试；返回 null = 会话失效需重握手 */
    private McpResult callOnce(String endpoint, String tool, String argsJson,
                               long timeoutMs, boolean forceInitialize,
                               Map<String, String> extraHeaders) throws Exception {
        String sessionId = ensureSession(endpoint, forceInitialize, extraHeaders);
        List<Map<Object, Object>> payloads = new ArrayList<>();
        if (!sessionId.isEmpty()) {
            // 会话模式：先补 initialized 通知（协议要求）
            payloads.add(Map.of("jsonrpc", "2.0", "method", "notifications/initialized"));
        }
        payloads.add(Map.of(
                "jsonrpc", "2.0",
                "id", 2,
                "method", "tools/call",
                "params", Map.of(
                        "name", tool,
                        "arguments", JsonCodec.tree(argsJson))));
        for (int i = 0; i < payloads.size(); i++) {
            boolean last = i == payloads.size() - 1;
            var builder = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(Math.max(timeoutMs / 1000, 10)))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json, text/event-stream")
                    .header("MCP-Protocol-Version", PROTOCOL_VERSION)
                    .POST(HttpRequest.BodyPublishers.ofString(JsonCodec.write(payloads.get(i))));
            if (!sessionId.isEmpty()) {
                builder.header("Mcp-Session-Id", sessionId);
            }
            if (extraHeaders != null) {
                extraHeaders.forEach(builder::header);
            }
            HttpResponse<String> resp = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            if (!last) {
                continue; // 通知无响应体（202）
            }
            if (resp.statusCode() == 404 || resp.statusCode() == 400) {
                return null; // 会话失效/无状态服务不支持会话头 → 交由上层重握手
            }
            if (resp.statusCode() != 200) {
                throw new BizException(ErrorCode.INTERNAL_ERROR,
                        "MCP 端点返回 " + resp.statusCode() + ": " + truncate(resp.body(), 200));
            }
            resp.headers().firstValue("Mcp-Session-Id").ifPresent(sid -> sessions.put(endpoint, sid));
            JsonNode reply = parseReply(resp);
            if (reply == null || !reply.has("result")) {
                String err = reply == null ? "无响应" : truncate(
                        reply.path("error").path("message").asText(String.valueOf(reply)), 200);
                throw new BizException(ErrorCode.INTERNAL_ERROR, "MCP tools/call 失败: " + err);
            }
            JsonNode result = reply.path("result");
            StringBuilder text = new StringBuilder();
            for (JsonNode block : result.path("content")) {
                if ("text".equals(block.path("type").asText())) {
                    if (text.length() > 0) {
                        text.append('\n');
                    }
                    text.append(block.path("text").asText());
                }
            }
            return new McpResult(tool,
                    text.length() == 0 ? result.path("structuredContent").toString() : text.toString(),
                    result.path("isError").asBoolean(false), truncate(resp.body(), 1000));
        }
        return null;
    }

    private String ensureSession(String endpoint, boolean force,
                                 Map<String, String> extraHeaders) throws Exception {
        String existing = sessions.get(endpoint);
        if (existing != null && !force) {
            return existing;
        }
        HttpRequest.Builder request = HttpRequest.newBuilder()
                .uri(URI.create(endpoint))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .header("MCP-Protocol-Version", PROTOCOL_VERSION)
                .POST(HttpRequest.BodyPublishers.ofString(JsonCodec.write(Map.of(
                        "jsonrpc", "2.0", "id", 1, "method", "initialize",
                        "params", Map.of(
                                "protocolVersion", PROTOCOL_VERSION,
                                "capabilities", Map.of(),
                                "clientInfo", Map.of("name", "skillgate-engine", "version", "3.2"))))));
        if (extraHeaders != null) {
            extraHeaders.forEach(request::header);
        }
        HttpRequest initRequest = request.build();
        HttpResponse<String> resp = http.send(initRequest, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) {
            throw new BizException(ErrorCode.INTERNAL_ERROR,
                    "MCP initialize 失败（" + resp.statusCode() + "）: " + truncate(resp.body(), 200));
        }
        String sessionId = resp.headers().firstValue("Mcp-Session-Id").orElse("");
        if (!sessionId.isEmpty()) {
            sessions.put(endpoint, sessionId);
            // initialized 通知（无 body 期待）
            HttpRequest notify = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(5))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json, text/event-stream")
                    .header("MCP-Protocol-Version", PROTOCOL_VERSION)
                    .header("Mcp-Session-Id", sessionId)
                    .POST(HttpRequest.BodyPublishers.ofString(JsonCodec.write(Map.of(
                            "jsonrpc", "2.0", "method", "notifications/initialized"))))
                    .build();
            try {
                http.send(notify, HttpResponse.BodyHandlers.ofString());
            } catch (Exception ignore) {
                // 通知失败不阻断（无状态服务忽略）
            }
        }
        return sessionId;
    }

    /** 响应解析：JSON 直回或 SSE 帧（取与请求 id 匹配的最后一条 data） */
    private JsonNode parseReply(HttpResponse<String> resp) {
        String contentType = resp.headers().firstValue("Content-Type").orElse("");
        String body = resp.body();
        if (contentType.contains("text/event-stream")) {
            JsonNode last = null;
            for (String line : body.split("\n")) {
                if (line.startsWith("data:")) {
                    String payload = line.substring(5).trim();
                    if (payload.isEmpty()) {
                        continue;
                    }
                    try {
                        JsonNode node = JsonCodec.tree(payload);
                        if (node.has("id") || node.has("result") || node.has("error")) {
                            last = node;
                        }
                    } catch (Exception ignore) {
                        // 非 JSON 帧（注释/心跳）跳过
                    }
                }
            }
            return last;
        }
        try {
            return JsonCodec.tree(body);
        } catch (Exception e) {
            return null;
        }
    }

    private Map<String, Object> toolArguments(String instructions, JsonNode context) {
        return Map.of(
                "instructions", instructions == null ? "" : instructions,
                "context", context == null ? Map.of() : context);
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }
}
