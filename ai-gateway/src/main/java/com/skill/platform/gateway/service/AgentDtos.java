package com.skill.platform.gateway.service;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;

/**
 * Agent 目录层相关 DTO（V3.0，docs/ARCHITECTURE-AGENT-PLATFORM.md §2）。
 */
public final class AgentDtos {

    private AgentDtos() {
    }

    /** 目录/管理列表行 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AgentSummary(String tenantId, String agentCode, String name, String description,
                               String iconUrl, String visibility, String defaultVersion,
                               String slaConfig, String costTag, Integer status,
                               String createdBy, String createdAt) {
    }

    /** 管理面详情：元数据 + 版本列表（含审计列）+ 默认版本能力标签 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AgentDetail(AgentSummary agent, List<VersionView> versions,
                              List<CapabilityView> defaultVersionCapabilities) {
    }

    /** 版本视图（绑定运行体 + 审计列，对齐 SkillDetail.VersionView 语义；id 供工具授权引用） */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record VersionView(Long id, String version, String bindSkillTenant, String bindSkillCode,
                              String bindSkillVersion, String runtimeType, String config,
                              String changelog, Integer status, String createdBy, String reviewer,
                              String reviewedAt, String rejectReason, String createdAt,
                              List<CapabilityView> capabilities) {
    }

    /** 能力标签视图 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CapabilityView(String capabilityCode, String capabilityName,
                                 String groupName, String description, Integer enabled,
                                 Integer sortNo) {
    }

    /** 能力标签登记/更新入参 */
    public record CapabilityUpsertRequest(String capabilityCode, String capabilityName,
                                          String groupName, String description,
                                          Integer enabled, Integer sortNo) {
    }

    public record CapabilityPage(long total, List<CapabilityView> items) {
    }

    public record AgentPage(long total, long pageNo, long pageSize, List<AgentSummary> items) {
    }

    /** 登记 Agent 元数据入参 */
    public record RegisterRequest(String agentCode, String name, String description,
                                  String iconUrl, String visibility) {
    }

    /** 更新 Agent 元数据入参（null 字段不更新） */
    public record UpdateRequest(String name, String description, String iconUrl) {
    }

    /** 登记版本入参：SANDBOX=绑定 Skill 运行体；REMOTE_MCP=远程服务配置（Nacos 服务名/工具/直连地址） */
    public record VersionRegisterRequest(String version, String bindSkillTenant,
                                         String bindSkillCode, String bindSkillVersion,
                                         String runtimeType,
                                         String config, String changelog,
                                         List<CapabilityBinding> capabilities) {

        /** 能力标签绑定（weight 为路由打分权重） */
        public record CapabilityBinding(String capabilityCode, Integer weight) {
        }
    }

    /** 审核入参：status 1=通过发布 / 2=驳回废弃（附 reason） */
    public record ReviewRequest(Integer status, String reason) {
    }

    public record DefaultVersionRequest(String version) {
    }

    /** SLA / 成本标签更新入参（即时生效；合法 JSON 校验） */
    public record ConfigUpdateRequest(String slaConfig, String costTag) {
    }

    // ------------------------------------------------------------------
    // 开放面（AppKey HMAC）
    // ------------------------------------------------------------------

    /** 目录列表项：面向调用方的展示视图（含继承自绑定 Skill 的定价摘要） */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record DirectoryItem(String agentCode, String name, String description, String iconUrl,
                                String defaultVersion, JsonNode slaConfig,
                                List<String> capabilities, JsonNode pricingConfig,
                                String updatedAt) {
    }

    public record DirectoryPage(long total, long pageNo, long pageSize, List<DirectoryItem> items) {
    }

    /** 目录详情：含 SLA/成本标签/能力/绑定 Skill 的调用契约摘要 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record DirectoryDetail(DirectoryItem agent, JsonNode costTag,
                                  String bindSkillCode, JsonNode invocationSpec,
                                  JsonNode outputConfig) {
    }

    /** 能力路由请求：requireCapabilities 命中数 × weight 打分，keyword 名称加权 */
    public record MatchRequest(List<String> requireCapabilities, String keyword,
                               Integer topK) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record MatchItem(String agentCode, String name, String description,
                            String defaultVersion, long score, List<String> matchedCapabilities,
                            JsonNode slaConfig) {
    }

    public record MatchPage(long total, List<MatchItem> items) {
    }

    /** Agent 受理入参（开放面）：= ExecuteRequest 去掉 skillCode/version（五关全复用） */
    public record AgentExecuteRequest(Integer count, Boolean override, String clientRequestId,
                                      @jakarta.validation.Valid List<com.skill.platform.gateway.service.ExecuteDtos.MaterialInput> materials,
                                      String instructions, JsonNode context, String callbackUrl) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AgentExecuteResult(String taskId, String agentCode, String agentVersion,
                                     String resolvedSkillCode, String resolvedSkillVersion,
                                     Integer count, String status, boolean idempotentHit) {
    }
}
