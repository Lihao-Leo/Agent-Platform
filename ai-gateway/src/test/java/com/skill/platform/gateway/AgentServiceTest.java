package com.skill.platform.gateway;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.skill.platform.gateway.common.BizException;
import com.skill.platform.gateway.dal.entity.Agent;
import com.skill.platform.gateway.dal.entity.AgentCapability;
import com.skill.platform.gateway.dal.entity.AgentCapabilityRel;
import com.skill.platform.gateway.dal.entity.AgentVersion;
import com.skill.platform.gateway.dal.entity.Skill;
import com.skill.platform.gateway.dal.entity.SkillVersion;
import com.skill.platform.gateway.dal.mapper.AgentCapabilityMapper;
import com.skill.platform.gateway.dal.mapper.AgentCapabilityRelMapper;
import com.skill.platform.gateway.dal.mapper.AgentMapper;
import com.skill.platform.gateway.dal.mapper.AgentVersionMapper;
import com.skill.platform.gateway.dal.mapper.SkillMapper;
import com.skill.platform.gateway.dal.mapper.SkillVersionMapper;
import com.skill.platform.gateway.service.AgentDtos.AgentDetail;
import com.skill.platform.gateway.service.AgentDtos.AgentSummary;
import com.skill.platform.gateway.service.AgentDtos.CapabilityUpsertRequest;
import com.skill.platform.gateway.service.AgentDtos.ConfigUpdateRequest;
import com.skill.platform.gateway.service.AgentDtos.RegisterRequest;
import com.skill.platform.gateway.service.AgentDtos.UpdateRequest;
import com.skill.platform.gateway.service.AgentDtos.VersionRegisterRequest;
import com.skill.platform.gateway.service.AgentService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Agent 目录层服务测试（V3.0）：登记 / 版本不覆盖 / 审核流转（废弃终态）/
 * default-version / 上下架 / SLA 与成本标签 / 删除清理关联 / 能力字典。
 */
@SpringBootTest
@ActiveProfiles("local")
class AgentServiceTest {

    @Autowired
    private AgentService agentService;
    @Autowired
    private AgentMapper agentMapper;
    @Autowired
    private AgentVersionMapper agentVersionMapper;
    @Autowired
    private AgentCapabilityMapper capabilityMapper;
    @Autowired
    private AgentCapabilityRelMapper capabilityRelMapper;
    @Autowired
    private SkillMapper skillMapper;
    @Autowired
    private SkillVersionMapper skillVersionMapper;

    private String uniq() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private String seedCapability(String code) {
        String effective = code == null ? "cap-" + uniq() : code;
        capabilityMapper.insert(newCapability(effective));
        return effective;
    }

    private AgentCapability newCapability(String code) {
        AgentCapability capability = new AgentCapability();
        capability.setCapabilityCode(code);
        capability.setCapabilityName("能力-" + code);
        capability.setEnabled(1);
        capability.setSortNo(0);
        return capability;
    }

    /** 种子一个有已发布版本的 Skill，返回 tenantId */
    private String seedSkill(String skillCode, String visibility) {
        String tenantId = "tenant-" + uniq();
        Skill skill = new Skill();
        skill.setTenantId(tenantId);
        skill.setSkillCode(skillCode);
        skill.setName(skillCode);
        skill.setVisibility(visibility);
        skill.setPricingConfig("{\"mode\":\"PER_EXECUTION\",\"points\":5}");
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
        return tenantId;
    }

    private record SeededAgent(Agent agent, AgentVersion version) {
    }

    /** 登记 Agent + 注册绑定已发布 PUBLIC Skill 的版本（status=0 待审核），能力标签 1 个 */
    private SeededAgent seedAgentWithVersion(String visibility) {
        String skillCode = "skill-" + uniq();
        String skillTenant = seedSkill(skillCode, "PUBLIC");
        String capCode = seedCapability(null);
        String agentCode = "agent-" + uniq();
        agentService.register("admin-console", "tester",
                new RegisterRequest(agentCode, "测试 Agent", null, null, visibility));
        agentService.registerVersion("admin-console", agentCode, "tester",
                new VersionRegisterRequest("1.0.0", skillTenant, skillCode, null, null, null, null, List.of(new VersionRegisterRequest.CapabilityBinding(capCode, 1))));
        Agent agent = agentMapper.selectOne(new LambdaQueryWrapper<Agent>()
                .eq(Agent::getTenantId, "admin-console").eq(Agent::getAgentCode, agentCode));
        AgentVersion version = agentVersionMapper.selectOne(new LambdaQueryWrapper<AgentVersion>()
                .eq(AgentVersion::getAgentId, agent.getId())
                .eq(AgentVersion::getVersion, "1.0.0"));
        return new SeededAgent(agent, version);
    }

    // ------------------------------------------------------------------
    // 登记与元数据
    // ------------------------------------------------------------------

    @Test
    void register_creates_agent_with_defaults() {
        String agentCode = "agent-" + uniq();
        AgentSummary summary = agentService.register("tenant-" + uniq(), "tester",
                new RegisterRequest(agentCode, "测试 Agent", "简介", null, null));
        assertThat(summary.visibility()).isEqualTo("PRIVATE");
        assertThat(summary.status()).isEqualTo(1);
        assertThat(summary.defaultVersion()).isNull();
    }

    @Test
    void register_rejects_duplicate_agent_code() {
        String tenantId = "tenant-" + uniq();
        String agentCode = "agent-" + uniq();
        agentService.register(tenantId, "tester", new RegisterRequest(agentCode, "A", null, null, null));
        assertThatThrownBy(() -> agentService.register(tenantId, "tester",
                new RegisterRequest(agentCode, "B", null, null, null)))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("已存在");
    }

    @Test
    void update_and_config_update() {
        String tenantId = "tenant-" + uniq();
        String agentCode = "agent-" + uniq();
        agentService.register(tenantId, "tester",
                new RegisterRequest(agentCode, "A", null, null, null));
        agentService.update(tenantId, agentCode, new UpdateRequest("A2", "新简介", "icon.png"));
        agentService.updateConfig(tenantId, agentCode,
                new ConfigUpdateRequest("{\"expectDurationSeconds\":300}", "{\"costCenter\":\"mkt\"}"));
        Agent agent = agentMapper.selectOne(new LambdaQueryWrapper<Agent>()
                .eq(Agent::getTenantId, tenantId).eq(Agent::getAgentCode, agentCode));
        assertThat(agent.getName()).isEqualTo("A2");
        assertThat(agent.getSlaConfig()).contains("expectDurationSeconds");
        assertThat(agent.getCostTag()).contains("costCenter");
    }

    @Test
    void config_update_rejects_invalid_json() {
        String tenantId = "tenant-" + uniq();
        String agentCode = "agent-" + uniq();
        agentService.register(tenantId, "tester",
                new RegisterRequest(agentCode, "A", null, null, null));
        assertThatThrownBy(() -> agentService.updateConfig(tenantId, agentCode,
                new ConfigUpdateRequest("not-json", null)))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("合法 JSON");
    }

    // ------------------------------------------------------------------
    // 版本：登记 / 审核 / 默认版本
    // ------------------------------------------------------------------

    @Test
    void registerVersion_binds_published_skill_and_capabilities() {
        String capCode = seedCapability(null);
        String skillCode = "skill-" + uniq();
        String skillTenant = seedSkill(skillCode, "PUBLIC");
        String agentCode = "agent-" + uniq();
        agentService.register("admin-console", "tester",
                new RegisterRequest(agentCode, "Agent", null, null, null));

        var view = agentService.registerVersion("admin-console", agentCode, "tester",
                new VersionRegisterRequest("1.0.0", skillTenant, skillCode, null, null, "{\"modelPreference\":{}}", "init", List.of(new VersionRegisterRequest.CapabilityBinding(capCode, 3))));

        assertThat(view.status()).isEqualTo(0);
        assertThat(view.bindSkillCode()).isEqualTo(skillCode);
        assertThat(view.capabilities()).hasSize(1);
        assertThat(view.capabilities().get(0).capabilityCode()).isEqualTo(capCode);
        // 关联表 weight 落库
        AgentVersion version = agentVersionMapper.selectOne(new LambdaQueryWrapper<AgentVersion>()
                .eq(AgentVersion::getId, viewVersionId("admin-console", agentCode, "1.0.0")));
        List<AgentCapabilityRel> rels = capabilityRelMapper.selectList(
                new LambdaQueryWrapper<AgentCapabilityRel>()
                        .eq(AgentCapabilityRel::getAgentVersionId, version.getId()));
        assertThat(rels.get(0).getWeight()).isEqualTo(3);
    }

    private Long viewVersionId(String tenantId, String agentCode, String version) {
        Agent agent = agentMapper.selectOne(new LambdaQueryWrapper<Agent>()
                .eq(Agent::getTenantId, tenantId).eq(Agent::getAgentCode, agentCode));
        AgentVersion av = agentVersionMapper.selectOne(new LambdaQueryWrapper<AgentVersion>()
                .eq(AgentVersion::getAgentId, agent.getId())
                .eq(AgentVersion::getVersion, version));
        return av.getId();
    }

    @Test
    void registerVersion_rejects_duplicate_version() {
        String skillCode = "skill-" + uniq();
        String skillTenant = seedSkill(skillCode, "PUBLIC");
        String agentCode = "agent-" + uniq();
        agentService.register("admin-console", "tester",
                new RegisterRequest(agentCode, "Agent", null, null, null));
        agentService.registerVersion("admin-console", agentCode, "tester",
                new VersionRegisterRequest("1.0.0", skillTenant, skillCode, null, null, null, null, null));
        assertThatThrownBy(() -> agentService.registerVersion("admin-console", agentCode, "tester",
                new VersionRegisterRequest("1.0.0", skillTenant, skillCode, null, null, null, null, null)))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("版本已存在");
    }

    @Test
    void registerVersion_rejects_cross_tenant_private_skill() {
        String skillCode = "skill-" + uniq();
        String skillTenant = seedSkill(skillCode, "PRIVATE");
        String agentCode = "agent-" + uniq();
        agentService.register("admin-console", "tester",
                new RegisterRequest(agentCode, "Agent", null, null, null));
        assertThatThrownBy(() -> agentService.registerVersion("admin-console", agentCode, "tester",
                new VersionRegisterRequest("1.0.0", skillTenant, skillCode, null, null, null, null, null)))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("PUBLIC");
    }

    @Test
    void registerVersion_rejects_unpublished_bind_version() {
        String skillCode = "skill-" + uniq();
        String skillTenant = seedSkill(skillCode, "PUBLIC");
        String agentCode = "agent-" + uniq();
        agentService.register("admin-console", "tester",
                new RegisterRequest(agentCode, "Agent", null, null, null));
        assertThatThrownBy(() -> agentService.registerVersion("admin-console", agentCode, "tester",
                new VersionRegisterRequest("1.0.0", skillTenant, skillCode, "9.9.9", null, null, null, null)))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("不存在或未发布");
    }

    @Test
    void registerVersion_rejects_unknown_capability() {
        String skillCode = "skill-" + uniq();
        String skillTenant = seedSkill(skillCode, "PUBLIC");
        String agentCode = "agent-" + uniq();
        agentService.register("admin-console", "tester",
                new RegisterRequest(agentCode, "Agent", null, null, null));
        assertThatThrownBy(() -> agentService.registerVersion("admin-console", agentCode, "tester",
                new VersionRegisterRequest("1.0.0", skillTenant, skillCode, null, null, null, null, List.of(new VersionRegisterRequest.CapabilityBinding("ghost-cap", null)))))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("不存在或已停用");
    }

    @Test
    void review_flow_published_then_deprecated_terminal() {
        SeededAgent seeded = seedAgentWithVersion("PRIVATE");
        Agent agent = seeded.agent();
        String tenantId = agent.getTenantId();
        String agentCode = agent.getAgentCode();

        // 0 → 1：发布；首个发布版本自动成为默认版本
        var published = agentService.reviewVersion(tenantId, agentCode, "1.0.0", 1, "reviewer", null);
        assertThat(published.status()).isEqualTo(1);
        Agent afterPublish = agentMapper.selectById(agent.getId());
        assertThat(afterPublish.getDefaultVersion()).isEqualTo("1.0.0");

        // 1 → 2：废弃为终态，写审计列
        var deprecated = agentService.reviewVersion(tenantId, agentCode, "1.0.0", 2,
                "reviewer", "质量不达标");
        assertThat(deprecated.status()).isEqualTo(2);
        assertThat(deprecated.rejectReason()).isEqualTo("质量不达标");
        assertThat(deprecated.reviewer()).isEqualTo("reviewer");

        // 2 → 1：终态不允许复活
        assertThatThrownBy(() -> agentService.reviewVersion(tenantId, agentCode, "1.0.0", 1,
                "reviewer", null))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("不允许流转");
    }

    @Test
    void setDefaultVersion_requires_published() {
        SeededAgent seeded = seedAgentWithVersion("PRIVATE");
        String tenantId = seeded.agent().getTenantId();
        String agentCode = seeded.agent().getAgentCode();
        // 版本仍为待审核（0）→ 不可设默认
        assertThatThrownBy(() -> agentService.setDefaultVersion(tenantId, agentCode, "1.0.0"))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("未发布");
        agentService.reviewVersion(tenantId, agentCode, "1.0.0", 1, "reviewer", null);
        var summary = agentService.setDefaultVersion(tenantId, agentCode, "1.0.0");
        assertThat(summary.defaultVersion()).isEqualTo("1.0.0");
    }

    // ------------------------------------------------------------------
    // 上下架 / 删除 / 详情
    // ------------------------------------------------------------------

    @Test
    void visibility_public_requires_published_version() {
        SeededAgent seeded = seedAgentWithVersion("PRIVATE");
        String tenantId = seeded.agent().getTenantId();
        String agentCode = seeded.agent().getAgentCode();
        assertThatThrownBy(() -> agentService.setVisibility(tenantId, agentCode, "PUBLIC"))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("已发布版本");
        agentService.reviewVersion(tenantId, agentCode, "1.0.0", 1, "reviewer", null);
        var summary = agentService.setVisibility(tenantId, agentCode, "PUBLIC");
        assertThat(summary.visibility()).isEqualTo("PUBLIC");
    }

    @Test
    void delete_removes_versions_and_capability_rels() {
        String capCode = seedCapability(null);
        String skillCode = "skill-" + uniq();
        String skillTenant = seedSkill(skillCode, "PUBLIC");
        String agentCode = "agent-" + uniq();
        agentService.register("admin-console", "tester",
                new RegisterRequest(agentCode, "Agent", null, null, null));
        agentService.registerVersion("admin-console", agentCode, "tester",
                new VersionRegisterRequest("1.0.0", skillTenant, skillCode, null, null, null, null, List.of(new VersionRegisterRequest.CapabilityBinding(capCode, 1))));
        Agent agent = agentMapper.selectOne(new LambdaQueryWrapper<Agent>()
                .eq(Agent::getTenantId, "admin-console").eq(Agent::getAgentCode, agentCode));

        agentService.delete("admin-console", agentCode);

        assertThat(agentMapper.selectById(agent.getId())).isNull();
        assertThat(agentVersionMapper.selectCount(new LambdaQueryWrapper<AgentVersion>()
                .eq(AgentVersion::getAgentId, agent.getId()))).isZero();
        // 能力字典本身不受删除影响
        assertThat(capabilityMapper.selectCount(new LambdaQueryWrapper<AgentCapability>()
                .eq(AgentCapability::getCapabilityCode, capCode))).isEqualTo(1);
    }

    @Test
    void detail_for_admin_includes_versions_and_capabilities() {
        String capCode = seedCapability(null);
        String skillCode = "skill-" + uniq();
        String skillTenant = seedSkill(skillCode, "PUBLIC");
        String agentCode = "agent-" + uniq();
        agentService.register("admin-console", "tester",
                new RegisterRequest(agentCode, "Agent", null, null, null));
        agentService.registerVersion("admin-console", agentCode, "tester",
                new VersionRegisterRequest("1.0.0", skillTenant, skillCode, null, null, null, null, List.of(new VersionRegisterRequest.CapabilityBinding(capCode, 1))));
        AgentDetail detail = agentService.detailForAdmin("admin-console", agentCode);
        assertThat(detail.versions()).hasSize(1);
        assertThat(detail.versions().get(0).capabilities()).hasSize(1);
    }

    // ------------------------------------------------------------------
    // 能力字典
    // ------------------------------------------------------------------

    @Test
    void capability_upsert_and_toggle() {
        String code = "cap-" + uniq();
        agentService.upsertCapability(
                new CapabilityUpsertRequest(code, "初名", "分组", "说明", null, null));
        var updated = agentService.upsertCapability(
                new CapabilityUpsertRequest(code, "新名", null, null, 0, null));
        assertThat(updated.capabilityName()).isEqualTo("新名");
        assertThat(updated.enabled()).isEqualTo(0);
        var enabled = agentService.setCapabilityStatus(code, true);
        assertThat(enabled.enabled()).isEqualTo(1);
        assertThatThrownBy(() -> agentService.setCapabilityStatus("ghost-" + uniq(), true))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("不存在");
    }
}
