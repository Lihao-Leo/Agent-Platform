package com.skill.platform.gateway;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.skill.platform.gateway.billing.BillingClient;
import com.skill.platform.gateway.dal.entity.AgentSession;
import com.skill.platform.gateway.dal.entity.AppKey;
import com.skill.platform.gateway.dal.mapper.AgentSessionMapper;
import com.skill.platform.gateway.dal.mapper.AppKeyMapper;
import com.skill.platform.gateway.infra.ExecuteMessageProducer;
import com.skill.platform.gateway.security.CallerContext;
import com.skill.platform.gateway.service.AgentChatService;
import com.skill.platform.gateway.service.AgentDtos;
import com.skill.platform.gateway.service.AgentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.ActiveProfiles;
import com.sun.net.httpserver.HttpServer;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 对话会话测试（V3.4）：会话创建/复用、多轮历史窗口注入（MCP 入参捕获）、
 * 消息计数、SANDBOX 运行时明确拒绝、AppKey 隔离。
 */
@SpringBootTest
@ActiveProfiles("local")
class AgentChatServiceTest {

    private static HttpServer mcpServer;
    /** 捕获最近一次 tools/call 的 arguments（校验 history 注入） */
    private static final List<String> CAPTURED_ARGS = new CopyOnWriteArrayList<>();

    @BeforeAll
    static void startMcpServer() throws Exception {
        mcpServer = HttpServer.create(new InetSocketAddress(0), 0);
        mcpServer.createContext("/mcp", exchange -> {
            byte[] body = exchange.getRequestBody().readAllBytes();
            String req = new String(body, StandardCharsets.UTF_8);
            String resp;
            if (req.contains("\"method\":\"initialize\"")) {
                resp = "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-06-18\","
                        + "\"capabilities\":{},\"serverInfo\":{\"name\":\"chat\",\"version\":\"1\"}}}";
            } else if (req.contains("notifications/initialized")) {
                exchange.sendResponseHeaders(202, -1);
                exchange.close();
                return;
            } else if (req.contains("tools/list")) {
                resp = "{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"tools\":[{\"name\":\"run\","
                        + "\"inputSchema\":{\"type\":\"object\"}}]}}";
            } else if (req.contains("tools/call")) {
                CAPTURED_ARGS.add(req);
                resp = "{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"content\":[{\"type\":\"text\","
                        + "\"text\":\"收到\"}],\"isError\":false}}";
            } else {
                resp = "{\"jsonrpc\":\"2.0\",\"id\":9,\"error\":{\"code\":-32601,\"message\":\"nf\"}}";
            }
            byte[] out = resp.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Mcp-Session-Id", "sess-chat");
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, out.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(out);
            }
        });
        mcpServer.start();
    }

    @org.junit.jupiter.api.AfterAll
    static void stopMcpServer() {
        if (mcpServer != null) {
            mcpServer.stop(0);
        }
    }

    @Autowired
    private AgentChatService chatService;
    @Autowired
    private AgentService agentService;
    @Autowired
    private AgentSessionMapper sessionMapper;
    @Autowired
    private AppKeyMapper appKeyMapper;

    @MockBean
    private BillingClient billingClient;
    @MockBean
    private ExecuteMessageProducer messageProducer;

    private String uniq() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    @BeforeEach
    void seedSystemKey() {
        if (appKeyMapper.selectCount(new LambdaQueryWrapper<AppKey>()
                .eq(AppKey::getAppKeyId, "sk-chat-key")) == 0) {
            AppKey appKey = new AppKey();
            appKey.setAppKeyId("sk-chat-key");
            appKey.setTenantId("chat-tenant");
            appKey.setSecretCipher("cipher");
            appKey.setStatus(1);
            appKeyMapper.insert(appKey);
        }
    }

    /** 登记 REMOTE_MCP Agent（直连进程内端点）并发布 */
    private String seedChatAgent() {
        String agentCode = "chat-agent-" + uniq();
        String owner = "chat-owner-" + uniq();
        agentService.register(owner, "tester", new AgentDtos.RegisterRequest(
                agentCode, "对话 Agent", null, null, "PUBLIC"));
        agentService.registerVersion(owner, agentCode, "tester",
                new AgentDtos.VersionRegisterRequest("1.0.0", null, null, null, "REMOTE_MCP",
                        "{\"endpointOverride\":\"http://127.0.0.1:" + mcpServer.getAddress().getPort()
                                + "/mcp\",\"tool\":\"run\",\"timeoutMs\":5000}", null, null));
        agentService.reviewVersion(owner, agentCode, "1.0.0", 1, "reviewer", null);
        agentService.setVisibility(owner, agentCode, "PUBLIC");
        return agentCode;
    }

    /** 登记 SANDBOX Agent（FREE Skill）用于拒绝路径 */
    private String seedSandboxAgent() {
        String agentCode = "sandbox-chat-" + uniq();
        String owner = "chat-owner-" + uniq();
        agentService.register(owner, "tester", new AgentDtos.RegisterRequest(
                agentCode, "沙箱", null, null, "PUBLIC"));
        // 不绑 Skill 也能走到运行时校验前的……不行：resolveExecContext 只看运行时。
        // 绑定校验在登记时强制，因此这里直接登记一个 REMOTE 版本再手工改库为 SANDBOX？
        // 简化：用 REMOTE 版本 + 反射改类型不可取——改为未绑定 Skill 的 SANDBOX 登记
        // 本身会被拒。因此 SANDBOX 拒绝路径经完整种子的 SANDBOX Agent（FREE skill）覆盖：
        String tenant = "chat-skill-" + uniq();
        String skillCode = "skill-" + uniq();
        com.skill.platform.gateway.dal.entity.Skill skill = new com.skill.platform.gateway.dal.entity.Skill();
        skill.setTenantId(tenant);
        skill.setSkillCode(skillCode);
        skill.setName(skillCode);
        skill.setVisibility("PUBLIC");
        skill.setPricingConfig("{\"mode\":\"FREE\"}");
        skill.setDefaultVersion("1.0.0");
        skill.setStatus(1);
        skill.setCreatedBy("tester");
        skillMapper.insert(skill);
        var version = new com.skill.platform.gateway.dal.entity.SkillVersion();
        version.setSkillId(skill.getId());
        version.setVersion("1.0.0");
        version.setOssKey("skill/%s/%s/1.0.0/skill.zip".formatted(tenant, skillCode));
        version.setPackageSha256("f".repeat(64));
        version.setPackageSize(100L);
        version.setStatus(com.skill.platform.gateway.dal.entity.SkillVersion.STATUS_PUBLISHED);
        version.setUploadedBy("tester");
        skillVersionMapper.insert(version);
        objectStorage.put(version.getOssKey(), "zip".getBytes(), "application/zip");
        agentService.registerVersion(owner, agentCode, "tester",
                new AgentDtos.VersionRegisterRequest("1.0.0", tenant, skillCode, null, null,
                        null, null, null));
        agentService.reviewVersion(owner, agentCode, "1.0.0", 1, "reviewer", null);
        agentService.setVisibility(owner, agentCode, "PUBLIC");
        return agentCode;
    }

    @Autowired
    private com.skill.platform.gateway.dal.mapper.SkillMapper skillMapper;
    @Autowired
    private com.skill.platform.gateway.dal.mapper.SkillVersionMapper skillVersionMapper;
    @Autowired
    private com.skill.platform.gateway.infra.ObjectStorage objectStorage;

    private CallerContext caller() {
        return new CallerContext("sk-chat-key", "chat-tenant");
    }

    @Test
    void chat_creates_session_and_injects_history() {
        String agentCode = seedChatAgent();
        CallerContext caller = caller();

        // 第一轮：新会话
        var first = chatService.chat(caller, agentCode,
                new AgentChatService.ChatRequest(null, "你好", null));
        assertThat(first.sessionId()).startsWith("sess_");
        assertThat(first.reply()).isEqualTo("收到");
        assertThat(first.messageCount()).isEqualTo(2);

        // 第二轮：同 sessionId 续聊 → MCP 入参应携带 history（第 1 轮 USER+ASSISTANT）
        var second = chatService.chat(caller, agentCode,
                new AgentChatService.ChatRequest(first.sessionId(), "再来一句", null));
        assertThat(second.sessionId()).isEqualTo(first.sessionId());
        assertThat(second.messageCount()).isEqualTo(4);

        String lastArgs = CAPTURED_ARGS.get(CAPTURED_ARGS.size() - 1);
        assertThat(lastArgs).contains("\"message\":\"再来一句\"");
        assertThat(lastArgs).contains("\"history\"");
        assertThat(lastArgs).contains("你好");

        // 会话/消息查询（AppKey 隔离内）
        List<AgentChatService.SessionView> sessions =
                chatService.listSessions(caller, agentCode, 1, 20);
        assertThat(sessions).anyMatch(s -> s.sessionId().equals(first.sessionId())
                && s.messageCount() == 4);
        List<AgentChatService.MessageView> messages =
                chatService.messages(caller, first.sessionId());
        assertThat(messages).hasSize(4);
        assertThat(messages.get(0).role()).isEqualTo("USER");
        assertThat(messages.get(1).role()).isEqualTo("ASSISTANT");
    }

    @Test
    void chat_rejects_sandbox_runtime_with_clear_error() {
        String agentCode = seedSandboxAgent();
        assertThatThrownBy(() -> chatService.chat(caller(), agentCode,
                new AgentChatService.ChatRequest(null, "x", null)))
                .isInstanceOf(com.skill.platform.gateway.common.BizException.class)
                .hasMessageContaining("对话仅支持");
    }

    @Test
    void chat_isolates_by_app_key_and_rejects_archived() {
        String agentCode = seedChatAgent();
        CallerContext caller = caller();
        var session = chatService.chat(caller, agentCode,
                new AgentChatService.ChatRequest(null, "hi", null));

        // 另一 AppKey 不可见
        AppKey other = new AppKey();
        other.setAppKeyId("sk-chat-other");
        other.setTenantId("chat-tenant");
        other.setSecretCipher("c");
        other.setStatus(1);
        if (appKeyMapper.selectCount(new LambdaQueryWrapper<AppKey>()
                .eq(AppKey::getAppKeyId, "sk-chat-other")) == 0) {
            appKeyMapper.insert(other);
        }
        CallerContext otherCaller = new CallerContext("sk-chat-other", "chat-tenant");
        assertThatThrownBy(() -> chatService.messages(otherCaller, session.sessionId()))
                .isInstanceOf(com.skill.platform.gateway.common.BizException.class)
                .hasMessageContaining("会话不存在");

        // 归档后拒绝续聊
        chatService.archive(caller, session.sessionId());
        assertThatThrownBy(() -> chatService.chat(caller, agentCode,
                new AgentChatService.ChatRequest(session.sessionId(), "再聊", null)))
                .isInstanceOf(com.skill.platform.gateway.common.BizException.class)
                .hasMessageContaining("已归档");
        // 归档会话不可被他人复用 ID 新建（归属校验先生效）
        AgentSession archived = sessionMapper.selectOne(new LambdaQueryWrapper<AgentSession>()
                .eq(AgentSession::getSessionId, session.sessionId()));
        assertThat(archived.getStatus()).isEqualTo(AgentSession.STATUS_ARCHIVED);
    }
}
