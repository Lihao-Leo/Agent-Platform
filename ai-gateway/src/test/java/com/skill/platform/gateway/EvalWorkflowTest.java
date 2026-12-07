package com.skill.platform.gateway;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.skill.platform.gateway.billing.BillingClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.skill.platform.gateway.dal.entity.Agent;
import com.skill.platform.gateway.dal.entity.WorkflowRun;
import com.skill.platform.gateway.dal.mapper.WorkflowRunMapper;
import com.skill.platform.gateway.service.EvalGateChecker;
import com.skill.platform.gateway.dal.mapper.AgentMapper;
import com.skill.platform.gateway.dal.mapper.EvalCaseMapper;
import com.skill.platform.gateway.dal.mapper.EvalRunMapper;
import com.skill.platform.gateway.dal.mapper.EvalDatasetMapper;
import com.skill.platform.gateway.dal.entity.EvalRun;
import com.skill.platform.gateway.infra.ExecuteMessageProducer;
import com.skill.platform.gateway.service.AgentDtos;
import com.skill.platform.gateway.service.AgentService;
import com.skill.platform.gateway.service.EvalDtos;
import com.skill.platform.gateway.service.EvalScorer;
import com.skill.platform.gateway.service.ModelGatewayService;
import com.skill.platform.gateway.service.EvalService;
import com.skill.platform.gateway.service.WorkflowDtos;
import com.skill.platform.gateway.service.WorkflowEngineService;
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
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * 评测体系端到端（V3.5）：登记/刷新 → 数据集/用例 → 远程 Agent 批量运行 →
 * 规则+LLM-judge 评分 → 汇总（通过率/错误隔离）→ 发布门禁（无记录拒绝/达标放行）。
 */
@SpringBootTest
@ActiveProfiles("local")
class EvalWorkflowTest {

    private static HttpServer mcpServer;
    private static int port;

    @BeforeAll
    static void startMcpServer() throws Exception {
        mcpServer = HttpServer.create(new InetSocketAddress(0), 0);
        mcpServer.createContext("/mcp", exchange -> {
            byte[] body = exchange.getRequestBody().readAllBytes();
            String req = new String(body, StandardCharsets.UTF_8);
            String resp;
            if (req.contains("\"method\":\"initialize\"")) {
                resp = "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-06-18\","
                        + "\"capabilities\":{},\"serverInfo\":{\"name\":\"eval-target\",\"version\":\"1\"}}}";
            } else if (req.contains("notifications/initialized")) {
                exchange.sendResponseHeaders(202, -1);
                exchange.close();
                return;
            } else if (req.contains("tools/list")) {
                resp = "{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"tools\":[{\"name\":\"run\","
                        + "\"inputSchema\":{\"type\":\"object\"}}]}}";
            } else if (req.contains("tools/call")) {
                // 固定输出：含「库存 42」关键词，供 CONTAINS 用例判定
                resp = "{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"content\":[{\"type\":\"text\","
                        + "\"text\":\"查询完成：SKU-8848 库存 42 件，状态正常\"}],\"isError\":false}}";
            } else {
                resp = "{\"jsonrpc\":\"2.0\",\"id\":9,\"error\":{\"code\":-32601,\"message\":\"nf\"}}";
            }
            byte[] out = resp.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Mcp-Session-Id", "sess-eval");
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
    private EvalService evalService;
    @Autowired
    private EvalScorer evalScorer;
    @Autowired
    private AgentService agentService;
    @Autowired
    private AgentMapper agentMapper;
    @Autowired
    private EvalRunMapper runMapper;
    @Autowired
    private EvalDatasetMapper datasetMapper;
    @Autowired
    private EvalCaseMapper caseMapper;

    @MockBean
    private BillingClient billingClient;
    @MockBean
    private ExecuteMessageProducer messageProducer;
    @MockBean
    private EvalScorer.JudgeClient judgeClient;

    private String uniq() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    /** REMOTE_MCP Agent（直连进程内端点）+ 发布 + 默认版本 */
    private String seedRemoteAgent() {
        String agentCode = "eval-agent-" + uniq();
        String owner = "eval-owner-" + uniq();
        // owner 返回给调用方（门禁测试用对租户调用 setDefaultVersion）
        agentService.register(owner, "tester", new AgentDtos.RegisterRequest(
                agentCode, "被测 Agent", null, null, "PUBLIC"));
        agentService.registerVersion(owner, agentCode, "tester",
                new AgentDtos.VersionRegisterRequest("1.0.0", null, null, null, "REMOTE_MCP",
                        "{\"endpointOverride\":\"http://127.0.0.1:" + port + "/mcp\",\"timeoutMs\":5000}",
                        null, null));
        agentService.reviewVersion(owner, agentCode, "1.0.0", 1, "reviewer", null);
        // 设默认版本（触发门禁检查——此刻无 gate 数据集，放行）
        agentService.setDefaultVersion(owner, agentCode, "1.0.0");
        agentService.setVisibility(owner, agentCode, "PUBLIC");
        lastOwner = owner;
        return agentCode;
    }

    private String lastOwner;

    @Test
    void scorer_rules() {
        JsonNode expected = com.skill.platform.gateway.service.JsonCodec.tree(
                "{\"keywords\":[\"库存\",\"42\"]}");
        var hitAll = evalScorer.score("CONTAINS_ALL", "库存 42 件", expected, "in", null, 60);
        assertThat(hitAll.passed()).isTrue();
        assertThat(hitAll.score()).isEqualTo(100.0);
        var partial = evalScorer.score("CONTAINS_ALL", "库存充足", expected, "in", null, 60);
        assertThat(partial.passed()).isFalse();
        assertThat(partial.score()).isEqualTo(50.0);
        var any = evalScorer.score("CONTAINS_ANY", "库存充足", expected, "in", null, 60);
        assertThat(any.passed()).isTrue();
        var regex = evalScorer.score("REGEX", "SKU-8848 共 42 件",
                com.skill.platform.gateway.service.JsonCodec.tree(
                        "{\"pattern\":\"42\\\\s*件\"}"), "in", null, 60);
        assertThat(regex.passed()).isTrue();
    }

    @Test
    void full_eval_run_with_rules_and_llm_judge() throws Exception {
        String agentCode = seedRemoteAgent();

        // 数据集（gate 开启：门禁路径一并验证）+ 用例
        String code = "eval-ds-" + uniq();
        evalService.saveDataset("tester", code, new EvalDtos.DatasetSaveRequest(
                "库存问答评测", null, agentCode, null, 60, true, 80));
        evalService.saveCase(code, null, new EvalDtos.CaseSaveRequest(
                "关键词命中", 1, "查 SKU-8848 库存",
                "{\"keywords\":[\"库存\",\"42\"]}", "CONTAINS_ALL", 1));
        evalService.saveCase(code, null, new EvalDtos.CaseSaveRequest(
                "关键词缺失", 2, "查 SKU-9999 库存",
                "{\"keywords\":[\"退款成功\"]}", "CONTAINS_ALL", 1));
        evalService.saveCase(code, null, new EvalDtos.CaseSaveRequest(
                "LLM 评审", 3, "总结库存状态",
                "{\"rubric\":\"是否给出具体库存数字\"}", "LLM_JUDGE", 1));

        // LLM judge mock：给出 85 分
        String judgeBody = "{\"choices\":[{\"message\":{\"content\":"
                + "\"{\\\"score\\\":85,\\\"reason\\\":\\\"给出具体数字\\\"}\"}}],"
                + "\"usage\":{\"prompt_tokens\":20,\"completion_tokens\":5}}";
        when(judgeClient.chat(anyString())).thenReturn(new ModelGatewayService
                .GatewayResult(200, judgeBody.getBytes(StandardCharsets.UTF_8),
                        "application/json"));

        // 触发 + 等待终态
        var view = evalService.start(code, new EvalDtos.RunTriggerRequest(
                null, null, 3, 15000L, null), "tester");
        String runId = view.get("runId").toString();
        var done = awaitTerminal(runId);
        // 2 过 1 败 → PARTIAL（负例用例有意失败，验证 FAILED 判定链路）
        assertThat(done.get("status")).isEqualTo("PARTIAL");
        assertThat(((Number) done.get("passed")).intValue()).isEqualTo(2);
        assertThat(((Number) done.get("failed")).intValue()).isEqualTo(1);
        assertThat(((Number) done.get("errorCount")).intValue()).isEqualTo(0);
        assertThat(((Number) done.get("passRate")).intValue()).isEqualTo(67);

        // 用例结果与评分明细
        var cases = evalService.caseResults(runId);
        assertThat(cases).hasSize(3);
        var judgeCase = cases.stream().filter(c -> c.get("caseName").equals("LLM 评审"))
                .findFirst().orElseThrow();
        assertThat(judgeCase.get("status")).isEqualTo("PASSED");
        assertThat(judgeCase.get("judgeDetail").toString()).contains("85");

        // 门禁：通过率 67% < min_pass_rate 80% → 违规非空（门禁语义验证）
        var violations = evalGateChecker.check(agentCode, "1.0.0");
        assertThat(violations).isNotEmpty();
        assertThat(violations.get(0)).contains("67%").contains("80%");
    }

    @Test
    void gate_blocks_publish_without_run_or_low_rate() {
        // 独立 Agent：gate 数据集 target 指向它
        String agentCode = "gate-agent-" + uniq();
        String owner = "gate-owner-" + uniq();
        agentService.register(owner, "tester", new AgentDtos.RegisterRequest(
                agentCode, "门禁 Agent", null, null, "PUBLIC"));
        agentService.registerVersion(owner, agentCode, "tester",
                new AgentDtos.VersionRegisterRequest("1.0.0", null, null, null, "REMOTE_MCP",
                        "{\"endpointOverride\":\"http://127.0.0.1:" + port + "/mcp\",\"timeoutMs\":5000}",
                        null, null));
        agentService.reviewVersion(owner, agentCode, "1.0.0", 1, "reviewer", null);

        String code = "eval-gate-" + uniq();
        // min_pass_rate=101 制造不可能达标（通过率上限 100）
        evalService.saveDataset("tester", code, new EvalDtos.DatasetSaveRequest(
                "门禁评测", null, agentCode, null, 60, true, 101));
        evalService.saveCase(code, null, new EvalDtos.CaseSaveRequest(
                "基线", 1, "输入", "{\"keywords\":[\"不可能命中的关键词\"]}", "CONTAINS_ALL", 1));

        // 无 run → 设默认版本被拒（门禁：尚无评测记录）
        assertThatThrownBy(() -> agentService.setDefaultVersion(owner, agentCode, "1.0.0"))
                .isInstanceOf(com.skill.platform.gateway.common.BizException.class)
                .hasMessageContaining("评测门禁未通过");

        // 跑一次（负例用例 → 通过率 0 < 100 → 不达标）
        evalService.start(code, new EvalDtos.RunTriggerRequest(
                null, null, 3, 15000L, null), "tester");
        var done = awaitTerminalByDataset(code);
        assertThat((String) done.get("status")).isIn("SUCCEEDED", "PARTIAL", "FAILED");

        assertThatThrownBy(() -> agentService.setDefaultVersion(owner, agentCode, "1.0.0"))
                .isInstanceOf(com.skill.platform.gateway.common.BizException.class)
                .hasMessageContaining("评测门禁未通过");

        // 门禁关闭 → 放行
        var ds = datasetMapper.selectOne(new LambdaQueryWrapper<com.skill.platform.gateway.dal.entity.EvalDataset>()
                .eq(com.skill.platform.gateway.dal.entity.EvalDataset::getDatasetCode, code)
                .last("LIMIT 1"));
        ds.setGateEnabled(0);
        datasetMapper.updateById(ds);
        var summary = agentService.setDefaultVersion(owner, agentCode, "1.0.0");
        assertThat(summary.defaultVersion()).isEqualTo("1.0.0");
    }

    private Map<String, Object> awaitTerminalByDataset(String datasetCode) {
        long deadline = System.currentTimeMillis() + 10000;
        Map<String, Object> latest = Map.of("status", "RUNNING");
        while (System.currentTimeMillis() < deadline) {
            var runs = evalService.listRuns(datasetCode, null, 1, 1);
            var rows = (List<?>) runs.get("rows");
            if (!rows.isEmpty()) {
                @SuppressWarnings("unchecked")
                Map<String, Object> row = (Map<String, Object>) rows.get(0);
                if (!"RUNNING".equals(row.get("status"))) {
                    return row;
                }
                latest = row;
            }
            try {
                Thread.sleep(150);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return latest;
    }

    @org.springframework.beans.factory.annotation.Autowired
    private com.skill.platform.gateway.service.EvalGateChecker evalGateChecker;

    private Map<String, Object> awaitTerminal(String runId) {
        var view = evalService.runView(runId);
        long deadline = System.currentTimeMillis() + 10000;
        while ("RUNNING".equals(view.get("status")) && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(150);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            view = evalService.runView(runId);
        }
        return view;
    }
}
