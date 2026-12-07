package com.skill.platform.gateway;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.skill.platform.gateway.billing.BillingClient;
import com.skill.platform.gateway.billing.BillingViews;
import com.skill.platform.gateway.dal.entity.Agent;
import com.skill.platform.gateway.dal.entity.AgentVersion;
import com.skill.platform.gateway.dal.entity.AppKey;
import com.skill.platform.gateway.dal.entity.Execution;
import com.skill.platform.gateway.dal.entity.Skill;
import com.skill.platform.gateway.dal.entity.SkillVersion;
import com.skill.platform.gateway.dal.mapper.AgentMapper;
import com.skill.platform.gateway.dal.mapper.AgentVersionMapper;
import com.skill.platform.gateway.dal.mapper.AppKeyMapper;
import com.skill.platform.gateway.dal.mapper.ExecutionMapper;
import com.skill.platform.gateway.dal.mapper.SkillMapper;
import com.skill.platform.gateway.dal.mapper.SkillVersionMapper;
import com.skill.platform.gateway.infra.ExecuteMessageProducer;
import com.skill.platform.gateway.infra.ObjectStorage;
import com.skill.platform.gateway.security.CallerContext;
import com.skill.platform.gateway.service.AgentDtos.AgentExecuteRequest;
import com.skill.platform.gateway.service.AgentDtos.AgentExecuteResult;
import com.skill.platform.gateway.service.AgentDtos.RegisterRequest;
import com.skill.platform.gateway.service.AgentDtos.VersionRegisterRequest;
import com.skill.platform.gateway.service.AgentExecuteService;
import com.skill.platform.gateway.service.AgentService;
import com.skill.platform.gateway.service.ExecuteDtos.ExecuteRequest;
import com.skill.platform.gateway.service.ExecuteDtos.ExecuteResult;
import com.skill.platform.gateway.service.ExecuteService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;

/**
 * Agent 受理链路测试（V3.0）：解析回退 / 状态校验 / 绑定精确解析（防同名劫持）/
 * 归因列落库 / 幂等一致性 / retry 保留 Agent 归因 / 定价继承绑定 Skill。
 */
@SpringBootTest
@ActiveProfiles("local")
class AgentExecuteServiceTest {

    @Autowired
    private AgentExecuteService agentExecuteService;
    @Autowired
    private AgentService agentService;
    @Autowired
    private ExecuteService executeService;
    @Autowired
    private AgentMapper agentMapper;
    @Autowired
    private AgentVersionMapper agentVersionMapper;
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

    private String uniq() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private CallerContext seedAppKey() {
        String appKeyId = "sk-agent-" + uniq();
        AppKey appKey = new AppKey();
        appKey.setAppKeyId(appKeyId);
        appKey.setTenantId("tenant-" + uniq());
        appKey.setSecretCipher("cipher");
        appKey.setStatus(1);
        appKeyMapper.insert(appKey);
        return new CallerContext(appKeyId, appKey.getTenantId());
    }

    /** 种子 Skill（含已发布版本与包对象），返回 tenantId */
    private String seedSkill(String skillCode, String visibility, String pricingConfig) {
        String tenantId = "tenant-" + uniq();
        Skill skill = new Skill();
        skill.setTenantId(tenantId);
        skill.setSkillCode(skillCode);
        skill.setName(skillCode);
        skill.setVisibility(visibility);
        skill.setPricingConfig(pricingConfig);
        skill.setDefaultVersion("1.0.0");
        skill.setStatus(1);
        skill.setCreatedBy("tester");
        skillMapper.insert(skill);
        SkillVersion version = new SkillVersion();
        version.setSkillId(skill.getId());
        version.setVersion("1.0.0");
        version.setOssKey("skill/%s/%s/1.0.0/skill.zip".formatted(tenantId, skillCode));
        version.setPackageSha256("a".repeat(64));
        version.setPackageSize(100L);
        version.setStatus(SkillVersion.STATUS_PUBLISHED);
        version.setUploadedBy("tester");
        skillVersionMapper.insert(version);
        objectStorage.put(version.getOssKey(), "zip-bytes".getBytes(), "application/zip");
        return tenantId;
    }

    /** 登记 PUBLIC Agent + 注册版本并发布，返回 agentCode */
    private String seedPublishedAgent(String skillTenant, String skillCode) {
        String agentCode = "agent-" + uniq();
        agentService.register("agent-owner-" + uniq(), "tester",
                new RegisterRequest(agentCode, "Agent", null, null, "PUBLIC"));
        Agent agent = agentMapper.selectOne(new LambdaQueryWrapper<Agent>()
                .eq(Agent::getAgentCode, agentCode));
        agentService.registerVersion(agent.getTenantId(), agentCode, "tester",
                new VersionRegisterRequest("1.0.0", skillTenant, skillCode, null, null, null, null, null));
        agentService.reviewVersion(agent.getTenantId(), agentCode, "1.0.0", 1, "reviewer", null);
        agentService.setVisibility(agent.getTenantId(), agentCode, "PUBLIC");
        return agentCode;
    }

    private void mockFreezeOk() {
        when(billingClient.freeze(any(), any(), anyLong()))
                .thenAnswer(inv -> new BillingViews.FreezeResult("hold_" + uniq(),
                        inv.getArgument(2), false));
    }

    private AgentExecuteRequest executeRequest() {
        return new AgentExecuteRequest(null, null, "req-" + uniq(), null, "生成文案", null, null);
    }

    // ------------------------------------------------------------------
    // 解析与受理
    // ------------------------------------------------------------------

    @Test
    void execute_resolves_public_agent_and_writes_attribution() {
        mockFreezeOk();
        CallerContext caller = seedAppKey();
        String skillCode = "skill-" + uniq();
        String skillTenant = seedSkill(skillCode, "PUBLIC", "{\"mode\":\"PER_EXECUTION\",\"points\":5}");
        String agentCode = seedPublishedAgent(skillTenant, skillCode);

        AgentExecuteResult result = agentExecuteService.execute(caller, agentCode, executeRequest());

        assertThat(result.status()).isEqualTo("PENDING");
        assertThat(result.agentCode()).isEqualTo(agentCode);
        assertThat(result.agentVersion()).isEqualTo("1.0.0");
        assertThat(result.resolvedSkillCode()).isEqualTo(skillCode);
        Execution execution = executionMapper.selectOne(new LambdaQueryWrapper<Execution>()
                .eq(Execution::getTaskId, result.taskId()));
        assertThat(execution.getAgentCode()).isEqualTo(agentCode);
        assertThat(execution.getAgentVersion()).isEqualTo("1.0.0");
        assertThat(execution.getAgentId()).isNotNull();
        // 解析到绑定 Skill（非 caller 租户，PUBLIC 回退）
        assertThat(execution.getSkillCode()).isEqualTo(skillCode);
        // 定价快照继承绑定 Skill
        assertThat(execution.getPricingSnapshot()).contains("PER_EXECUTION");
    }

    @Test
    void execute_rejects_unknown_agent() {
        CallerContext caller = seedAppKey();
        assertThatThrownBy(() -> agentExecuteService.execute(caller, "ghost-" + uniq(),
                executeRequest()))
                .isInstanceOf(com.skill.platform.gateway.common.BizException.class);
    }

    @Test
    void execute_rejects_agent_without_default_version() {
        CallerContext caller = seedAppKey();
        String agentCode = "agent-" + uniq();
        agentService.register(caller.tenantId(), "tester",
                new RegisterRequest(agentCode, "Agent", null, null, null));
        assertThatThrownBy(() -> agentExecuteService.execute(caller, agentCode, executeRequest()))
                .isInstanceOf(com.skill.platform.gateway.common.BizException.class)
                .hasMessageContaining("默认版本");
    }

    @Test
    void execute_rejects_unpublished_default_version() {
        CallerContext caller = seedAppKey();
        String skillCode = "skill-" + uniq();
        String skillTenant = seedSkill(skillCode, "PUBLIC", "{\"mode\":\"FREE\"}");
        String agentCode = "agent-" + uniq();
        String tenant = "owner-" + uniq();
        agentService.register(tenant, "tester",
                new RegisterRequest(agentCode, "Agent", null, null, "PUBLIC"));
        agentService.registerVersion(tenant, agentCode, "tester",
                new VersionRegisterRequest("1.0.0", skillTenant, skillCode, null, null, null, null, null));
        // 模拟默认版本已指向该版本但尚未审核发布（status=0）
        Agent owner = agentMapper.selectOne(new LambdaQueryWrapper<Agent>()
                .eq(Agent::getTenantId, tenant).eq(Agent::getAgentCode, agentCode));
        owner.setDefaultVersion("1.0.0");
        agentMapper.updateById(owner);
        assertThatThrownBy(() -> agentExecuteService.execute(caller, agentCode, executeRequest()))
                .isInstanceOf(com.skill.platform.gateway.common.BizException.class)
                .hasMessageContaining("未发布");
    }

    // ------------------------------------------------------------------
    // 绑定精确解析：caller 租户同名 Skill 不劫持
    // ------------------------------------------------------------------

    @Test
    void binding_resolution_prefers_bound_skill_not_caller_same_name_skill() {
        mockFreezeOk();
        CallerContext caller = seedAppKey();
        String skillCode = "skill-" + uniq();
        // caller 租户有一个同名 Skill（PRIVATE，指向不同包）
        String callerTenantShadow = seedSkillInTenant(caller.tenantId(), skillCode);
        // Agent 绑定的是另一租户的同名 PUBLIC Skill
        String boundTenant = seedSkill(skillCode, "PUBLIC", "{\"mode\":\"FREE\"}");
        assertThat(callerTenantShadow).isEqualTo(caller.tenantId());
        String agentCode = seedPublishedAgent(boundTenant, skillCode);

        AgentExecuteResult result = agentExecuteService.execute(caller, agentCode, executeRequest());
        Execution execution = executionMapper.selectOne(new LambdaQueryWrapper<Execution>()
                .eq(Execution::getTaskId, result.taskId()));
        // 必须解析到绑定租户的 Skill（ pricing 快照 FREE 可区分两个同名 Skill）
        assertThat(execution.getPricingSnapshot()).contains("FREE");
    }

    private String seedSkillInTenant(String tenantId, String skillCode) {
        Skill skill = new Skill();
        skill.setTenantId(tenantId);
        skill.setSkillCode(skillCode);
        skill.setName(skillCode);
        skill.setVisibility("PRIVATE");
        skill.setPricingConfig("{\"mode\":\"PER_EXECUTION\",\"points\":99}");
        skill.setDefaultVersion("1.0.0");
        skill.setStatus(1);
        skill.setCreatedBy("tester");
        skillMapper.insert(skill);
        SkillVersion version = new SkillVersion();
        version.setSkillId(skill.getId());
        version.setVersion("1.0.0");
        version.setOssKey("skill/%s/%s/1.0.0/skill.zip".formatted(tenantId, skillCode));
        version.setPackageSha256("b".repeat(64));
        version.setPackageSize(100L);
        version.setStatus(SkillVersion.STATUS_PUBLISHED);
        version.setUploadedBy("tester");
        skillVersionMapper.insert(version);
        objectStorage.put(version.getOssKey(), "zip-bytes".getBytes(), "application/zip");
        return tenantId;
    }

    // ------------------------------------------------------------------
    // 幂等一致性：跨入口复用 clientRequestId 显式拒绝
    // ------------------------------------------------------------------

    @Test
    void idempotent_hit_within_agent_entry_returns_same_task() {
        mockFreezeOk();
        CallerContext caller = seedAppKey();
        String skillCode = "skill-" + uniq();
        String skillTenant = seedSkill(skillCode, "PUBLIC", "{\"mode\":\"FREE\"}");
        String agentCode = seedPublishedAgent(skillTenant, skillCode);
        String clientRequestId = "req-" + uniq();
        AgentExecuteRequest request = new AgentExecuteRequest(null, null, clientRequestId,
                null, null, null, null);

        AgentExecuteResult first = agentExecuteService.execute(caller, agentCode, request);
        AgentExecuteResult second = agentExecuteService.execute(caller, agentCode, request);
        assertThat(second.idempotentHit()).isTrue();
        assertThat(second.taskId()).isEqualTo(first.taskId());
    }

    @Test
    void idempotent_key_reuse_across_entry_is_rejected() {
        mockFreezeOk();
        CallerContext caller = seedAppKey();
        String skillCode = "skill-" + uniq();
        String skillTenant = seedSkill(skillCode, "PUBLIC", "{\"mode\":\"FREE\"}");
        String agentCode = seedPublishedAgent(skillTenant, skillCode);
        String clientRequestId = "req-" + uniq();

        // 先直连 Skill 入口占用幂等键
        ExecuteResult direct = executeService.submit(caller,
                new ExecuteRequest(skillCode, null, null, null, clientRequestId,
                        null, "do", null, null));
        assertThat(direct.status()).isEqualTo("PENDING");

        // 再经 Agent 入口复用同一 clientRequestId → 40001 显式拒绝
        assertThatThrownBy(() -> agentExecuteService.execute(caller, agentCode,
                new AgentExecuteRequest(null, null, clientRequestId, null, null, null, null)))
                .isInstanceOf(com.skill.platform.gateway.common.BizException.class)
                .hasMessageContaining("已被其他入口");
    }

    // ------------------------------------------------------------------
    // retry 保留 Agent 归因
    // ------------------------------------------------------------------

    @Test
    void retry_of_agent_task_preserves_attribution_and_uses_binding() {
        mockFreezeOk();
        CallerContext caller = seedAppKey();
        String skillCode = "skill-" + uniq();
        String skillTenant = seedSkill(skillCode, "PUBLIC", "{\"mode\":\"FREE\"}");
        String agentCode = seedPublishedAgent(skillTenant, skillCode);

        AgentExecuteResult first = agentExecuteService.execute(caller, agentCode, executeRequest());
        // 直接受理后置为 FAILED，模拟失败任务（绕过 worker）
        Execution execution = executionMapper.selectOne(new LambdaQueryWrapper<Execution>()
                .eq(Execution::getTaskId, first.taskId()));
        execution.setStatus(Execution.STATUS_FAILED);
        executionMapper.updateById(execution);

        ExecuteResult retry = executeService.retry(caller, first.taskId());
        assertThat(retry.status()).isEqualTo("PENDING");
        Execution retried = executionMapper.selectOne(new LambdaQueryWrapper<Execution>()
                .eq(Execution::getTaskId, retry.taskId()));
        assertThat(retried.getAgentCode()).isEqualTo(agentCode);
        assertThat(retried.getAgentVersion()).isEqualTo("1.0.0");
        assertThat(retried.getSkillCode()).isEqualTo(skillCode);
    }
}
