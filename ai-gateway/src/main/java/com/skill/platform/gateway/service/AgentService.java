package com.skill.platform.gateway.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.JsonNode;
import com.skill.platform.gateway.common.BizException;
import com.skill.platform.gateway.common.ErrorCode;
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
import com.skill.platform.gateway.service.AgentDtos.AgentPage;
import com.skill.platform.gateway.service.AgentDtos.AgentSummary;
import com.skill.platform.gateway.service.AgentDtos.CapabilityPage;
import com.skill.platform.gateway.service.AgentDtos.CapabilityUpsertRequest;
import com.skill.platform.gateway.service.AgentDtos.CapabilityView;
import com.skill.platform.gateway.service.AgentDtos.ConfigUpdateRequest;
import com.skill.platform.gateway.service.AgentDtos.RegisterRequest;
import com.skill.platform.gateway.service.AgentDtos.UpdateRequest;
import com.skill.platform.gateway.service.AgentDtos.VersionRegisterRequest;
import com.skill.platform.gateway.service.AgentDtos.VersionView;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Agent 生命周期管理（V3.0 Agent 目录层，docs/ARCHITECTURE-AGENT-PLATFORM.md §2）：
 * 登记 / 版本登记（绑定 Skill 运行体）/ 审核流转 / 上下架 / SLA 与成本标签 / 能力字典。
 * 状态机与审计列写法对齐 SkillService（版本不覆盖，废弃为终态）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentService {

    private static final Pattern VERSION_PATTERN = Pattern.compile("^\\d+\\.\\d+\\.\\d+(-[\\w.]+)?$");
    private static final int MAX_WEIGHT = 100;

    private final AgentMapper agentMapper;
    private final AgentVersionMapper agentVersionMapper;
    private final AgentCapabilityMapper capabilityMapper;
    private final AgentCapabilityRelMapper capabilityRelMapper;
    private final SkillMapper skillMapper;
    private final SkillVersionMapper skillVersionMapper;
    private final EvalGateChecker evalGateChecker;
    private final NacosAiSyncService nacosAiSync;

    // ------------------------------------------------------------------
    // 登记与元数据
    // ------------------------------------------------------------------

    public AgentSummary register(String tenantId, String operator, RegisterRequest request) {
        if (request.agentCode() == null || request.agentCode().isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "agentCode 不能为空");
        }
        if (request.name() == null || request.name().isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "name 不能为空");
        }
        if (agentMapper.selectCount(new LambdaQueryWrapper<Agent>()
                .eq(Agent::getTenantId, tenantId)
                .eq(Agent::getAgentCode, request.agentCode())) > 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "Agent 已存在: " + request.agentCode());
        }
        Agent agent = new Agent();
        agent.setTenantId(tenantId);
        agent.setAgentCode(request.agentCode());
        agent.setName(request.name());
        agent.setDescription(request.description());
        agent.setIconUrl(request.iconUrl());
        agent.setVisibility(request.visibility() == null || request.visibility().isBlank()
                ? Agent.VISIBILITY_PRIVATE : request.visibility());
        agent.setStatus(1);
        agent.setCreatedBy(operator);
        agentMapper.insert(agent);
        log.info("agent registered: tenant={}, agent={}, operator={}", tenantId, request.agentCode(),
                operator);
        nacosAiSync.syncAgent(agent);
        return toSummary(agent);
    }

    public AgentSummary update(String tenantId, String agentCode, UpdateRequest request) {
        Agent agent = mustGetAgent(tenantId, agentCode);
        if (request.name() != null && !request.name().isBlank()) {
            agent.setName(request.name());
        }
        if (request.description() != null) {
            agent.setDescription(request.description());
        }
        if (request.iconUrl() != null) {
            agent.setIconUrl(request.iconUrl());
        }
        agentMapper.updateById(agent);
        return toSummary(agent);
    }

    /** SLA / 成本标签更新（agent:publish；即时生效，合法 JSON 校验） */
    public AgentSummary updateConfig(String tenantId, String agentCode, ConfigUpdateRequest request) {
        Agent agent = mustGetAgent(tenantId, agentCode);
        if (request.slaConfig() != null) {
            if (!JsonCodec.isValidJson(request.slaConfig())) {
                throw new BizException(ErrorCode.PARAM_INVALID, "slaConfig 必须为合法 JSON");
            }
            agent.setSlaConfig(request.slaConfig());
        }
        if (request.costTag() != null) {
            if (!JsonCodec.isValidJson(request.costTag())) {
                throw new BizException(ErrorCode.PARAM_INVALID, "costTag 必须为合法 JSON");
            }
            agent.setCostTag(request.costTag());
        }
        agentMapper.updateById(agent);
        return toSummary(agent);
    }

    // ------------------------------------------------------------------
    // 版本：登记 / 审核 / 默认版本
    // ------------------------------------------------------------------

    /**
     * 登记版本（agent:register）：SANDBOX=绑定 Skill 运行体 + 能力标签；
     * REMOTE_MCP=远程 MCP 服务（Nacos 服务名或直连地址，config JSON 承载）。
     * 版本不覆盖（同 agent 下唯一）。
     */
    @Transactional
    public VersionView registerVersion(String tenantId, String agentCode, String operator,
                                       VersionRegisterRequest request) {
        Agent agent = mustGetAgent(tenantId, agentCode);
        if (request.version() == null || !VERSION_PATTERN.matcher(request.version()).matches()) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "version 需为语义化版本（如 1.0.0）");
        }
        String runtimeType = request.runtimeType() == null || request.runtimeType().isBlank()
                ? AgentVersion.RUNTIME_SANDBOX : request.runtimeType();
        if (!AgentVersion.RUNTIME_SANDBOX.equals(runtimeType)
                && !AgentVersion.RUNTIME_REMOTE_MCP.equals(runtimeType)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "runtimeType 仅支持 SANDBOX / REMOTE_MCP");
        }
        if (request.config() != null && !request.config().isBlank()
                && !JsonCodec.isValidJson(request.config())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "config 必须为合法 JSON");
        }
        JsonNode config = JsonCodec.treeOrEmpty(request.config());

        if (AgentVersion.RUNTIME_SANDBOX.equals(runtimeType)) {
            if (request.bindSkillTenant() == null || request.bindSkillTenant().isBlank()
                    || request.bindSkillCode() == null || request.bindSkillCode().isBlank()) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "SANDBOX 运行时必须绑定 Skill（bindSkillTenant/bindSkillCode）");
            }
        } else {
            // REMOTE_MCP：Nacos 服务名或直连地址二选一（本地/测试可用 endpointOverride）；
            // 托管部署（V3.8）可两者皆缺——服务名按约定自动补全（见下）
            boolean hasService = config.path("serviceName").asText(null) != null
                    && !config.path("serviceName").asText().isBlank();
            boolean hasOverride = config.path("endpointOverride").asText(null) != null
                    && !config.path("endpointOverride").asText().isBlank();
            JsonNode deploymentCfg = config.path("deployment");
            boolean managed = deploymentCfg.path("managed").asBoolean(false);
            if (!hasService && !hasOverride && !managed) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "REMOTE_MCP 运行时需在 config 配置 serviceName（Nacos 服务名）"
                                + "或 endpointOverride（直连地址）");
            }
            // 托管部署（V3.8）：平台代管 K8s 隔离运行——强制沙箱级标准
            if (managed) {
                String image = deploymentCfg.path("image").asText(null);
                if (image == null || image.isBlank()) {
                    throw new BizException(ErrorCode.PARAM_INVALID,
                            "托管部署（deployment.managed=true）必须声明 deployment.image"
                                    + "（业务自持镜像，平台按沙箱级标准生成隔离清单）");
                }
                if (hasOverride) {
                    throw new BizException(ErrorCode.PARAM_INVALID,
                            "托管部署强制走 Nacos serviceName 发现（平台隔离网络内直连地址不可达）"
                                    + "——请移除 endpointOverride");
                }
                // 服务名缺省补全：约定 mcp-agent-{agentCode}（登记即固化，清单与发现同源）
                if (!hasService) {
                    ((com.fasterxml.jackson.databind.node.ObjectNode) config)
                            .put("serviceName", "mcp-agent-" + agentCode);
                    request = new AgentDtos.VersionRegisterRequest(request.version(),
                            request.bindSkillTenant(), request.bindSkillCode(),
                            request.bindSkillVersion(), runtimeType,
                            JsonCodec.write(config), request.changelog(), request.capabilities());
                }
            }
        }
        if (agentVersionMapper.selectCount(new LambdaQueryWrapper<AgentVersion>()
                .eq(AgentVersion::getAgentId, agent.getId())
                .eq(AgentVersion::getVersion, request.version())) > 0) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "Agent 版本已存在（版本不覆盖，请递增版本号）: " + request.version());
        }
        if (AgentVersion.RUNTIME_SANDBOX.equals(runtimeType)) {
            validateSandboxBinding(tenantId, request);
        }

        List<AgentDtos.VersionRegisterRequest.CapabilityBinding> capabilities =
                request.capabilities() == null ? List.of() : request.capabilities();
        validateCapabilities(capabilities);

        AgentVersion version = new AgentVersion();
        version.setAgentId(agent.getId());
        version.setVersion(request.version());
        version.setRuntimeType(runtimeType);
        if (AgentVersion.RUNTIME_SANDBOX.equals(runtimeType)) {
            version.setBindSkillTenant(request.bindSkillTenant());
            version.setBindSkillCode(request.bindSkillCode());
            version.setBindSkillVersion(request.bindSkillVersion());
        }
        version.setConfig(request.config());
        version.setChangelog(request.changelog());
        version.setStatus(AgentVersion.STATUS_UPLOADED);
        version.setCreatedBy(operator);
        agentVersionMapper.insert(version);

        saveCapabilityRels(version.getId(), capabilities);
        log.info("agent version registered: tenant={}, agent={}, version={}, runtime={}, operator={}",
                tenantId, agentCode, request.version(), runtimeType, operator);
        return toVersionView(version, capabilityViewsOf(version.getId()));
    }

    /** SANDBOX 绑定校验：Skill 存在且有已发布版本；跨租户绑定要求 PUBLIC；显式版本须已发布 */
    private void validateSandboxBinding(String tenantId, VersionRegisterRequest request) {
        Skill bound = skillMapper.selectOne(new LambdaQueryWrapper<Skill>()
                .eq(Skill::getTenantId, request.bindSkillTenant())
                .eq(Skill::getSkillCode, request.bindSkillCode())
                .last("LIMIT 1"));
        if (bound == null) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "绑定的 Skill 不存在: " + request.bindSkillTenant() + "/" + request.bindSkillCode());
        }
        boolean crossTenant = !bound.getTenantId().equals(tenantId);
        if (crossTenant && !Agent.VISIBILITY_PUBLIC.equals(bound.getVisibility())) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "跨租户绑定的 Skill 必须为 PUBLIC: " + request.bindSkillCode());
        }
        Long published = skillVersionMapper.selectCount(new LambdaQueryWrapper<SkillVersion>()
                .eq(SkillVersion::getSkillId, bound.getId())
                .eq(SkillVersion::getStatus, SkillVersion.STATUS_PUBLISHED));
        if (published == null || published == 0) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "绑定的 Skill 无已发布版本，不可绑定: " + request.bindSkillCode());
        }
        if (request.bindSkillVersion() != null && !request.bindSkillVersion().isBlank()) {
            Long hit = skillVersionMapper.selectCount(new LambdaQueryWrapper<SkillVersion>()
                    .eq(SkillVersion::getSkillId, bound.getId())
                    .eq(SkillVersion::getVersion, request.bindSkillVersion())
                    .eq(SkillVersion::getStatus, SkillVersion.STATUS_PUBLISHED));
            if (hit == null || hit == 0) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "绑定的 Skill 版本不存在或未发布: " + request.bindSkillCode()
                                + "@" + request.bindSkillVersion());
            }
        }
    }

    /**
     * 版本审核流转（agent:review）：0=待审核 →1 发布 / →2 驳回废弃；1→2 下架废弃。
     * 废弃为终态（对齐 skill_version 状态机）。发布时默认版本为空则自动置为该版本。
     */
    public VersionView reviewVersion(String tenantId, String agentCode, String version,
                                     int targetStatus, String reviewer, String rejectReason) {
        Agent agent = mustGetAgent(tenantId, agentCode);
        AgentVersion agentVersion = mustGetVersion(agent.getId(), version);
        if (targetStatus != AgentVersion.STATUS_PUBLISHED
                && targetStatus != AgentVersion.STATUS_DEPRECATED) {
            throw new BizException(ErrorCode.PARAM_INVALID, "目标状态仅支持 1=发布 / 2=驳回废弃");
        }
        int current = agentVersion.getStatus();
        boolean allowed = (current == AgentVersion.STATUS_UPLOADED)
                || (current == AgentVersion.STATUS_PUBLISHED
                && targetStatus == AgentVersion.STATUS_DEPRECATED);
        if (!allowed) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "状态不允许流转: " + current + " → " + targetStatus + "（废弃为终态）");
        }
        agentVersion.setStatus(targetStatus);
        agentVersion.setReviewer(reviewer);
        agentVersion.setReviewedAt(java.time.LocalDateTime.now());
        if (targetStatus == AgentVersion.STATUS_DEPRECATED && rejectReason != null
                && !rejectReason.isBlank()) {
            agentVersion.setRejectReason(rejectReason);
        }
        agentVersionMapper.updateById(agentVersion);
        if (targetStatus == AgentVersion.STATUS_PUBLISHED
                && (agent.getDefaultVersion() == null || agent.getDefaultVersion().isBlank())) {
            agent.setDefaultVersion(version);
            agentMapper.updateById(agent);
        }
        log.info("agent version reviewed: tenant={}, agent={}, version={}, {} -> {}, reviewer={}",
                tenantId, agentCode, version, current, targetStatus, reviewer);
        return toVersionView(agentVersion, capabilityViewsOf(agentVersion.getId()));
    }

    /** 默认版本切换 / 秒级回滚（agent:review；目标版本须已发布） */
    public AgentSummary setDefaultVersion(String tenantId, String agentCode, String version) {
        Agent agent = mustGetAgent(tenantId, agentCode);
        AgentVersion target = mustGetVersion(agent.getId(), version);
        if (target.getStatus() != AgentVersion.STATUS_PUBLISHED) {
            throw new BizException(ErrorCode.PARAM_INVALID, "版本不存在或未发布: " + version);
        }
        // 评测发布门禁：目标版本成为「生效版本」前须最新评测达标（gate_enabled 评测集）
        List<String> violations = evalGateChecker.check(agentCode, version);
        if (!violations.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "评测门禁未通过: " + String.join("；", violations));
        }
        agent.setDefaultVersion(version);
        agentMapper.updateById(agent);
        return toSummary(agent);
    }

    // ------------------------------------------------------------------
    // 上下架 / 删除
    // ------------------------------------------------------------------

    /** 上架 PUBLIC 需有已发布版本（对齐 SkillService.setVisibility） */
    public AgentSummary setVisibility(String tenantId, String agentCode, String visibility) {
        if (!Agent.VISIBILITY_PUBLIC.equals(visibility)
                && !Agent.VISIBILITY_PRIVATE.equals(visibility)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "visibility 仅支持 PUBLIC / PRIVATE");
        }
        Agent agent = mustGetAgent(tenantId, agentCode);
        if (Agent.VISIBILITY_PUBLIC.equals(visibility)) {
            Long published = agentVersionMapper.selectCount(new LambdaQueryWrapper<AgentVersion>()
                    .eq(AgentVersion::getAgentId, agent.getId())
                    .eq(AgentVersion::getStatus, AgentVersion.STATUS_PUBLISHED));
            if (published == null || published == 0) {
                throw new BizException(ErrorCode.PARAM_INVALID, "上架 PUBLIC 需先有已发布版本");
            }
            // 评测门禁：上架公开目录（可被调用）前校验默认版本
            if (agent.getDefaultVersion() != null && !agent.getDefaultVersion().isBlank()) {
                List<String> violations = evalGateChecker.check(agentCode, agent.getDefaultVersion());
                if (!violations.isEmpty()) {
                    throw new BizException(ErrorCode.PARAM_INVALID,
                            "评测门禁未通过: " + String.join("；", violations));
                }
            }
        }
        agent.setVisibility(visibility);
        agentMapper.updateById(agent);
        return toSummary(agent);
    }


    /**
     * 删除 Agent 版本（agent:register）：仅待审核或废弃版本可删；
     * 已发布或默认版本不可删（需先废弃或切默认版本）。
     */
    public void deleteVersion(String tenantId, String agentCode, String version) {
        Agent agent = mustGetAgent(tenantId, agentCode);
        AgentVersion agentVersion = mustGetVersion(agent.getId(), version);
        if (agentVersion.getStatus() == AgentVersion.STATUS_PUBLISHED) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "已发布版本不可删除（请先废弃）: " + version);
        }
        if (version.equals(agent.getDefaultVersion())) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "默认版本不可删除: " + version);
        }
        capabilityRelMapper.delete(new LambdaQueryWrapper<AgentCapabilityRel>()
                .eq(AgentCapabilityRel::getAgentVersionId, agentVersion.getId()));
        agentVersionMapper.deleteById(agentVersion.getId());
        log.info("agent version deleted: tenant={}, agent={}, version={}", tenantId, agentCode, version);
    }

    /**
     * 删除 Agent（agent:delete）：硬删元数据/版本/能力关联；历史执行记录的
     * agent_code/agent_version 快照保留审计（重试解析退化为直连，版本已钉死仍可复现）。
     */
    @Transactional
    public void delete(String tenantId, String agentCode) {
        Agent agent = mustGetAgent(tenantId, agentCode);
        List<AgentVersion> versions = agentVersionMapper.selectList(
                new LambdaQueryWrapper<AgentVersion>().eq(AgentVersion::getAgentId, agent.getId()));
        for (AgentVersion version : versions) {
            capabilityRelMapper.delete(new LambdaQueryWrapper<AgentCapabilityRel>()
                    .eq(AgentCapabilityRel::getAgentVersionId, version.getId()));
        }
        agentVersionMapper.delete(new LambdaQueryWrapper<AgentVersion>()
                .eq(AgentVersion::getAgentId, agent.getId()));
        agentMapper.deleteById(agent.getId());
        log.info("agent deleted: tenant={}, agent={}, versions={}", tenantId, agentCode,
                versions.size());
        nacosAiSync.delete("agent:" + tenantId + ":" + agentCode);
    }

    // ------------------------------------------------------------------
    // 查询（管理面）
    // ------------------------------------------------------------------

    public AgentPage listForAdmin(String tenantId, String agentCode, String visibility,
                                  Integer status, int pageNo, int pageSize) {
        LambdaQueryWrapper<Agent> wrapper = new LambdaQueryWrapper<>();
        if (tenantId != null && !tenantId.isBlank()) {
            wrapper.eq(Agent::getTenantId, tenantId);
        }
        if (agentCode != null && !agentCode.isBlank()) {
            wrapper.like(Agent::getAgentCode, agentCode.trim());
        }
        if (visibility != null && !visibility.isBlank()) {
            wrapper.eq(Agent::getVisibility, visibility);
        }
        if (status != null) {
            wrapper.eq(Agent::getStatus, status);
        }
        wrapper.orderByDesc(Agent::getId);
        Page<Agent> page = agentMapper.selectPage(new Page<>(Math.max(pageNo, 1), clampSize(pageSize)),
                wrapper);
        return new AgentPage(page.getTotal(), page.getCurrent(), page.getSize(),
                page.getRecords().stream().map(AgentService::toSummary).toList());
    }

    public AgentDetail detailForAdmin(String tenantId, String agentCode) {
        Agent agent = mustGetAgent(tenantId, agentCode);
        List<AgentVersion> versions = agentVersionMapper.selectList(
                new LambdaQueryWrapper<AgentVersion>()
                        .eq(AgentVersion::getAgentId, agent.getId())
                        .orderByDesc(AgentVersion::getId));
        List<VersionView> versionViews = versions.stream()
                .map(v -> toVersionView(v, capabilityViewsOf(v.getId())))
                .toList();
        List<CapabilityView> defaultCapabilities = agent.getDefaultVersion() == null ? List.of()
                : capabilityViewsOf(mustGetVersion(agent.getId(), agent.getDefaultVersion()).getId());
        return new AgentDetail(toSummary(agent), versionViews, defaultCapabilities);
    }

    // ------------------------------------------------------------------
    // 能力标签字典
    // ------------------------------------------------------------------

    public CapabilityView upsertCapability(CapabilityUpsertRequest request) {
        if (request.capabilityCode() == null || request.capabilityCode().isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "capabilityCode 不能为空");
        }
        if (request.capabilityName() == null || request.capabilityName().isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "capabilityName 不能为空");
        }
        AgentCapability capability = capabilityMapper.selectOne(new LambdaQueryWrapper<AgentCapability>()
                .eq(AgentCapability::getCapabilityCode, request.capabilityCode())
                .last("LIMIT 1"));
        if (capability == null) {
            capability = new AgentCapability();
            capability.setCapabilityCode(request.capabilityCode());
            capability.setCapabilityName(request.capabilityName());
            capability.setGroupName(request.groupName());
            capability.setDescription(request.description());
            capability.setEnabled(request.enabled() == null ? 1 : request.enabled());
            capability.setSortNo(request.sortNo() == null ? 0 : request.sortNo());
            capabilityMapper.insert(capability);
        } else {
            if (request.capabilityName() != null) {
                capability.setCapabilityName(request.capabilityName());
            }
            if (request.groupName() != null) {
                capability.setGroupName(request.groupName());
            }
            if (request.description() != null) {
                capability.setDescription(request.description());
            }
            if (request.enabled() != null) {
                capability.setEnabled(request.enabled());
            }
            if (request.sortNo() != null) {
                capability.setSortNo(request.sortNo());
            }
            capabilityMapper.updateById(capability);
        }
        return toCapabilityView(capability);
    }

    public CapabilityPage listCapabilities(String keyword, Boolean enabledOnly) {
        LambdaQueryWrapper<AgentCapability> wrapper = new LambdaQueryWrapper<>();
        if (keyword != null && !keyword.isBlank()) {
            wrapper.like(AgentCapability::getCapabilityCode, keyword.trim());
        }
        if (Boolean.TRUE.equals(enabledOnly)) {
            wrapper.eq(AgentCapability::getEnabled, 1);
        }
        wrapper.orderByAsc(AgentCapability::getSortNo).orderByAsc(AgentCapability::getId);
        List<AgentCapability> rows = capabilityMapper.selectList(wrapper);
        return new CapabilityPage(rows.size(), rows.stream().map(AgentService::toCapabilityView).toList());
    }

    /** 按编码启停（管理面 agent:publish；编码全局唯一） */
    public CapabilityView setCapabilityStatus(String capabilityCode, boolean enabled) {
        AgentCapability capability = capabilityMapper.selectOne(
                new LambdaQueryWrapper<AgentCapability>()
                        .eq(AgentCapability::getCapabilityCode, capabilityCode)
                        .last("LIMIT 1"));
        if (capability == null) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "能力标签不存在: " + capabilityCode);
        }
        capability.setEnabled(enabled ? 1 : 0);
        capabilityMapper.updateById(capability);
        return toCapabilityView(capability);
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    /** Agent 解析（本租户优先 → PUBLIC 回退；对齐 ExecuteService.resolveSkill 语义） */
    public Agent resolveForCaller(String tenantId, String agentCode) {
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
        if (agent == null) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "Agent 不存在: " + agentCode);
        }
        return agent;
    }

    /** 默认版本解析与受理校验：default_version 已设置、版本已发布；返回受理上下文（含运行时） */
    public ExecuteService.AgentExecContext resolveExecContext(Agent agent) {
        if (agent.getStatus() == null || agent.getStatus() != 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "Agent 已停用: " + agent.getAgentCode());
        }
        String version = agent.getDefaultVersion();
        if (version == null || version.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "Agent 未设置默认版本，不可执行: " + agent.getAgentCode());
        }
        AgentVersion agentVersion = mustGetVersion(agent.getId(), version);
        if (agentVersion.getStatus() != AgentVersion.STATUS_PUBLISHED) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "Agent 默认版本未发布: " + agent.getAgentCode() + "@" + version);
        }
        return new ExecuteService.AgentExecContext(agent.getId(), agent.getAgentCode(), version,
                agentVersion.getRuntimeType() == null ? AgentVersion.RUNTIME_SANDBOX
                        : agentVersion.getRuntimeType(),
                agentVersion.getConfig(),
                agentVersion.getBindSkillTenant(), agentVersion.getBindSkillCode(),
                agentVersion.getBindSkillVersion());
    }

    private Agent mustGetAgent(String tenantId, String agentCode) {
        Agent agent = agentMapper.selectOne(new LambdaQueryWrapper<Agent>()
                .eq(Agent::getTenantId, tenantId)
                .eq(Agent::getAgentCode, agentCode)
                .last("LIMIT 1"));
        if (agent == null) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "Agent 不存在: " + agentCode);
        }
        return agent;
    }

    private AgentVersion mustGetVersion(Long agentId, String version) {
        AgentVersion agentVersion = agentVersionMapper.selectOne(new LambdaQueryWrapper<AgentVersion>()
                .eq(AgentVersion::getAgentId, agentId)
                .eq(AgentVersion::getVersion, version)
                .last("LIMIT 1"));
        if (agentVersion == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "Agent 版本不存在: " + version);
        }
        return agentVersion;
    }

    private void validateCapabilities(List<AgentDtos.VersionRegisterRequest.CapabilityBinding> bindings) {
        if (bindings.isEmpty()) {
            return;
        }
        if (bindings.size() > 50) {
            throw new BizException(ErrorCode.PARAM_INVALID, "能力标签数量超过 50 上限");
        }
        Set<String> codes = new HashSet<>();
        for (AgentDtos.VersionRegisterRequest.CapabilityBinding binding : bindings) {
            if (binding.capabilityCode() == null || binding.capabilityCode().isBlank()) {
                throw new BizException(ErrorCode.PARAM_INVALID, "capabilities[].capabilityCode 不能为空");
            }
            if (!codes.add(binding.capabilityCode())) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "能力标签重复: " + binding.capabilityCode());
            }
            if (binding.weight() != null && (binding.weight() < 1 || binding.weight() > MAX_WEIGHT)) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "capabilities[].weight 需在 1~" + MAX_WEIGHT + ": " + binding.capabilityCode());
            }
        }
        List<AgentCapability> dicts = capabilityMapper.selectList(new LambdaQueryWrapper<AgentCapability>()
                .in(AgentCapability::getCapabilityCode, codes));
        Map<String, AgentCapability> dictMap = dicts.stream()
                .collect(Collectors.toMap(AgentCapability::getCapabilityCode, Function.identity()));
        for (String code : codes) {
            AgentCapability dict = dictMap.get(code);
            if (dict == null || dict.getEnabled() == null || dict.getEnabled() != 1) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "能力标签不存在或已停用: " + code);
            }
        }
    }

    private void saveCapabilityRels(Long agentVersionId,
                                    List<AgentDtos.VersionRegisterRequest.CapabilityBinding> bindings) {
        capabilityRelMapper.delete(new LambdaQueryWrapper<AgentCapabilityRel>()
                .eq(AgentCapabilityRel::getAgentVersionId, agentVersionId));
        for (AgentDtos.VersionRegisterRequest.CapabilityBinding binding : bindings) {
            AgentCapabilityRel rel = new AgentCapabilityRel();
            rel.setAgentVersionId(agentVersionId);
            rel.setCapabilityCode(binding.capabilityCode());
            rel.setWeight(binding.weight() == null ? 1 : binding.weight());
            capabilityRelMapper.insert(rel);
        }
    }

    private List<CapabilityView> capabilityViewsOf(Long agentVersionId) {
        List<AgentCapabilityRel> rels = capabilityRelMapper.selectList(
                new LambdaQueryWrapper<AgentCapabilityRel>()
                        .eq(AgentCapabilityRel::getAgentVersionId, agentVersionId));
        if (rels.isEmpty()) {
            return List.of();
        }
        Map<String, AgentCapability> dictMap = capabilityMapper.selectList(
                        new LambdaQueryWrapper<AgentCapability>()
                                .in(AgentCapability::getCapabilityCode,
                                        rels.stream().map(AgentCapabilityRel::getCapabilityCode).toList()))
                .stream()
                .collect(Collectors.toMap(AgentCapability::getCapabilityCode, Function.identity()));
        List<CapabilityView> views = new ArrayList<>();
        for (AgentCapabilityRel rel : rels) {
            AgentCapability dict = dictMap.get(rel.getCapabilityCode());
            views.add(new CapabilityView(rel.getCapabilityCode(),
                    dict == null ? rel.getCapabilityCode() : dict.getCapabilityName(),
                    dict == null ? null : dict.getGroupName(),
                    dict == null ? null : dict.getDescription(),
                    dict == null ? null : dict.getEnabled(),
                    dict == null ? null : dict.getSortNo()));
        }
        return views;
    }

    private VersionView toVersionView(AgentVersion version, List<CapabilityView> capabilities) {
        return new VersionView(version.getId(), version.getVersion(), version.getBindSkillTenant(),
                version.getBindSkillCode(), version.getBindSkillVersion(),
                version.getRuntimeType(), version.getConfig(),
                version.getChangelog(), version.getStatus(), version.getCreatedBy(),
                version.getReviewer(),
                version.getReviewedAt() == null ? null : version.getReviewedAt().toString(),
                version.getRejectReason(),
                version.getCreatedAt() == null ? null : version.getCreatedAt().toString(),
                capabilities);
    }

    private static AgentSummary toSummary(Agent agent) {
        return new AgentSummary(agent.getTenantId(), agent.getAgentCode(), agent.getName(),
                agent.getDescription(), agent.getIconUrl(), agent.getVisibility(),
                agent.getDefaultVersion(), agent.getSlaConfig(), agent.getCostTag(),
                agent.getStatus(), agent.getCreatedBy(),
                agent.getCreatedAt() == null ? null : agent.getCreatedAt().toString());
    }

    private static CapabilityView toCapabilityView(AgentCapability capability) {
        return new CapabilityView(capability.getCapabilityCode(), capability.getCapabilityName(),
                capability.getGroupName(), capability.getDescription(), capability.getEnabled(),
                capability.getSortNo());
    }

    private static int clampSize(int pageSize) {
        return Math.min(Math.max(pageSize, 1), 100);
    }
}
