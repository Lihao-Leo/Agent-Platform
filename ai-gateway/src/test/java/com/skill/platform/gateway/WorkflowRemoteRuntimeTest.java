package com.skill.platform.gateway;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.skill.platform.gateway.billing.BillingClient;
import com.skill.platform.gateway.dal.entity.Execution;
import com.skill.platform.gateway.dal.entity.WorkflowNodeRun;
import com.skill.platform.gateway.dal.entity.WorkflowRun;
import com.skill.platform.gateway.dal.mapper.ExecutionMapper;
import com.skill.platform.gateway.dal.mapper.WorkflowNodeRunMapper;
import com.skill.platform.gateway.dal.mapper.WorkflowRunMapper;
import com.skill.platform.gateway.infra.ExecuteMessageProducer;
import com.skill.platform.gateway.service.AgentDtos.RegisterRequest;
import com.skill.platform.gateway.service.AgentDtos.VersionRegisterRequest;
import com.skill.platform.gateway.service.AgentService;
import com.skill.platform.gateway.service.WorkflowDtos.Graph;
import com.skill.platform.gateway.service.WorkflowDtos.RunRequest;
import com.skill.platform.gateway.service.WorkflowDtos.RunView;
import com.skill.platform.gateway.service.WorkflowEngineService;
import com.skill.platform.gateway.service.WorkflowService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 远程 Agent 运行时测试（V3.2）：REMOTE_MCP 节点经进程内 MCP 端点完成
 * initialize→tools/call 全流程；执行记录走 REMOTE-MCP 哨兵；失败与
 * Nacos 未配置路径有明确错误。SANDBOX 路径不受影响（WorkflowEngineTest 覆盖）。
 */
@SpringBootTest
@ActiveProfiles("local")
@TestPropertySource(properties = "skill-platform.workflow.system-appkey=sk-wf-system-test")
class WorkflowRemoteRuntimeTest {

    private static HttpServer mcpServer;
    private static final AtomicInteger CALLS = new AtomicInteger();

    @BeforeAll
    static void startMcpServer() throws Exception {
        mcpServer = HttpServer.create(new InetSocketAddress(0), 0);
        mcpServer.createContext("/mcp", exchange -> {
            byte[] body = exchange.getRequestBody().readAllBytes();
            String req = new String(body, StandardCharsets.UTF_8);
            String resp;
            int session = -1;
            if (req.contains("\"method\":\"initialize\"")) {
                session = 200;
                resp = "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-06-18\","
                        + "\"capabilities\":{\"tools\":{}},\"serverInfo\":{\"name\":\"test-agent\",\"version\":\"1.0\"}}}";
            } else if (req.contains("notifications/initialized")) {
                exchange.sendResponseHeaders(202, -1);
                exchange.close();
                return;
            } else if (req.contains("tools/call")) {
                CALLS.incrementAndGet();
                session = 201;
                resp = "{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"content\":[{\"type\":\"text\","
                        + "\"text\":\"远程处理完成：库存充足\"}],\"isError\":false}}";
            } else {
                session = 202;
                resp = "{\"jsonrpc\":\"2.0\",\"id\":9,\"error\":{\"code\":-32601,\"message\":\"method not found\"}}";
            }
            byte[] out = resp.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Mcp-Session-Id", "sess-" + session);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, out.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(out);
            }
        });
        mcpServer.start();
    }

    @AfterAll
    static void stopMcpServer() {
        if (mcpServer != null) {
            mcpServer.stop(0);
        }
    }

    @Autowired
    private WorkflowService workflowService;
    @Autowired
    private WorkflowEngineService engine;
    @Autowired
    private AgentService agentService;
    @Autowired
    private WorkflowRunMapper runMapper;
    @Autowired
    private WorkflowNodeRunMapper nodeMapper;
    @Autowired
    private ExecutionMapper executionMapper;

    @MockBean
    private BillingClient billingClient;
    @MockBean
    private ExecuteMessageProducer messageProducer;

    private String uniq() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    /** 登记 REMOTE_MCP Agent（endpointOverride 直连进程内 mock 端点）并发布 */
    private String seedRemoteAgent(String endpointOverride) {
        String agentCode = "remote-agent-" + uniq();
        String owner = "wf-owner-" + uniq();
        agentService.register(owner, "tester", new RegisterRequest(agentCode, "远程 Agent",
                null, null, "PUBLIC"));
        String config = "{\"endpointOverride\":\"" + endpointOverride + "\",\"tool\":\"run\",\"timeoutMs\":5000}";
        agentService.registerVersion(owner, agentCode, "tester",
                new VersionRegisterRequest("1.0.0", null, null, null, "REMOTE_MCP",
                        config, null, null));
        agentService.reviewVersion(owner, agentCode, "1.0.0", 1, "reviewer", null);
        agentService.setVisibility(owner, agentCode, "PUBLIC");
        return agentCode;
    }

    private void publishWorkflow(String code, Graph graph) {
        workflowService.create("tester", code, new SaveRequestHolder().req(graph));
        workflowService.setStatus(code, true);
    }

    /** SaveRequest 构造辅助（静态内部类避免 lambda 限制） */
    static class SaveRequestHolder {
        com.skill.platform.gateway.service.WorkflowDtos.SaveRequest req(Graph graph) {
            return new com.skill.platform.gateway.service.WorkflowDtos.SaveRequest(
                    "wf", null, graph);
        }
    }

    private Graph.Node node(String key, String type, String name, Graph.Node.Config config) {
        return new Graph.Node(key, type, name, null, null, config);
    }

    private Graph.Edge edge(String from, String to) {
        return new Graph.Edge(from, to, null);
    }

    @Autowired
    private com.skill.platform.gateway.dal.mapper.AppKeyMapper appKeyMapper;

    /** 引擎系统 AppKey 幂等补种（与其他测试类共享 H2 时可能已存在） */
    private void seedSystemAppKey() {
        if (appKeyMapper.selectCount(new LambdaQueryWrapper<com.skill.platform.gateway.dal.entity.AppKey>()
                .eq(com.skill.platform.gateway.dal.entity.AppKey::getAppKeyId, "sk-wf-system-test")) == 0) {
            com.skill.platform.gateway.dal.entity.AppKey appKey = new com.skill.platform.gateway.dal.entity.AppKey();
            appKey.setAppKeyId("sk-wf-system-test");
            appKey.setTenantId("wf-system");
            appKey.setSecretCipher("cipher");
            appKey.setStatus(1);
            appKeyMapper.insert(appKey);
        }
    }

    @org.junit.jupiter.api.BeforeEach
    void seedKey() {
        seedSystemAppKey();
    }

    @Test
    void remote_node_invokes_mcp_and_succeeds() throws Exception {
        String agentCode = seedRemoteAgent(
                "http://127.0.0.1:" + mcpServer.getAddress().getPort() + "/mcp");
        String code = "wf-remote-" + uniq();
        publishWorkflow(code, new Graph(
                List.of(node("start", "START", "开始", null),
                        node("work", "AGENT", "远程干活",
                                new Graph.Node.Config(agentCode, null, null, null, null, null, null, null, null, null)),
                        node("end", "END", "结束", null)),
                List.of(edge("start", "work"), edge("work", "end"))));

        RunView view = engine.start(code, new RunRequest("查一下库存", null), "tester");
        assertThat(view.status()).isEqualTo(WorkflowRun.STATUS_RUNNING);
        String taskId = view.nodes().stream().filter(n -> n.nodeKey().equals("work"))
                .findFirst().orElseThrow().taskId();
        assertThat(taskId).startsWith("task_");

        // 异步 MCP 调用完成 → 节点/运行终态（轮询至多 5s）
        RunView done = awaitUntilTerminal(view.runId());
        assertThat(done.status()).isEqualTo(WorkflowRun.STATUS_SUCCEEDED);
        var workNode = done.nodes().stream().filter(n -> n.nodeKey().equals("work")).findFirst().orElseThrow();
        assertThat(workNode.status()).isEqualTo(WorkflowNodeRun.STATUS_SUCCEEDED);
        assertThat(workNode.output()).contains("远程处理完成");
        assertThat(workNode.output()).contains(taskId);

        // 执行记录哨兵：REMOTE-MCP + FREE（不计费）
        Execution execution = executionMapper.selectOne(new LambdaQueryWrapper<Execution>()
                .eq(Execution::getTaskId, taskId));
        assertThat(execution.getPackageSha256()).isEqualTo("REMOTE-MCP");
        assertThat(execution.getStatus()).isEqualTo(Execution.STATUS_SUCCEEDED);
        assertThat(execution.getHoldId()).isNull();
        assertThat(execution.getAgentCode()).isEqualTo(agentCode);
        // 输出产物已落 artifact（终态查询/预览自动带出）
        assertThat(execution.getTenantId()).isEqualTo("wf-system");
    }

    @Test
    void remote_node_unreachable_endpoint_fails() {
        String agentCode = seedRemoteAgent("http://127.0.0.1:1/mcp");
        String code = "wf-remote-fail-" + uniq();
        publishWorkflow(code, new Graph(
                List.of(node("start", "START", "开始", null),
                        node("work", "AGENT", "远程干活",
                                new Graph.Node.Config(agentCode, null, null, null, null, null, null, null, null, null)),
                        node("end", "END", "结束", null)),
                List.of(edge("start", "work"), edge("work", "end"))));

        RunView view = engine.start(code, new RunRequest("x", null), "tester");
        RunView done = awaitUntilTerminal(view.runId());
        assertThat(done.status()).isEqualTo(WorkflowRun.STATUS_FAILED);
        assertThat(done.nodes().stream().filter(n -> n.nodeKey().equals("work")).findFirst()
                .orElseThrow().errorMessage()).isNotBlank();
    }

    @Test
    void remote_node_without_nacos_or_override_fails_fast() {
        // serviceName 指向 Nacos 但本地未配置 Nacos → 明确错误（validate 已要求二选一，
        // 这里通过 serviceName-only config 直接触发运行时 Nacos 不可用路径）
        String agentCode = "remote-nacos-" + uniq();
        String owner = "wf-owner-" + uniq();
        agentService.register(owner, "tester", new RegisterRequest(agentCode, "远程", null,
                null, "PUBLIC"));
        agentService.registerVersion(owner, agentCode, "tester",
                new VersionRegisterRequest("1.0.0", null, null, null, "REMOTE_MCP",
                        "{\"serviceName\":\"mcp-agent-ghost\",\"timeoutMs\":2000}", null, null));
        agentService.reviewVersion(owner, agentCode, "1.0.0", 1, "reviewer", null);
        agentService.setVisibility(owner, agentCode, "PUBLIC");

        String code = "wf-remote-nacos-" + uniq();
        publishWorkflow(code, new Graph(
                List.of(node("start", "START", "开始", null),
                        node("work", "AGENT", "远程干活",
                                new Graph.Node.Config(agentCode, null, null, null, null, null, null, null, null, null)),
                        node("end", "END", "结束", null)),
                List.of(edge("start", "work"), edge("work", "end"))));

        RunView view = engine.start(code, new RunRequest("x", null), "tester");
        RunView done = awaitUntilTerminal(view.runId());
        assertThat(done.status()).isEqualTo(WorkflowRun.STATUS_FAILED);
        String error = done.nodes().stream().filter(n -> n.nodeKey().equals("work")).findFirst()
                .orElseThrow().errorMessage();
        assertThat(error).containsAnyOf("Nacos", "远程调用失败");
    }

    private RunView awaitUntilTerminal(String runId) {
        RunView view = engine.runView(runId);
        long deadline = System.currentTimeMillis() + 5000;
        while (WorkflowRun.STATUS_RUNNING.equals(view.status())
                && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            view = engine.runView(runId);
        }
        return view;
    }
}
