package com.skill.platform.gateway;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.skill.platform.gateway.billing.BillingClient;
import com.skill.platform.gateway.billing.BillingViews;
import com.skill.platform.gateway.dal.entity.Agent;
import com.skill.platform.gateway.dal.entity.AppKey;
import com.skill.platform.gateway.dal.entity.Execution;
import com.skill.platform.gateway.dal.entity.Skill;
import com.skill.platform.gateway.dal.entity.SkillVersion;
import com.skill.platform.gateway.dal.entity.WorkflowNodeRun;
import com.skill.platform.gateway.dal.entity.WorkflowRun;
import com.skill.platform.gateway.dal.mapper.AgentMapper;
import com.skill.platform.gateway.dal.mapper.AppKeyMapper;
import com.skill.platform.gateway.dal.mapper.ExecutionMapper;
import com.skill.platform.gateway.dal.mapper.SkillMapper;
import com.skill.platform.gateway.dal.mapper.SkillVersionMapper;
import com.skill.platform.gateway.dal.mapper.WorkflowNodeRunMapper;
import com.skill.platform.gateway.dal.mapper.WorkflowRunMapper;
import com.skill.platform.gateway.infra.ExecuteMessageProducer;
import com.skill.platform.gateway.infra.ObjectStorage;
import com.skill.platform.gateway.service.AgentDtos.AgentExecuteRequest;
import com.skill.platform.gateway.service.AgentDtos.RegisterRequest;
import com.skill.platform.gateway.service.AgentDtos.VersionRegisterRequest;
import com.skill.platform.gateway.service.AgentService;
import com.skill.platform.gateway.service.IntentModelClient;
import com.skill.platform.gateway.service.ModelGatewayService;
import com.skill.platform.gateway.service.WorkflowDtos.Graph;
import com.skill.platform.gateway.service.WorkflowDtos.RunRequest;
import com.skill.platform.gateway.service.WorkflowDtos.RunView;
import com.skill.platform.gateway.service.WorkflowDtos.SaveRequest;
import com.skill.platform.gateway.service.WorkflowEngineService;
import com.skill.platform.gateway.service.WorkflowService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * 画布编排引擎测试（V3.1）：DAG 级联 / 意图识别自动路由（条件边+通配兜底）/
 * 图校验（环检测）/ 失败传播（SKIPPED）/ PARTIAL 终态。
 */
@SpringBootTest
@ActiveProfiles("local")
@TestPropertySource(properties = "skill-platform.workflow.system-appkey=sk-wf-system-test")
class WorkflowEngineTest {

    @Autowired
    private WorkflowService workflowService;
    @Autowired
    private WorkflowEngineService engine;
    @Autowired
    private WorkflowRunMapper runMapper;
    @Autowired
    private WorkflowNodeRunMapper nodeMapper;
    @Autowired
    private AgentService agentService;
    @Autowired
    private AgentMapper agentMapper;
    @Autowired
    private AppKeyMapper appKeyMapper;
    @Autowired
    private SkillMapper skillMapper;
    @Autowired
    private SkillVersionMapper skillVersionMapper;
    @Autowired
    private ExecutionMapper executionMapper;
    @Autowired
    private ObjectStorage objectStorage;

    @MockBean
    private BillingClient billingClient;
    @MockBean
    private ExecuteMessageProducer messageProducer;
    @MockBean
    private IntentModelClient intentModelClient;

    private String uniq() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private void seedSystemAppKey() {
        String id = "sk-wf-system-test";
        if (appKeyMapper.selectCount(new LambdaQueryWrapper<AppKey>()
                .eq(AppKey::getAppKeyId, id)) == 0) {
            AppKey appKey = new AppKey();
            appKey.setAppKeyId(id);
            appKey.setTenantId("wf-system");
            appKey.setSecretCipher("cipher");
            appKey.setStatus(1);
            appKeyMapper.insert(appKey);
        }
    }

    /** 种子已发布 PUBLIC Agent（FREE Skill 运行体），返回 agentCode */
    private String seedAgent() {
        String tenant = "wf-skill-" + uniq();
        String skillCode = "skill-" + uniq();
        Skill skill = new Skill();
        skill.setTenantId(tenant);
        skill.setSkillCode(skillCode);
        skill.setName(skillCode);
        skill.setVisibility("PUBLIC");
        skill.setPricingConfig("{\"mode\":\"FREE\"}");
        skill.setDefaultVersion("1.0.0");
        skill.setStatus(1);
        skill.setCreatedBy("tester");
        skillMapper.insert(skill);
        SkillVersion version = new SkillVersion();
        version.setSkillId(skill.getId());
        version.setVersion("1.0.0");
        version.setOssKey("skill/%s/%s/1.0.0/skill.zip".formatted(tenant, skillCode));
        version.setPackageSha256("d".repeat(64));
        version.setPackageSize(100L);
        version.setStatus(SkillVersion.STATUS_PUBLISHED);
        version.setUploadedBy("tester");
        skillVersionMapper.insert(version);
        objectStorage.put(version.getOssKey(), "zip".getBytes(), "application/zip");

        String agentCode = "agent-" + uniq();
        String owner = "wf-owner-" + uniq();
        agentService.register(owner, "tester", new RegisterRequest(agentCode, "Agent", null,
                null, "PUBLIC"));
        agentService.registerVersion(owner, agentCode, "tester",
                new VersionRegisterRequest("1.0.0", tenant, skillCode, null, null, null, null, null));
        agentService.reviewVersion(owner, agentCode, "1.0.0", 1, "reviewer", null);
        agentService.setVisibility(owner, agentCode, "PUBLIC");
        return agentCode;
    }

    private Graph.Node node(String key, String type, String name, Graph.Node.Config config) {
        return new Graph.Node(key, type, name, null, null, config);
    }

    private Graph.Edge edge(String from, String to, String intent) {
        return new Graph.Edge(from, to, intent == null ? null : new Graph.Edge.Condition(intent));
    }

    // ------------------------------------------------------------------
    // 图校验
    // ------------------------------------------------------------------

    @Test
    void save_rejects_cycle() {
        String code = "wf-" + uniq();
        String agentCode = seedAgent();
        Graph cyclic = new Graph(
                List.of(node("start", "START", "开始", null),
                        node("a", "AGENT", "A", new Graph.Node.Config(agentCode, null, null, null, null, null, null, null, null, null)),
                        node("end", "END", "结束", null)),
                List.of(edge("start", "a", null), edge("a", "end", null), edge("end", "a", null)));
        assertThatThrownBy(() -> workflowService.create("tester", code,
                new SaveRequest("环图", null, cyclic)))
                .isInstanceOf(com.skill.platform.gateway.common.BizException.class)
                .hasMessageContaining("环");
    }

    // ------------------------------------------------------------------
    // 直线 DAG：START → AGENT → END
    // ------------------------------------------------------------------

    @Test
    void straight_dag_runs_agent_and_succeeds() throws Exception {
        seedSystemAppKey();
        String agentCode = seedAgent();
        String code = "wf-" + uniq();
        workflowService.create("tester", code, new SaveRequest("直线", null, new Graph(
                List.of(node("start", "START", "开始", null),
                        node("work", "AGENT", "干活", new Graph.Node.Config(agentCode, null, null, null, null, null, null, null, null, null)),
                        node("end", "END", "结束", null)),
                List.of(edge("start", "work", null), edge("work", "end", null)))));
        workflowService.setStatus(code, true);

        RunView view = engine.start(code, new RunRequest("做一件事", null), "tester");
        assertThat(view.status()).isEqualTo(WorkflowRun.STATUS_RUNNING);
        assertThat(view.nodes().stream().filter(n -> n.nodeKey().equals("work")).findFirst()
                .orElseThrow().status()).isEqualTo(WorkflowNodeRun.STATUS_RUNNING);
        String taskId = view.nodes().stream().filter(n -> n.nodeKey().equals("work"))
                .findFirst().orElseThrow().taskId();
        assertThat(taskId).isNotNull();
        // 受理落库（幂等键 = run+node 可追溯）
        Execution execution = executionMapper.selectOne(new LambdaQueryWrapper<Execution>()
                .eq(Execution::getTaskId, taskId));
        assertThat(execution.getSkillCode()).startsWith("skill-");
        assertThat(execution.getClientRequestId()).isEqualTo("wf-" + view.runId() + "-work");

        // 模拟 worker 完成
        execution.setStatus(Execution.STATUS_SUCCEEDED);
        execution.setTokensUsed(100);
        executionMapper.updateById(execution);
        engine.advance(view.runId());

        RunView done = engine.runView(view.runId());
        assertThat(done.status()).isEqualTo(WorkflowRun.STATUS_SUCCEEDED);
        assertThat(done.nodes().stream().filter(n -> n.nodeKey().equals("end")).findFirst()
                .orElseThrow().status()).isEqualTo(WorkflowNodeRun.STATUS_SUCCEEDED);
    }

    // ------------------------------------------------------------------
    // 意图识别自动路由：INTENT 条件边命中一支、跳过另一支
    // ------------------------------------------------------------------

    @Test
    void intent_routes_to_matching_branch_only() throws Exception {
        seedSystemAppKey();
        String copyAgent = seedAgent();
        String dataAgent = seedAgent();
        String code = "wf-" + uniq();
        workflowService.create("tester", code, new SaveRequest("意图路由", null, new Graph(
                List.of(node("start", "START", "开始", null),
                        node("route", "INTENT", "意图识别",
                                new Graph.Node.Config(null, null, "llm-text", List.of(new Graph.Node.IntentOption("文案生成", "想生成文案"),
                                                new Graph.Node.IntentOption("数据分析", "想分析数据")), null, null, null, null, null, null)),
                        node("copy", "AGENT", "文案", new Graph.Node.Config(copyAgent, null, null, null, null, null, null, null, null, null)),
                        node("data", "AGENT", "数据", new Graph.Node.Config(dataAgent, null, null, null, null, null, null, null, null, null)),
                        node("end", "END", "结束", null)),
                List.of(edge("start", "route", null),
                        edge("route", "copy", "文案生成"),
                        edge("route", "data", "数据分析"),
                        edge("copy", "end", null),
                        edge("data", "end", null)))));
        workflowService.setStatus(code, true);

        when(intentModelClient.chat(anyString())).thenReturn(new ModelGatewayService.GatewayResult(
                200, ("{\"choices\":[{\"message\":{\"content\":\"{\\\"intent\\\":\\\"文案生成\\\"}\"}}],"
                + "\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":2}}").getBytes(),
                "application/json"));

        RunView view = engine.start(code, new RunRequest("帮我写一段文案", null), "tester");
        var copyNode = view.nodes().stream().filter(n -> n.nodeKey().equals("copy")).findFirst().orElseThrow();
        var dataNode = view.nodes().stream().filter(n -> n.nodeKey().equals("data")).findFirst().orElseThrow();
        assertThat(copyNode.status()).isEqualTo(WorkflowNodeRun.STATUS_RUNNING);
        assertThat(dataNode.status()).isEqualTo(WorkflowNodeRun.STATUS_SKIPPED);
        var routeNode = view.nodes().stream().filter(n -> n.nodeKey().equals("route")).findFirst().orElseThrow();
        assertThat(routeNode.output()).contains("文案生成");

        // 完成命中的分支
        Execution execution = executionMapper.selectOne(new LambdaQueryWrapper<Execution>()
                .eq(Execution::getTaskId, copyNode.taskId()));
        execution.setStatus(Execution.STATUS_SUCCEEDED);
        executionMapper.updateById(execution);
        engine.advance(view.runId());

        RunView done = engine.runView(view.runId());
        assertThat(done.status()).isEqualTo(WorkflowRun.STATUS_SUCCEEDED);
    }

    // ------------------------------------------------------------------
    // 通配兜底边：意图不命中候选 → * 分支接管
    // ------------------------------------------------------------------

    @Test
    void intent_fallback_wildcard_edge_takes_over() throws Exception {
        seedSystemAppKey();
        String fallbackAgent = seedAgent();
        String aAgent = seedAgent();
        String code = "wf-" + uniq();
        workflowService.create("tester", code, new SaveRequest("兜底", null, new Graph(
                List.of(node("start", "START", "开始", null),
                        node("route", "INTENT", "意图识别",
                                new Graph.Node.Config(null, null, "llm-text", List.of(new Graph.Node.IntentOption("A", null)), null, null, null, null, null, null)),
                        node("brA", "AGENT", "A支", new Graph.Node.Config(aAgent, null, null, null, null, null, null, null, null, null)),
                        node("fallback", "AGENT", "兜底", new Graph.Node.Config(fallbackAgent, null, null, null, null, null, null, null, null, null)),
                        node("end", "END", "结束", null)),
                List.of(edge("start", "route", null),
                        edge("route", "brA", "A"),
                        edge("route", "fallback", "*"),
                        edge("brA", "end", null),
                        edge("fallback", "end", null)))));
        workflowService.setStatus(code, true);

        // 模型给出未知意图 → unknown → 仅 * 边命中
        when(intentModelClient.chat(anyString())).thenReturn(new ModelGatewayService.GatewayResult(
                200, "{\"choices\":[{\"message\":{\"content\":\"{\"intent\":\"笑话\"}\"}}]}".getBytes(),
                "application/json"));

        RunView view = engine.start(code, new RunRequest("讲个笑话", null), "tester");
        assertThat(view.nodes().stream().filter(n -> n.nodeKey().equals("brA")).findFirst()
                .orElseThrow().status()).isEqualTo(WorkflowNodeRun.STATUS_SKIPPED);
        assertThat(view.nodes().stream().filter(n -> n.nodeKey().equals("fallback")).findFirst()
                .orElseThrow().status()).isEqualTo(WorkflowNodeRun.STATUS_RUNNING);
    }

    // ------------------------------------------------------------------
    // 失败传播：AGENT 失败 → 下游 SKIPPED → run FAILED
    // ------------------------------------------------------------------

    @Test
    void agent_failure_propagates_as_failed_run() throws Exception {
        seedSystemAppKey();
        String agentCode = seedAgent();
        String code = "wf-" + uniq();
        workflowService.create("tester", code, new SaveRequest("失败", null, new Graph(
                List.of(node("start", "START", "开始", null),
                        node("work", "AGENT", "干活", new Graph.Node.Config(agentCode, null, null, null, null, null, null, null, null, null)),
                        node("end", "END", "结束", null)),
                List.of(edge("start", "work", null), edge("work", "end", null)))));
        workflowService.setStatus(code, true);

        RunView view = engine.start(code, new RunRequest("x", null), "tester");
        String taskId = view.nodes().stream().filter(n -> n.nodeKey().equals("work"))
                .findFirst().orElseThrow().taskId();
        Execution execution = executionMapper.selectOne(new LambdaQueryWrapper<Execution>()
                .eq(Execution::getTaskId, taskId));
        execution.setStatus(Execution.STATUS_FAILED);
        execution.setErrorCode("TIMEOUT");
        executionMapper.updateById(execution);
        engine.advance(view.runId());

        RunView done = engine.runView(view.runId());
        assertThat(done.status()).isEqualTo(WorkflowRun.STATUS_FAILED);
        assertThat(done.nodes().stream().filter(n -> n.nodeKey().equals("end")).findFirst()
                .orElseThrow().status()).isEqualTo(WorkflowNodeRun.STATUS_SKIPPED);
    }

    // ------------------------------------------------------------------
    // 未发布不可运行
    // ------------------------------------------------------------------

    @Test
    void draft_workflow_cannot_run() {
        String code = "wf-" + uniq();
        workflowService.create("tester", code, new SaveRequest("草稿", null, new Graph(
                List.of(node("start", "START", "开始", null),
                        node("end", "END", "结束", null)),
                List.of(edge("start", "end", null)))));
        assertThatThrownBy(() -> engine.start(code, new RunRequest("x", null), "tester"))
                .isInstanceOf(com.skill.platform.gateway.common.BizException.class)
                .hasMessageContaining("未发布");
    }
}
