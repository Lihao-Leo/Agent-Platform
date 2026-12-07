package com.skill.platform.gateway.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.JsonNode;
import com.skill.platform.gateway.dal.entity.Agent;
import com.skill.platform.gateway.dal.entity.AgentCapability;
import com.skill.platform.gateway.dal.entity.AgentCapabilityRel;
import com.skill.platform.gateway.dal.entity.AgentVersion;
import com.skill.platform.gateway.dal.entity.Skill;
import com.skill.platform.gateway.dal.mapper.AgentCapabilityMapper;
import com.skill.platform.gateway.dal.mapper.AgentCapabilityRelMapper;
import com.skill.platform.gateway.dal.mapper.AgentMapper;
import com.skill.platform.gateway.dal.mapper.AgentVersionMapper;
import com.skill.platform.gateway.dal.mapper.SkillMapper;
import com.skill.platform.gateway.service.AgentDtos.DirectoryDetail;
import com.skill.platform.gateway.service.AgentDtos.DirectoryItem;
import com.skill.platform.gateway.service.AgentDtos.DirectoryPage;
import com.skill.platform.gateway.service.AgentDtos.MatchItem;
import com.skill.platform.gateway.service.AgentDtos.MatchPage;
import com.skill.platform.gateway.service.AgentDtos.MatchRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Agent 目录与能力路由（V3.0 开放面）：目录检索（PUBLIC + 本租户）、详情、
 * 按能力打分路由（命中数 × weight，内存排序——V3.0 不引入 ES/向量检索）。
 * 打分查询经 {@link AgentCapabilityRelMapper#selectMatchCandidates}。
 */
@Service
@RequiredArgsConstructor
public class AgentDirectoryService {

    private static final int MATCH_CANDIDATE_LIMIT = 500;
    private static final int MAX_MATCH_TOP_K = 50;
    private static final int MAX_QUERY_CAPABILITIES = 20;

    private final AgentMapper agentMapper;
    private final AgentVersionMapper agentVersionMapper;
    private final AgentCapabilityMapper capabilityMapper;
    private final AgentCapabilityRelMapper capabilityRelMapper;
    private final SkillMapper skillMapper;

    /**
     * 目录列表（caller 视角：PUBLIC + 本租户，status=1 且已设默认版本）。
     * capability 过滤走打分查询（score>0 即含该能力），内存分页。
     */
    public DirectoryPage list(String tenantId, String capability, String keyword,
                              int pageNo, int pageSize) {
        int safePage = Math.max(pageNo, 1);
        int safeSize = Math.min(Math.max(pageSize, 1), 100);
        List<String> capabilityCodes = parseCapabilities(capability);
        if (capabilityCodes.isEmpty()) {
            LambdaQueryWrapper<Agent> wrapper = new LambdaQueryWrapper<Agent>()
                    .eq(Agent::getStatus, 1)
                    .isNotNull(Agent::getDefaultVersion)
                    .and(w -> w.eq(Agent::getVisibility, Agent.VISIBILITY_PUBLIC)
                            .or().eq(Agent::getTenantId, tenantId));
            if (keyword != null && !keyword.isBlank()) {
                String kw = keyword.trim();
                wrapper.and(w -> w.like(Agent::getName, kw)
                        .or().like(Agent::getAgentCode, kw)
                        .or().like(Agent::getDescription, kw));
            }
            wrapper.orderByDesc(Agent::getId);
            Page<Agent> page = agentMapper.selectPage(new Page<>(safePage, safeSize), wrapper);
            return new DirectoryPage(page.getTotal(), page.getCurrent(), page.getSize(),
                    page.getRecords().stream().map(a -> toItem(tenantId, a)).toList());
        }
        // 带能力过滤：打分检索 + 内存分页（score>0 = 默认版本含任一所选能力）
        List<Map<String, Object>> rows = capabilityRelMapper.selectMatchCandidates(
                tenantId, capabilityCodes, keyword, MATCH_CANDIDATE_LIMIT);
        List<Map<String, Object>> matched = rows.stream()
                .filter(r -> scoreOf(r) > 0)
                .toList();
        int total = matched.size();
        int from = Math.min((safePage - 1) * safeSize, total);
        int to = Math.min(from + safeSize, total);
        List<DirectoryItem> items = new ArrayList<>();
        for (Map<String, Object> row : matched.subList(from, to)) {
            Long agentId = requireLong(row, "agentId");
            if (agentId == null) {
                continue;
            }
            Agent agent = agentMapper.selectById(agentId);
            if (agent != null) {
                items.add(toItem(tenantId, agent));
            }
        }
        return new DirectoryPage(total, safePage, safeSize, items);
    }

    /** 目录详情：元数据 + 默认版本能力 + 绑定 Skill 的定价/调用契约摘要 */
    public DirectoryDetail detail(String tenantId, String agentCode) {
        Agent agent = agentMapper.selectOne(new LambdaQueryWrapper<Agent>()
                .eq(Agent::getTenantId, tenantId)
                .eq(Agent::getAgentCode, agentCode)
                .last("LIMIT 1"));
        if (agent == null) {
            agent = agentMapper.selectOne(new LambdaQueryWrapper<Agent>()
                    .eq(Agent::getAgentCode, agentCode)
                    .eq(Agent::getVisibility, Agent.VISIBILITY_PUBLIC)
                    .eq(Agent::getStatus, 1)
                    .last("LIMIT 1"));
        }
        if (agent == null || agent.getStatus() == null || agent.getStatus() != 1) {
            throw new com.skill.platform.gateway.common.BizException(
                    com.skill.platform.gateway.common.ErrorCode.RESOURCE_NOT_FOUND,
                    "Agent 不存在: " + agentCode);
        }
        DirectoryItem item = toItem(tenantId, agent);
        String bindSkillCode = null;
        JsonNode invocationSpec = null;
        JsonNode outputConfig = null;
        if (agent.getDefaultVersion() != null && !agent.getDefaultVersion().isBlank()) {
            AgentVersion version = agentVersionMapper.selectOne(new LambdaQueryWrapper<AgentVersion>()
                    .eq(AgentVersion::getAgentId, agent.getId())
                    .eq(AgentVersion::getVersion, agent.getDefaultVersion())
                    .last("LIMIT 1"));
            if (version != null) {
                bindSkillCode = version.getBindSkillCode();
                Skill bound = skillMapper.selectOne(new LambdaQueryWrapper<Skill>()
                        .eq(Skill::getTenantId, version.getBindSkillTenant())
                        .eq(Skill::getSkillCode, version.getBindSkillCode())
                        .last("LIMIT 1"));
                if (bound != null) {
                    // 绑定 Skill 的调用契约摘要（计费真相声明）
                    invocationSpec = JsonCodec.treeOrEmpty(bound.getInvocationSpec());
                    outputConfig = JsonCodec.treeOrEmpty(bound.getOutputConfig());
                }
            }
        }
        return new DirectoryDetail(item, JsonCodec.treeOrEmpty(agent.getCostTag()),
                bindSkillCode, invocationSpec, outputConfig);
    }

    /** 能力路由打分：requireCapabilities 命中数 × weight 降序；非空时仅返回 score>0 的候选 */
    public MatchPage match(String tenantId, MatchRequest request) {
        List<String> codes = parseCapabilities(
                request.requireCapabilities() == null ? null
                        : String.join(",", request.requireCapabilities()));
        String keyword = request.keyword();
        int topK = request.topK() == null ? 10 : Math.min(Math.max(request.topK(), 1), MAX_MATCH_TOP_K);
        List<Map<String, Object>> rows = capabilityRelMapper.selectMatchCandidates(
                tenantId, codes, keyword, MATCH_CANDIDATE_LIMIT);
        boolean requireMatch = !codes.isEmpty();
        Map<Long, Set<String>> matchedByVersion = matchedCapabilitiesByVersion(rows.isEmpty()
                ? List.of() : rows.stream()
                .map(r -> requireLong(r, "agentId")).filter(java.util.Objects::nonNull).toList(),
                codes);
        List<MatchItem> items = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            long score = scoreOf(row);
            if (requireMatch && score <= 0) {
                continue;
            }
            Long agentId = requireLong(row, "agentId");
            if (agentId == null) {
                continue;
            }
            Agent agent = agentMapper.selectById(agentId);
            if (agent == null) {
                continue;
            }
            Set<String> matched = matchedCapabilitiesForAgent(matchedByVersion, agent, codes);
            items.add(new MatchItem(agent.getAgentCode(), agent.getName(), agent.getDescription(),
                    agent.getDefaultVersion(), score, new ArrayList<>(matched),
                    JsonCodec.treeOrEmpty(agent.getSlaConfig())));
            if (items.size() >= topK) {
                break;
            }
        }
        return new MatchPage(items.size(), items);
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private long scoreOf(Map<String, Object> row) {
        Object score = valueOf(row, "score");
        if (score instanceof Number number) {
            return number.longValue();
        }
        if (score != null) {
            try {
                return Long.parseLong(String.valueOf(score));
            } catch (NumberFormatException ignore) {
                return 0;
            }
        }
        return 0;
    }

    /**
     * 打分投影取值（大小写不敏感）：H2 对未加引号别名的键为大写（AGENTID），
     * MySQL 按原样（agentId）——统一兼容。
     */
    private static Object valueOf(Map<String, Object> row, String key) {
        Object value = row.get(key);
        if (value == null) {
            value = row.get(key.toUpperCase());
        }
        if (value == null) {
            value = row.get(key.toLowerCase());
        }
        return value;
    }

    private static Long requireLong(Map<String, Object> row, String key) {
        Object value = valueOf(row, key);
        return value instanceof Number number ? number.longValue() : null;
    }

    /** 每个候选默认版本命中的能力编码集合（一条 IN 查询，避免逐行回表） */
    private Map<Long, Set<String>> matchedCapabilitiesByVersion(List<Long> agentIds,
                                                                List<String> codes) {
        if (agentIds.isEmpty() || codes.isEmpty()) {
            return Map.of();
        }
        List<AgentVersion> versions = agentVersionMapper.selectList(new LambdaQueryWrapper<AgentVersion>()
                .in(AgentVersion::getAgentId, agentIds)
                .eq(AgentVersion::getStatus, AgentVersion.STATUS_PUBLISHED));
        if (versions.isEmpty()) {
            return Map.of();
        }
        Map<Long, Long> versionIdToAgent = versions.stream()
                .collect(Collectors.toMap(AgentVersion::getId, AgentVersion::getAgentId,
                        (a, b) -> a));
        Map<String, AgentCapability> dictMap = capabilityMapper.selectList(
                        new LambdaQueryWrapper<AgentCapability>()
                                .in(AgentCapability::getCapabilityCode, codes))
                .stream()
                .collect(Collectors.toMap(AgentCapability::getCapabilityCode, Function.identity()));
        List<AgentCapabilityRel> rels = capabilityRelMapper.selectList(
                new LambdaQueryWrapper<AgentCapabilityRel>()
                        .in(AgentCapabilityRel::getAgentVersionId, versionIdToAgent.keySet())
                        .in(AgentCapabilityRel::getCapabilityCode, codes));
        return rels.stream()
                .collect(Collectors.groupingBy(
                        rel -> versionIdToAgent.getOrDefault(rel.getAgentVersionId(), -1L),
                        Collectors.mapping(rel -> {
                            var dict = dictMap.get(rel.getCapabilityCode());
                            return dict != null && dict.getCapabilityName() != null
                                    ? dict.getCapabilityName() : rel.getCapabilityCode();
                        }, Collectors.toCollection(LinkedHashSet::new))));
    }

    /** agent 默认版本命中的能力集（grouped map 直取；退化时按编码兜底） */
    private Set<String> matchedCapabilitiesForAgent(Map<Long, Set<String>> matchedByVersion,
                                                    Agent agent, List<String> codes) {
        Set<String> matched = matchedByVersion.get(agent.getId());
        if (matched != null && !matched.isEmpty()) {
            return matched;
        }
        return new LinkedHashSet<>(codes);
    }

    private List<String> parseCapabilities(String capability) {
        if (capability == null || capability.isBlank()) {
            return List.of();
        }
        return java.util.Arrays.stream(capability.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .limit(MAX_QUERY_CAPABILITIES)
                .distinct()
                .toList();
    }

    private DirectoryItem toItem(String tenantId, Agent agent) {
        List<String> capabilities = defaultVersionCapabilities(agent);
        Skill bound = boundSkillOf(agent);
        return new DirectoryItem(agent.getAgentCode(), agent.getName(), agent.getDescription(),
                agent.getIconUrl(), agent.getDefaultVersion(),
                JsonCodec.treeOrEmpty(agent.getSlaConfig()),
                capabilities,
                bound == null ? null : JsonCodec.treeOrEmpty(bound.getPricingConfig()),
                agent.getUpdatedAt() == null ? null : agent.getUpdatedAt().toString());
    }

    private List<String> defaultVersionCapabilities(Agent agent) {
        if (agent.getDefaultVersion() == null || agent.getDefaultVersion().isBlank()) {
            return List.of();
        }
        AgentVersion version = agentVersionMapper.selectOne(new LambdaQueryWrapper<AgentVersion>()
                .eq(AgentVersion::getAgentId, agent.getId())
                .eq(AgentVersion::getVersion, agent.getDefaultVersion())
                .last("LIMIT 1"));
        if (version == null) {
            return List.of();
        }
        return capabilityRelMapper.selectList(new LambdaQueryWrapper<AgentCapabilityRel>()
                        .eq(AgentCapabilityRel::getAgentVersionId, version.getId()))
                .stream().map(AgentCapabilityRel::getCapabilityCode).toList();
    }

    private Skill boundSkillOf(Agent agent) {
        if (agent.getDefaultVersion() == null || agent.getDefaultVersion().isBlank()) {
            return null;
        }
        AgentVersion version = agentVersionMapper.selectOne(new LambdaQueryWrapper<AgentVersion>()
                .eq(AgentVersion::getAgentId, agent.getId())
                .eq(AgentVersion::getVersion, agent.getDefaultVersion())
                .last("LIMIT 1"));
        if (version == null) {
            return null;
        }
        return skillMapper.selectOne(new LambdaQueryWrapper<Skill>()
                .eq(Skill::getTenantId, version.getBindSkillTenant())
                .eq(Skill::getSkillCode, version.getBindSkillCode())
                .last("LIMIT 1"));
    }
}
