package com.skill.platform.gateway;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.skill.platform.gateway.dal.entity.Agent;
import com.skill.platform.gateway.dal.entity.Skill;
import com.skill.platform.gateway.dal.entity.SkillVersion;
import com.skill.platform.gateway.dal.mapper.AgentMapper;
import com.skill.platform.gateway.dal.mapper.SkillMapper;
import com.skill.platform.gateway.dal.mapper.SkillVersionMapper;
import com.skill.platform.gateway.infra.ObjectStorage;
import com.skill.platform.gateway.service.AgentDtos.DirectoryDetail;
import com.skill.platform.gateway.service.AgentDtos.DirectoryPage;
import com.skill.platform.gateway.service.AgentDtos.MatchPage;
import com.skill.platform.gateway.service.AgentDtos.MatchRequest;
import com.skill.platform.gateway.service.AgentDtos.RegisterRequest;
import com.skill.platform.gateway.service.AgentDtos.VersionRegisterRequest;
import com.skill.platform.gateway.service.AgentDirectoryService;
import com.skill.platform.gateway.service.AgentService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Agent 目录与路由测试（V3.0）：租户边界 / capability / keyword 过滤 / 打分排序 / topK。
 */
@SpringBootTest
@ActiveProfiles("local")
class AgentDirectoryServiceTest {

    @Autowired
    private AgentDirectoryService directoryService;
    @Autowired
    private AgentService agentService;
    @Autowired
    private AgentMapper agentMapper;
    @Autowired
    private SkillMapper skillMapper;
    @Autowired
    private SkillVersionMapper skillVersionMapper;
    @Autowired
    private ObjectStorage objectStorage;

    private String uniq() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    /** 种子有已发布版本的 PUBLIC Skill（registerVersion 绑定校验要求真实存在），返回 (tenant, code) */
    private String seedSkill() {
        String tenantId = "dir-skill-" + uniq();
        String skillCode = "skill-" + uniq();
        Skill skill = new Skill();
        skill.setTenantId(tenantId);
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
        version.setOssKey("skill/%s/%s/1.0.0/skill.zip".formatted(tenantId, skillCode));
        version.setPackageSha256("c".repeat(64));
        version.setPackageSize(100L);
        version.setStatus(SkillVersion.STATUS_PUBLISHED);
        version.setUploadedBy("tester");
        skillVersionMapper.insert(version);
        objectStorage.put(version.getOssKey(), "zip-bytes".getBytes(), "application/zip");
        return tenantId + "/" + skillCode;
    }

    /** 种子已发布 PUBLIC Agent，绑定真实 Skill；capabilities 需先入字典 */
    private String seedPublishedAgent(String nameKeyword, List<String> capabilities) {
        String bindSkill = seedSkill();
        String[] parts = bindSkill.split("/");
        String tenantId = "dir-owner-" + uniq();
        String agentCode = "agent-" + (nameKeyword == null ? uniq() : nameKeyword + "-" + uniq());
        Agent agent = new Agent();
        agent.setTenantId(tenantId);
        agent.setAgentCode(agentCode);
        agent.setName("测试Agent " + (nameKeyword == null ? "" : nameKeyword));
        agent.setDescription("desc-" + agentCode);
        agent.setVisibility("PUBLIC");
        agent.setDefaultVersion("1.0.0");
        agent.setStatus(1);
        agent.setCreatedBy("tester");
        agentMapper.insert(agent);
        agentService.registerVersion(tenantId, agentCode, "tester",
                new VersionRegisterRequest("1.0.0", parts[0], parts[1], null, null, null, null, capabilities == null ? null
                        : capabilities.stream()
                        .map(c -> new VersionRegisterRequest.CapabilityBinding(c, 2))
                        .toList()));
        // 注册的版本为待审核（0），目录 JOIN 要求已发布（1）→ 审核发布
        agentService.reviewVersion(tenantId, agentCode, "1.0.0", 1, "reviewer", null);
        return agentCode;
    }

    @Test
    void directory_lists_public_agents_for_any_caller() {
        String agentCode = seedPublishedAgent(null, null);
        DirectoryPage page = directoryService.list("some-other-tenant", null, null, 1, 20);
        assertThat(page.items()).anyMatch(item -> item.agentCode().equals(agentCode));
    }

    @Test
    void directory_capability_filter_returns_only_matching() {
        String capA = "cap-" + uniq();
        String capB = "cap-" + uniq();
        seedCapabilityDict(capA);
        seedCapabilityDict(capB);
        String withCap = seedPublishedAgent(null, List.of(capA));
        String withoutCap = seedPublishedAgent(null, List.of(capB));

        DirectoryPage page = directoryService.list("any-tenant", capA, null, 1, 20);
        assertThat(page.items()).anyMatch(item -> item.agentCode().equals(withCap));
        assertThat(page.items()).noneMatch(item -> item.agentCode().equals(withoutCap));
    }

    private void seedCapabilityDict(String code) {
        agentService.upsertCapability(
                new com.skill.platform.gateway.service.AgentDtos.CapabilityUpsertRequest(
                        code, "能力-" + code, null, null, 1, 0));
    }

    @Test
    void directory_detail_includes_bound_skill_contract() {
        String agentCode = seedPublishedAgent(null, null);
        DirectoryDetail detail = directoryService.detail("any-tenant", agentCode);
        assertThat(detail.agent().agentCode()).isEqualTo(agentCode);
        assertThat(detail.bindSkillCode()).startsWith("skill-");
    }

    @Test
    void match_scores_by_capability_hits_ordered_desc() {
        String capA = "cap-" + uniq();
        String capB = "cap-" + uniq();
        String capC = "cap-" + uniq();
        seedCapabilityDict(capA);
        seedCapabilityDict(capB);
        seedCapabilityDict(capC);
        // 双能力命中 vs 单能力命中
        String doubleHit = seedPublishedAgent(null, List.of(capA, capB));
        String singleHit = seedPublishedAgent(null, List.of(capC));

        MatchPage page = directoryService.match("any-tenant",
                new MatchRequest(List.of(capA, capB, capC), null, 10));

        List<String> codes = page.items().stream().map(i -> i.agentCode()).toList();
        assertThat(codes).contains(doubleHit, singleHit);
        int doubleIdx = codes.indexOf(doubleHit);
        int singleIdx = codes.indexOf(singleHit);
        assertThat(doubleIdx).isLessThan(singleIdx);
        assertThat(page.items().get(doubleIdx).score())
                .isGreaterThan(page.items().get(singleIdx).score());
        // 命中能力列表非空
        assertThat(page.items().stream().filter(i -> i.agentCode().equals(doubleHit))
                .findFirst().orElseThrow().matchedCapabilities()).isNotEmpty();
    }

    @Test
    void match_with_keyword_only_returns_all_candidates() {
        String keyword = "kw" + uniq();
        String agentCode = seedPublishedAgent(keyword, null);
        MatchPage page = directoryService.match("any-tenant",
                new MatchRequest(null, keyword, 10));
        assertThat(page.items()).anyMatch(item -> item.agentCode().equals(agentCode));
    }

    @Test
    void match_requires_capability_hit_when_capabilities_given() {
        String capA = "cap-" + uniq();
        String capB = "cap-" + uniq();
        seedCapabilityDict(capA);
        seedCapabilityDict(capB);
        String withCap = seedPublishedAgent(null, List.of(capA));
        String withoutCap = seedPublishedAgent(null, List.of(capB));

        MatchPage page = directoryService.match("any-tenant",
                new MatchRequest(List.of(capA), null, 10));
        assertThat(page.items()).anyMatch(item -> item.agentCode().equals(withCap));
        assertThat(page.items()).noneMatch(item -> item.agentCode().equals(withoutCap));
    }

    @Test
    void match_topk_limits_results() {
        String cap = "cap-" + uniq();
        seedCapabilityDict(cap);
        for (int i = 0; i < 3; i++) {
            seedPublishedAgent(null, List.of(cap));
        }
        MatchPage page = directoryService.match("any-tenant",
                new MatchRequest(List.of(cap), null, 2));
        assertThat(page.items()).hasSize(2);
    }
}
