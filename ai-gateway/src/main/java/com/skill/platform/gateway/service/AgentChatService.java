package com.skill.platform.gateway.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.skill.platform.gateway.common.BizException;
import com.skill.platform.gateway.common.ErrorCode;
import com.skill.platform.gateway.common.Ids;
import com.skill.platform.gateway.dal.entity.Agent;
import com.skill.platform.gateway.dal.entity.AgentSession;
import com.skill.platform.gateway.dal.entity.AgentSessionMessage;
import com.skill.platform.gateway.dal.entity.AgentVersion;
import com.skill.platform.gateway.dal.mapper.AgentSessionMapper;
import com.skill.platform.gateway.dal.mapper.AgentSessionMessageMapper;
import com.skill.platform.gateway.remote.McpHttpClient;
import com.skill.platform.gateway.remote.RemoteAgentInvoker;
import com.skill.platform.gateway.security.CallerContext;
import com.skill.platform.gateway.service.ExecuteService.AgentExecContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 对话服务（V3.4）：会话态 Agent API——会话存储、多轮历史窗口注入、SSE 流式管道。
 *
 * <p>运行时边界：仅 REMOTE_MCP（业务自持对话服务，低延迟）；SANDBOX 为分钟级异步任务态，
 * 对话请求明确拒绝。平台价值 additive：会话存储/上下文注入/审计留存/流式交付，
 * 调用协议 = MCP tools/call，入参 {"message","history":[{role,content}...],"context"}。
 *
 * <p>流式口径：SSE 事件 meta → delta*（按自然边界分片）→ done；token 级真流式待
 * MCP Streamable HTTP 双向流能力（业务服务侧）就绪后接入，管道已就绪。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentChatService {

    /** 默认历史窗口（条数，含双方）；agent_version.config.historyWindow 可覆盖 */
    @Value("${skill-platform.chat.history-window:10}")
    private int defaultHistoryWindow;

    @Value("${skill-platform.chat.timeout-ms:120000}")
    private long defaultTimeoutMs;

    private final AgentSessionMapper sessionMapper;
    private final AgentSessionMessageMapper messageMapper;
    private final AgentService agentService;
    private final AgentQuotaService agentQuotaService;
    private final PromptSanitizer promptSanitizer;
    private final RemoteAgentInvoker remoteInvoker;

    private final ExecutorService chatExecutor = Executors.newFixedThreadPool(8, (Runnable r) -> {
        Thread t = new Thread(r, "agent-chat-" + CHAT_COUNTER.incrementAndGet());
        t.setDaemon(true);
        return t;
    });

    private static final java.util.concurrent.atomic.AtomicInteger CHAT_COUNTER =
            new java.util.concurrent.atomic.AtomicInteger();

    // ------------------------------------------------------------------
    // DTO
    // ------------------------------------------------------------------

    public record ChatRequest(String sessionId, String message, JsonNode context) {
    }

    public record ChatResult(String sessionId, String reply, int messageCount, long latencyMs) {
    }

    public record SessionView(String sessionId, String agentCode, String agentVersion,
                              String title, String status, Integer messageCount,
                              String lastMessageAt, String createdAt) {
    }

    public record MessageView(Integer seq, String role, String content, String createdAt) {
    }

    // ------------------------------------------------------------------
    // 对话（同步 + SSE 流式）
    // ------------------------------------------------------------------

    /** 同步对话：返回完整回复 */
    public ChatResult chat(CallerContext caller, String agentCode, ChatRequest request) {
        ChatContext ctx = prepare(caller, agentCode, request);
        if (request.message() != null) {
            request = new ChatRequest(request.sessionId(),
                    promptSanitizer.sanitize(request.message()), request.context());
        }
        long start = System.currentTimeMillis();
        McpHttpClient.McpResult result = invokeAgent(ctx, request);
        long latency = System.currentTimeMillis() - start;
        if (result.isError()) {
            throw new BizException(ErrorCode.INTERNAL_ERROR,
                    "Agent 返回错误: " + truncate(result.text(), 300));
        }
        appendPair(ctx.session(), request.message(), result.text(),
                Map.of("latencyMs", latency));
        return new ChatResult(ctx.session().getSessionId(), result.text(),
                ctx.session().getMessageCount() + 2, latency);
    }

    /** SSE 流式对话：meta → delta*（自然边界分片）→ done / error；含心跳防代理超时 */
    public SseEmitter chatStream(CallerContext caller, String agentCode, ChatRequest request) {
        SseEmitter emitter = new SseEmitter(
                Math.max(defaultTimeoutMs + 30_000L, 150_000L));

        // 心跳：每 15s 发注释行防 Nginx/ALB 空闲超时断连（生产必备）
        java.util.concurrent.ScheduledExecutorService heartbeat =
                java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
        heartbeat.scheduleAtFixedRate(() -> {
            try {
                emitter.send(SseEmitter.event().comment("ping"));
            } catch (Exception ignore) {
                // 客户端已断开，heartbeat 下次触发或 emitter.complete 时清理
            }
        }, 15, 15, java.util.concurrent.TimeUnit.SECONDS);
        emitter.onCompletion(heartbeat::shutdownNow);
        emitter.onTimeout(heartbeat::shutdownNow);
        emitter.onError(e -> heartbeat.shutdownNow());

        chatExecutor.submit(() -> {
            heartbeat.shutdownNow(); // MCP 调用开始后不再需要心跳（delta 会持续发）
            try {
                ChatContext ctx = prepare(caller, agentCode, request);
                send(emitter, "meta", JsonCodec.write(Map.of(
                        "sessionId", ctx.session().getSessionId(),
                        "agentCode", agentCode,
                        "messageSeq", ctx.session().getMessageCount() + 1)));
                long start = System.currentTimeMillis();
                McpHttpClient.McpResult result = invokeAgent(ctx, request);
                long latency = System.currentTimeMillis() - start;
                if (result.isError()) {
                    send(emitter, "error", JsonCodec.write(Map.of(
                            "message", truncate(result.text(), 300))));
                    emitter.complete();
                    return;
                }
                for (String chunk : splitDeltas(result.text())) {
                    send(emitter, "delta", JsonCodec.write(Map.of("text", chunk)));
                }
                appendPair(ctx.session(), request.message(), result.text(),
                        Map.of("latencyMs", latency));
                send(emitter, "done", JsonCodec.write(Map.of(
                        "sessionId", ctx.session().getSessionId(),
                        "latencyMs", latency)));
                emitter.complete();
            } catch (Exception e) {
                log.error("chat stream failed: agent={}", agentCode, e);
                try {
                    send(emitter, "error", JsonCodec.write(Map.of(
                            "message", truncate(e.getMessage() == null
                                    ? e.getClass().getSimpleName() : e.getMessage(), 300))));
                } catch (Exception ignore) {
                    // emitter 已失效
                }
                emitter.completeWithError(e);
            }
        });
        return emitter;
    }

    // ------------------------------------------------------------------
    // 会话查询（调用方维度）
    // ------------------------------------------------------------------

    public List<SessionView> listSessions(CallerContext caller, String agentCode,
                                          int pageNo, int pageSize) {
        LambdaQueryWrapper<AgentSession> wrapper = new LambdaQueryWrapper<AgentSession>()
                .eq(AgentSession::getAppKeyId, caller.appKeyId())
                .orderByDesc(AgentSession::getId);
        if (agentCode != null && !agentCode.isBlank()) {
            wrapper.eq(AgentSession::getAgentCode, agentCode);
        }
        var page = sessionMapper.selectPage(
                new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(
                        Math.max(pageNo, 1), Math.min(Math.max(pageSize, 1), 100)), wrapper);
        return page.getRecords().stream().map(AgentChatService::toSessionView).toList();
    }

    public List<MessageView> messages(CallerContext caller, String sessionId) {
        AgentSession session = ownedSession(caller, sessionId);
        return messageMapper.selectList(new LambdaQueryWrapper<AgentSessionMessage>()
                        .eq(AgentSessionMessage::getSessionId, sessionId)
                        .orderByAsc(AgentSessionMessage::getSeq))
                .stream().map(m -> new MessageView(m.getSeq(), m.getRole(), m.getContent(),
                        m.getCreatedAt() == null ? null : m.getCreatedAt().toString()))
                .toList();
    }

    /** 管理面会话观测列表（agent:read；全平台维度，agentCode/tenantId 可选筛） */
    public List<SessionView> listForAdmin(String agentCode, String tenantId,
                                          int pageNo, int pageSize) {
        LambdaQueryWrapper<AgentSession> wrapper = new LambdaQueryWrapper<>();
        if (agentCode != null && !agentCode.isBlank()) {
            wrapper.eq(AgentSession::getAgentCode, agentCode.trim());
        }
        if (tenantId != null && !tenantId.isBlank()) {
            wrapper.eq(AgentSession::getTenantId, tenantId.trim());
        }
        wrapper.orderByDesc(AgentSession::getId);
        var page = sessionMapper.selectPage(
                new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(
                        Math.max(pageNo, 1), Math.min(Math.max(pageSize, 1), 100)), wrapper);
        return page.getRecords().stream().map(AgentChatService::toSessionView).toList();
    }

    /** 管理面会话消息（无归属校验） */
    public List<MessageView> messagesForAdmin(String sessionId) {
        return messageMapper.selectList(new LambdaQueryWrapper<AgentSessionMessage>()
                        .eq(AgentSessionMessage::getSessionId, sessionId)
                        .orderByAsc(AgentSessionMessage::getSeq))
                .stream().map(m -> new MessageView(m.getSeq(), m.getRole(), m.getContent(),
                        m.getCreatedAt() == null ? null : m.getCreatedAt().toString()))
                .toList();
    }

    public void archive(CallerContext caller, String sessionId) {
        AgentSession session = ownedSession(caller, sessionId);
        session.setStatus(AgentSession.STATUS_ARCHIVED);
        sessionMapper.updateById(session);
    }

    // ------------------------------------------------------------------
    // 内部（管理面观测复用）
    // ------------------------------------------------------------------

    public AgentSession ownedSession(CallerContext caller, String sessionId) {
        AgentSession session = sessionMapper.selectOne(new LambdaQueryWrapper<AgentSession>()
                .eq(AgentSession::getSessionId, sessionId).last("LIMIT 1"));
        // 不存在或跨 AppKey 统一 40401，不泄露存在性（对齐执行查询口径）
        if (session == null || !session.getAppKeyId().equals(caller.appKeyId())) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "会话不存在: " + sessionId);
        }
        return session;
    }

    private static SessionView toSessionView(AgentSession s) {
        return new SessionView(s.getSessionId(), s.getAgentCode(), s.getAgentVersion(),
                s.getTitle(), s.getStatus(), s.getMessageCount(),
                s.getLastMessageAt() == null ? null : s.getLastMessageAt().toString(),
                s.getCreatedAt() == null ? null : s.getCreatedAt().toString());
    }

    // ------------------------------------------------------------------
    // internals
    // ------------------------------------------------------------------

    /** 对话准备上下文：Agent 解析（REMOTE_MCP 强制）→ 会话解析/创建 → 历史窗口 */
    private ChatContext prepare(CallerContext caller, String agentCode, ChatRequest request) {
        if (request == null || request.message() == null || request.message().isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "message 不能为空");
        }
        Agent agent = agentService.resolveForCaller(caller.tenantId(), agentCode);
        AgentExecContext ctx = agentService.resolveExecContext(agent);
        // per-Agent 配额（chat 频次计入；引擎/评测系统调用方豁免）
        agentQuotaService.checkQuota(agent.getAgentCode(), caller);
        if (!AgentVersion.RUNTIME_REMOTE_MCP.equals(ctx.runtimeType())) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "对话仅支持远程 MCP 运行时的 Agent（SANDBOX 为异步任务态，请走 execute）");
        }
        AgentSession session = resolveSession(caller, ctx, request.sessionId());
        List<Map<String, Object>> history = historyWindow(session, historyLimit(ctx));
        return new ChatContext(session, ctx, history);
    }

    private record ChatContext(AgentSession session, AgentExecContext ctx,
                               List<Map<String, Object>> history) {
    }

    /** 会话解析：显式 sessionId 校验归属（ARCHIVED 拒绝续聊）；缺省创建新会话 */
    private AgentSession resolveSession(CallerContext caller, AgentExecContext ctx,
                                        String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return createSession(caller, ctx);
        }
        AgentSession session = sessionMapper.selectOne(new LambdaQueryWrapper<AgentSession>()
                .eq(AgentSession::getSessionId, sessionId).last("LIMIT 1"));
        if (session == null || !session.getAppKeyId().equals(caller.appKeyId())) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "会话不存在: " + sessionId);
        }
        if (!AgentSession.STATUS_ACTIVE.equals(session.getStatus())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "会话已归档，不可续聊: " + sessionId);
        }
        if (!session.getAgentCode().equals(ctx.agentCode())) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "会话属于其他 Agent: " + session.getAgentCode());
        }
        return session;
    }

    private static final int MAX_SESSIONS_PER_KEY = 50;

    private AgentSession createSession(CallerContext caller, AgentExecContext ctx) {
        // 会话数上限（资源保护：防单 AppKey 无限创建）
        Long activeCount = sessionMapper.selectCount(new LambdaQueryWrapper<AgentSession>()
                .eq(AgentSession::getAppKeyId, caller.appKeyId())
                .eq(AgentSession::getStatus, AgentSession.STATUS_ACTIVE));
        if (activeCount != null && activeCount >= MAX_SESSIONS_PER_KEY) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "会话数已达上限（" + MAX_SESSIONS_PER_KEY + "），请归档旧会话后再新建");
        }
        AgentSession session = new AgentSession();
        session.setSessionId(Ids.next("sess_"));
        session.setAgentId(ctx.agentId());
        session.setAgentCode(ctx.agentCode());
        session.setAgentVersion(ctx.agentVersion());
        session.setTenantId(caller.tenantId());
        session.setAppKeyId(caller.appKeyId());
        session.setStatus(AgentSession.STATUS_ACTIVE);
        session.setMessageCount(0);
        sessionMapper.insert(session);
        return session;
    }

    /** 历史窗口：最近 N 条（默认 10，config.historyWindow 可覆盖 1~50） */
    private List<Map<String, Object>> historyWindow(AgentSession session, int limit) {
        List<AgentSessionMessage> rows = messageMapper.selectList(
                new LambdaQueryWrapper<AgentSessionMessage>()
                        .eq(AgentSessionMessage::getSessionId, session.getSessionId())
                        .orderByDesc(AgentSessionMessage::getSeq)
                        .last("LIMIT " + Math.max(limit, 1)));
        List<Map<String, Object>> history = new ArrayList<>();
        for (int i = rows.size() - 1; i >= 0; i--) {
            AgentSessionMessage m = rows.get(i);
            history.add(Map.of("role", m.getRole(), "content", m.getContent()));
        }
        return history;
    }

    private int historyLimit(AgentExecContext ctx) {
        try {
            JsonNode config = JsonCodec.treeOrEmpty(ctx.config());
            if (config.path("historyWindow").isNumber()) {
                return Math.min(Math.max(config.path("historyWindow").asInt(), 1), 50);
            }
        } catch (Exception ignore) {
            // 默认窗口
        }
        return defaultHistoryWindow;
    }

    /** MCP 调用：入参 {message, history, context}（对话契约） */
    private McpHttpClient.McpResult invokeAgent(ChatContext ctx, ChatRequest request) {
        JsonNode config = JsonCodec.treeOrEmpty(ctx.ctx().config());
        long timeoutMs = config.path("timeoutMs").isNumber()
                ? config.path("timeoutMs").asLong() : defaultTimeoutMs;
        RemoteAgentInvoker.McpTarget target = remoteInvoker.resolve(
                config.path("serviceName").asText("mcp-agent-" + ctx.ctx().agentCode()),
                config.path("endpointOverride").asText(null),
                config.path("tool").asText(null), timeoutMs);
        String arguments = JsonCodec.write(Map.of(
                "message", request.message(),
                "history", ctx.history(),
                "context", request.context() == null ? Map.of() : request.context()));
        return mcpCall(target, arguments, timeoutMs);
    }

    private McpHttpClient.McpResult mcpCall(RemoteAgentInvoker.McpTarget target,
                                            String arguments, long timeoutMs) {
        return remoteInvoker.callToolSync(target, arguments, timeoutMs);
    }

    /** 落 USER+ASSISTANT 消息对 + 会话计数/标题 */
    private void appendPair(AgentSession session, String userMessage, String reply,
                            Map<String, Object> meta) {
        int baseSeq = session.getMessageCount() == null ? 0 : session.getMessageCount();
        insertMessage(session.getSessionId(), baseSeq + 1, "USER", userMessage, null);
        insertMessage(session.getSessionId(), baseSeq + 2, "ASSISTANT", reply,
                meta == null ? null : JsonCodec.write(meta));
        sessionMapper.update(null, new LambdaUpdateWrapper<AgentSession>()
                .eq(AgentSession::getSessionId, session.getSessionId())
                .set(AgentSession::getMessageCount, baseSeq + 2)
                .set(AgentSession::getLastMessageAt, LocalDateTime.now())
                .set(baseSeq == 0, AgentSession::getTitle,
                        truncate(userMessage, 60)));
    }

    private void insertMessage(String sessionId, int seq, String role, String content,
                               String meta) {
        AgentSessionMessage message = new AgentSessionMessage();
        message.setSessionId(sessionId);
        message.setSeq(seq);
        message.setRole(role);
        message.setContent(content);
        message.setMeta(meta);
        messageMapper.insert(message);
    }

    /** 自然边界分片：换行/句末切分（不引入人工延迟） */
    static List<String> splitDeltas(String text) {
        List<String> chunks = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return chunks;
        }
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            cur.append(c);
            if (c == '\n' || c == '。' || c == '！' || c == '？' || c == '.' || c == '!'
                    || c == '?') {
                chunks.add(cur.toString());
                cur.setLength(0);
            }
        }
        if (cur.length() > 0) {
            chunks.add(cur.toString());
        }
        return chunks;
    }

    private void send(SseEmitter emitter, String event, String data) {
        try {
            emitter.send(SseEmitter.event().name(event).data(data));
        } catch (Exception e) {
            log.debug("sse send failed (client gone?): {}", e.getMessage());
        }
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }
}
