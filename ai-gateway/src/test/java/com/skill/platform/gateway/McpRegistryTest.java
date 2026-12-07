package com.skill.platform.gateway;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.skill.platform.gateway.billing.BillingClient;
import com.skill.platform.gateway.dal.entity.AgentToolGrant;
import com.skill.platform.gateway.dal.entity.Execution;
import com.skill.platform.gateway.dal.entity.McpServer;
import com.skill.platform.gateway.dal.entity.McpTool;
import com.skill.platform.gateway.dal.entity.WorkflowRun;
import com.skill.platform.gateway.dal.mapper.AgentToolGrantMapper;
import com.skill.platform.gateway.dal.mapper.ExecutionMapper;
import com.skill.platform.gateway.dal.mapper.McpServerMapper;
import com.skill.platform.gateway.dal.mapper.McpToolMapper;
import com.skill.platform.gateway.dal.mapper.WorkflowRunMapper;
import com.skill.platform.gateway.infra.ExecuteMessageProducer;
import com.skill.platform.gateway.remote.McpHttpClient;
import com.skill.platform.gateway.service.McpDtos;
import com.skill.platform.gateway.service.McpGatewayService;
import com.skill.platform.gateway.service.McpRegistryService;
import com.skill.platform.gateway.service.WorkflowDtos;
import com.skill.platform.gateway.service.WorkflowDtos.Graph;
import com.skill.platform.gateway.service.WorkflowDtos.RunRequest;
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

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * MCP 注册中心测试（V3.3）：登记 → tools/list 聚合刷新（健康 UP）→ 工具缓存 →
 * 代理调用 → per-Agent 授权（未授权 403/授权后放行）→ 引擎 TOOL 节点端到端。
 */
@SpringBootTest
@ActiveProfiles("local")
class McpRegistryTest {

    private static HttpServer mcpServer;
    private static int port;

    @BeforeAll
    static void startMcpServer() throws Exception {
        mcpServer = HttpServer.create(new InetSocketAddress(0), 0);
        mcpServer.createContext("/mcp", exchange -> {
            byte[] body = exchange.getRequestBody().readAllBytes();
            String req = new String(body, StandardCharsets.UTF_8);
            String resp;
            String sid = "sess-reg";
            if (req.contains("\"method\":\"initialize\"")) {
                resp = "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-06-18\","
                        + "\"capabilities\":{\"tools\":{}},\"serverInfo\":{\"name\":\"inventory\",\"version\":\"1\"}}}";
            } else if (req.contains("notifications/initialized")) {
                exchange.sendResponseHeaders(202, -1);
                exchange.close();
                return;
            } else if (req.contains("tools/list")) {
                resp = "{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"tools\":["
                        + "{\"name\":\"query_inventory\",\"description\":\"查询库存\","
                        + "\"inputSchema\":{\"type\":\"object\",\"properties\":{\"sku\":{\"type\":\"string\"}}}},"
                        + "{\"name\":\"write_erp\",\"description\":\"写 ERP（未授权应被拒）\",\"inputSchema\":{\"type\":\"object\"}}]}}";
            } else if (req.contains("tools/call")) {
                resp = "{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"content\":[{\"type\":\"text\","
                        + "\"text\":\"SKU-8848 库存 42\"}],\"isError\":false}}";
            } else {
                resp = "{\"jsonrpc\":\"2.0\",\"id\":9,\"error\":{\"code\":-32601,\"message\":\"nf\"}}";
            }
            byte[] out = resp.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Mcp-Session-Id", sid);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, out.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(out);
            }
        });
        mcpServer.start();
        port = mcpServer.getAddress().getPort();
    }

    @AfterAll
    static void stopMcpServer() {
        if (mcpServer != null) {
            mcpServer.stop(0);
        }
    }

    @Autowired
    private McpRegistryService registryService;
    @Autowired
    private McpGatewayService mcpGatewayService;
    @Autowired
    private McpServerMapper serverMapper;
    @Autowired
    private McpToolMapper toolMapper;
    @Autowired
    private AgentToolGrantMapper grantMapper;
    @Autowired
    private WorkflowService workflowService;
    @Autowired
    private WorkflowEngineService engine;
    @Autowired
    private WorkflowRunMapper runMapper;

    @MockBean
    private BillingClient billingClient;
    @MockBean
    private ExecuteMessageProducer messageProducer;

    private String uniq() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private McpServer seedServer() {
        String code = "mcp-" + uniq();
        registryService.register("tester", new McpDtos.RegisterRequest(
                code, "库存 MCP", "库存查询/ERP 写入",
                "http://127.0.0.1:" + port + "/mcp", null,
                McpServer.AUTH_NONE, null, null, null));
        return serverMapper.selectOne(new LambdaQueryWrapper<McpServer>()
                .eq(McpServer::getServerCode, code).last("LIMIT 1"));
    }

    private Graph.Node node(String key, String type, String name, Graph.Node.Config config) {
        return new Graph.Node(key, type, name, null, null, config);
    }

    private Graph.Edge edge(String from, String to) {
        return new Graph.Edge(from, to, null);
    }

    @Test
    void register_refresh_and_tool_cache() {
        McpServer server = seedServer();
        var result = registryService.refreshTools(server.getServerCode());
        assertThat(result.get("health")).isEqualTo("UP");
        assertThat(((Number) result.get("tools")).longValue()).isEqualTo(2);

        List<Map<String, Object>> tools = registryService.toolsOf(server.getServerCode());
        assertThat(tools).extracting(t -> t.get("toolName"))
                .containsExactlyInAnyOrder("query_inventory", "write_erp");
        McpTool query = toolMapper.selectOne(new LambdaQueryWrapper<McpTool>()
                .eq(McpTool::getServerId, server.getId())
                .eq(McpTool::getToolName, "query_inventory"));
        assertThat(query.getInputSchema()).contains("sku");

        McpServer after = serverMapper.selectById(server.getId());
        assertThat(after.getHealthStatus()).isEqualTo("UP");
    }

    @Test
    void gateway_invoke_and_grant_check() {
        McpServer server = seedServer();
        registryService.refreshTools(server.getServerCode());
        McpTool tool = toolMapper.selectOne(new LambdaQueryWrapper<McpTool>()
                .eq(McpTool::getServerId, server.getId())
                .eq(McpTool::getToolName, "query_inventory"));

        // 未授权 → 403
        assertThatThrownBy(() -> mcpGatewayService.assertAgentAllowed(999999L, tool.getId()))
                .isInstanceOf(com.skill.platform.gateway.common.BizException.class)
                .hasMessageContaining("未授权");

        // 授权后放行 + 代理调用成功
        AgentToolGrant grant = new AgentToolGrant();
        grant.setAgentVersionId(999999L);
        grant.setToolId(tool.getId());
        grant.setGrantedBy("tester");
        grantMapper.insert(grant);
        mcpGatewayService.assertAgentAllowed(999999L, tool.getId());

        var result = mcpGatewayService.invoke(server.getServerCode(), "query_inventory",
                "查 SKU-8848", null, 15000, 999999L);
        assertThat(result.isError()).isFalse();
        assertThat(result.text()).contains("SKU-8848");
    }

    @Test
    void workflow_tool_node_end_to_end() {
        McpServer server = seedServer();
        registryService.refreshTools(server.getServerCode());
        String code = "wf-tool-" + uniq();
        workflowService.create("tester", code, new WorkflowDtos.SaveRequest("工具编排", null,
                new Graph(
                        List.of(node("start", "START", "开始", null),
                                node("tool", "TOOL", "查库存",
                                        new Graph.Node.Config(null, null, null, null, null,
                                                server.getServerCode(), "query_inventory", null, null, null)),
                                node("end", "END", "结束", null)),
                        List.of(edge("start", "tool"), edge("tool", "end")))));
        workflowService.setStatus(code, true);

        RunRequestHolder holder = new RunRequestHolder();
        var view = engine.start(code, holder.req("查询 SKU-8848"), "tester");
        long deadline = System.currentTimeMillis() + 5000;
        var done = engine.runView(view.runId());
        while (WorkflowRun.STATUS_RUNNING.equals(done.status())
                && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            done = engine.runView(view.runId());
        }
        assertThat(done.status()).isEqualTo(WorkflowRun.STATUS_SUCCEEDED);
        var toolNode = done.nodes().stream().filter(n -> n.nodeKey().equals("tool")).findFirst().orElseThrow();
        assertThat(toolNode.status()).isEqualTo(com.skill.platform.gateway.dal.entity.WorkflowNodeRun.STATUS_SUCCEEDED);
        assertThat(toolNode.output()).contains("SKU-8848");
    }

    static class RunRequestHolder {
        RunRequest req(String instructions) {
            return new RunRequest(instructions, null);
        }
    }
}
