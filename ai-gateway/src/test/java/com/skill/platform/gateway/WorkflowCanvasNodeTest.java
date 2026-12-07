package com.skill.platform.gateway;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.skill.platform.gateway.dal.mapper.WorkflowNodeRunMapper;
import com.skill.platform.gateway.dal.mapper.WorkflowRunMapper;
import com.skill.platform.gateway.service.AgentService;
import com.skill.platform.gateway.service.EvalGateChecker;
import com.skill.platform.gateway.service.ModelGatewayService;
import com.skill.platform.gateway.service.WorkflowDtos;
import com.skill.platform.gateway.service.WorkflowDtos.Graph;
import com.skill.platform.gateway.service.WorkflowDtos.RunRequest;
import com.skill.platform.gateway.billing.BillingClient;
import com.skill.platform.gateway.dal.entity.WorkflowRun;
import com.skill.platform.gateway.infra.ExecuteMessageProducer;
import com.skill.platform.gateway.service.IntentModelClient;
import com.skill.platform.gateway.service.WorkflowEngineService;
import com.skill.platform.gateway.service.WorkflowService;
import com.skill.platform.gateway.service.IntentModelClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * 画布 LLM/CODE 节点测试（V3.7）：LLM 直调模型网关（{{插值}}）、Aviator 表达式求值、
 * 全链路 START → LLM → CODE → END。
 */
@SpringBootTest
@ActiveProfiles("local")
class WorkflowCanvasNodeTest {

    @Autowired
    private WorkflowService workflowService;
    @Autowired
    private WorkflowEngineService engine;

    @MockBean
    private IntentModelClient intentModelClient;
    @MockBean
    private BillingClient billingClient;
    @MockBean
    private ExecuteMessageProducer messageProducer;

    private String uniq() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private Graph.Node node(String key, String type, String name, Graph.Node.Config config) {
        return new Graph.Node(key, type, name, null, null, config);
    }

    private Graph.Edge edge(String from, String to) {
        return new Graph.Edge(from, to, null);
    }

    @Test
    void llm_node_calls_model_gateway() throws Exception {
        String code = "wf-llm-" + uniq();
        when(intentModelClient.chat(anyString())).thenReturn(new com.skill.platform.gateway.service.ModelGatewayService
                .GatewayResult(200, "{\"choices\":[{\"message\":{\"content\":\"摘要结果\"}}]}".getBytes(StandardCharsets.UTF_8),
                        "application/json"));

        workflowService.create("tester", code, new WorkflowDtos.SaveRequest("LLM 测试", null,
                new Graph(
                        List.of(node("start", "START", "开始", null),
                                node("sum", "LLM", "摘要",
                                        new Graph.Node.Config(null, null, "llm-text", null, null,
                                                null, null, "你是摘要助手", "总结以下内容", null)),
                                node("end", "END", "结束", null)),
                        List.of(edge("start", "sum"), edge("sum", "end")))));
        workflowService.setStatus(code, true);

        var view = engine.start(code, new RunRequest("一段长文本", null), "tester");
        long deadline = System.currentTimeMillis() + 5000;
        var done = engine.runView(view.runId());
        while (WorkflowRun.STATUS_RUNNING.equals(done.status()) && System.currentTimeMillis() < deadline) {
            Thread.sleep(100);
            done = engine.runView(view.runId());
        }
        assertThat(done.status()).isEqualTo(WorkflowRun.STATUS_SUCCEEDED);
        var sumNode = done.nodes().stream().filter(n -> n.nodeKey().equals("sum")).findFirst().orElseThrow();
        assertThat(sumNode.status()).isEqualTo(com.skill.platform.gateway.dal.entity.WorkflowNodeRun.STATUS_SUCCEEDED);
        assertThat(sumNode.output()).contains("摘要结果");
    }

    @Test
    void code_node_evaluates_expression() {
        String code = "wf-code-" + uniq();
        workflowService.create("tester", code, new WorkflowDtos.SaveRequest("CODE 测试", null,
                new Graph(
                        List.of(node("start", "START", "开始", null),
                                node("calc", "CODE", "计算",
                                        new Graph.Node.Config(null, null, null, null, null,
                                                null, null, null, null,
                                                "input")),
                                node("end", "END", "结束", null)),
                        List.of(edge("start", "calc"), edge("calc", "end")))));
        workflowService.setStatus(code, true);

        var view = engine.start(code, new RunRequest("hello world", null), "tester");
        assertThat(view.status()).isEqualTo(WorkflowRun.STATUS_SUCCEEDED);
        var calcNode = view.nodes().stream().filter(n -> n.nodeKey().equals("calc")).findFirst().orElseThrow();
        assertThat(calcNode.status()).isEqualTo(com.skill.platform.gateway.dal.entity.WorkflowNodeRun.STATUS_SUCCEEDED);
        assertThat(calcNode.output()).contains("hello world");
    }

    @Test
    void code_node_bad_expression_rejected_at_save() {
        String code = "wf-bad-expr-" + uniq();
        Graph badGraph = new Graph(
                List.of(node("start", "START", "开始", null),
                        node("calc", "CODE", "计算",
                                new Graph.Node.Config(null, null, null, null, null,
                                        null, null, null, null,
                                        "this is not valid aviator {{")),
                        node("end", "END", "结束", null)),
                List.of(edge("start", "calc")));
        assertThatThrownBy(() -> workflowService.create("tester", code,
                new WorkflowDtos.SaveRequest("坏表达式", null, badGraph)))
                .isInstanceOf(com.skill.platform.gateway.common.BizException.class)
                .hasMessageContaining("编译失败");
    }

    @Autowired
    private com.skill.platform.gateway.dal.mapper.WorkflowRunMapper runMapper;
}
