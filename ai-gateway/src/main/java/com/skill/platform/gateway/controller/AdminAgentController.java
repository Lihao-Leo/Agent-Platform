package com.skill.platform.gateway.controller;

import com.skill.platform.gateway.common.ApiResponse;
import com.skill.platform.gateway.security.AdminContext;
import com.skill.platform.gateway.security.Permissions;
import com.skill.platform.gateway.security.RequirePermission;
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
import com.skill.platform.gateway.service.AgentService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * Agent 管理面（V3.0）：运营代管 Agent 登记上架，按权限点分权——
 * 登记（agent:register）/ 审核（agent:review）/ 上下架（agent:publish）/ 删除（agent:delete）。
 */
@RestController
@RequestMapping("/api/v1/admin/agents")
@RequiredArgsConstructor
public class AdminAgentController {

    private final AgentService agentService;
    private final com.skill.platform.gateway.service.AgentChatService agentChatService;
    private final com.skill.platform.gateway.service.AgentQuotaService agentQuotaService;
    private final com.skill.platform.gateway.remote.RemoteAgentDeployService remoteAgentDeployService;

    /** 会话观测列表（agent:read；全平台维度）。 */
    @GetMapping("/sessions")
    @RequirePermission(Permissions.AGENT_READ)
    public ApiResponse<List<com.skill.platform.gateway.service.AgentChatService.SessionView>>
            sessions(
            @RequestParam(required = false) String agentCode,
            @RequestParam(required = false) String tenantId,
            @RequestParam(defaultValue = "1") int pageNo,
            @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResponse.ok(agentChatService.listForAdmin(agentCode, tenantId, pageNo, pageSize));
    }

    /** 会话消息（agent:read）。 */
    @GetMapping("/sessions/{sessionId}/messages")
    @RequirePermission(Permissions.AGENT_READ)
    public ApiResponse<List<com.skill.platform.gateway.service.AgentChatService.MessageView>>
            sessionMessages(@PathVariable String sessionId) {
        return ApiResponse.ok(agentChatService.messagesForAdmin(sessionId));
    }

    /** 跨租户 Agent 列表（agent:read）。 */
    @GetMapping
    @RequirePermission(Permissions.AGENT_READ)
    public ApiResponse<AgentPage> list(
            @RequestParam(required = false) String tenantId,
            @RequestParam(required = false) String agentCode,
            @RequestParam(required = false) String visibility,
            @RequestParam(required = false) Integer status,
            @RequestParam(defaultValue = "1") int pageNo,
            @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResponse.ok(agentService.listForAdmin(tenantId, agentCode, visibility, status,
                pageNo, pageSize));
    }

    /** Agent 详情（版本列表含审计字段与能力标签，agent:read）。 */
    @GetMapping("/{tenantId}/{agentCode}")
    @RequirePermission(Permissions.AGENT_READ)
    public ApiResponse<AgentDetail> detail(@PathVariable String tenantId,
                                           @PathVariable String agentCode) {
        return ApiResponse.ok(agentService.detailForAdmin(tenantId, agentCode));
    }

    /**
     * 托管部署清单（V3.8，agent:read）：REMOTE_MCP Agent 的 K8s 沙箱级隔离清单
     * （Namespace/Deployment/Service/NetworkPolicy/ResourceQuota，加固与沙箱 Job 同级）。
     * 查看动作经管理面审计拦截器留痕；运维 kubectl apply 或接 GitOps。
     */
    @GetMapping("/{tenantId}/{agentCode}/versions/{version}/deployment-manifest")
    @RequirePermission(Permissions.AGENT_READ)
    public ApiResponse<Map<String, String>> deploymentManifest(
            @PathVariable String tenantId,
            @PathVariable String agentCode,
            @PathVariable String version) {
        String yaml = remoteAgentDeployService.manifest(tenantId, agentCode, version);
        return ApiResponse.ok(Map.of("yaml", yaml));
    }

    /** 登记 Agent 元数据（agent:register；operator=admin username）。 */
    @PostMapping("/{tenantId}")
    @RequirePermission(Permissions.AGENT_REGISTER)
    public ApiResponse<AgentSummary> register(
            @RequestAttribute(AdminContext.ATTR_ADMIN) AdminContext admin,
            @PathVariable String tenantId,
            @RequestBody RegisterRequest request) {
        return ApiResponse.ok(agentService.register(tenantId, admin.username(), request));
    }

    /** 更新 Agent 元数据（agent:register）。 */
    @PutMapping("/{tenantId}/{agentCode}")
    @RequirePermission(Permissions.AGENT_REGISTER)
    public ApiResponse<AgentSummary> update(@PathVariable String tenantId,
                                            @PathVariable String agentCode,
                                            @RequestBody UpdateRequest request) {
        return ApiResponse.ok(agentService.update(tenantId, agentCode, request));
    }

    /** 删除 Agent 版本（仅待审核/废弃版本可删）。 */
    @DeleteMapping("/{tenantId}/{agentCode}/versions/{version}")
    @RequirePermission(Permissions.AGENT_REGISTER)
    public ApiResponse<Void> deleteVersion(
            @PathVariable String tenantId,
            @PathVariable String agentCode,
            @PathVariable String version) {
        agentService.deleteVersion(tenantId, agentCode, version);
        return ApiResponse.ok(null);
    }

    /** 登记版本：绑定 Skill 运行体 + 能力标签（agent:register）。 */
    @PostMapping("/{tenantId}/{agentCode}/versions")
    @RequirePermission(Permissions.AGENT_REGISTER)
    public ApiResponse<VersionView> registerVersion(
            @RequestAttribute(AdminContext.ATTR_ADMIN) AdminContext admin,
            @PathVariable String tenantId,
            @PathVariable String agentCode,
            @RequestBody VersionRegisterRequest request) {
        return ApiResponse.ok(agentService.registerVersion(tenantId, agentCode, admin.username(),
                request));
    }

    /** 审核版本（agent:review）：1=通过发布 / 2=驳回废弃（附原因）。 */
    @PutMapping("/{tenantId}/{agentCode}/versions/{version}/status")
    @RequirePermission(Permissions.AGENT_REVIEW)
    public ApiResponse<VersionView> review(
            @RequestAttribute(AdminContext.ATTR_ADMIN) AdminContext admin,
            @PathVariable String tenantId,
            @PathVariable String agentCode,
            @PathVariable String version,
            @RequestBody ReviewRequest request) {
        return ApiResponse.ok(agentService.reviewVersion(tenantId, agentCode, version,
                request.status(), admin.username(), request.reason()));
    }

    /** 默认版本切换 / 秒级回滚（agent:review；目标版本须已发布）。 */
    @PutMapping("/{tenantId}/{agentCode}/default-version")
    @RequirePermission(Permissions.AGENT_REVIEW)
    public ApiResponse<AgentSummary> setDefaultVersion(
            @PathVariable String tenantId,
            @PathVariable String agentCode,
            @RequestBody Map<String, String> request) {
        return ApiResponse.ok(agentService.setDefaultVersion(tenantId, agentCode,
                request.get("version")));
    }

    /** 上架/下架（agent:publish）：PUBLIC / PRIVATE。 */
    @PutMapping("/{tenantId}/{agentCode}/visibility")
    @RequirePermission(Permissions.AGENT_PUBLISH)
    public ApiResponse<AgentSummary> setVisibility(
            @PathVariable String tenantId,
            @PathVariable String agentCode,
            @RequestBody Map<String, String> request) {
        return ApiResponse.ok(agentService.setVisibility(tenantId, agentCode,
                request.get("visibility")));
    }

    /** SLA / 成本标签更新（agent:publish；即时生效）。 */
    @PutMapping("/{tenantId}/{agentCode}/config")
    @RequirePermission(Permissions.AGENT_PUBLISH)
    public ApiResponse<AgentSummary> updateConfig(
            @PathVariable String tenantId,
            @PathVariable String agentCode,
            @RequestBody ConfigUpdateRequest request) {
        return ApiResponse.ok(agentService.updateConfig(tenantId, agentCode, request));
    }

    /** 删除 Agent（agent:delete）：硬删元数据，历史执行记录保留审计。 */
    @DeleteMapping("/{tenantId}/{agentCode}")
    @RequirePermission(Permissions.AGENT_DELETE)
    public ApiResponse<Void> delete(@PathVariable String tenantId,
                                    @PathVariable String agentCode) {
        agentService.delete(tenantId, agentCode);
        return ApiResponse.ok(null);
    }

    // ------------------------------------------------------------------
    // 能力标签字典
    // ------------------------------------------------------------------

    @GetMapping("/capabilities")
    @RequirePermission(Permissions.AGENT_READ)
    public ApiResponse<CapabilityPage> listCapabilities(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false, defaultValue = "false") boolean enabledOnly) {
        return ApiResponse.ok(agentService.listCapabilities(keyword, enabledOnly));
    }

    @PostMapping("/capabilities")
    @RequirePermission(Permissions.AGENT_PUBLISH)
    public ApiResponse<CapabilityView> upsertCapability(
            @RequestBody CapabilityUpsertRequest request) {
        return ApiResponse.ok(agentService.upsertCapability(request));
    }

    @PutMapping("/capabilities/{capabilityCode}/status")
    @RequirePermission(Permissions.AGENT_PUBLISH)
    public ApiResponse<CapabilityView> setCapabilityStatus(
            @PathVariable String capabilityCode,
            @RequestBody Map<String, Boolean> request) {
        Boolean enabled = request.get("enabled");
        return ApiResponse.ok(agentService.setCapabilityStatus(capabilityCode,
                Boolean.TRUE.equals(enabled)));
    }

    /** 审核入参。 */
    public record ReviewRequest(Integer status, String reason) {
    }

    // ------------------------------------------------------------------
    // per-Agent 配额（V3.6）
    // ------------------------------------------------------------------

    @GetMapping("/quotas")
    @RequirePermission(Permissions.AGENT_READ)
    public ApiResponse<List<Map<String, Object>>> quotas(
            @RequestParam(required = false) String agentCode) {
        return ApiResponse.ok(agentQuotaService.list(agentCode));
    }

    @PutMapping("/quotas/{agentCode}")
    @RequirePermission(Permissions.AGENT_PUBLISH)
    public ApiResponse<Map<String, Object>> upsertQuota(
            @PathVariable String agentCode,
            @RequestBody Map<String, Object> request) {
        Integer qps = request.get("qps") == null ? null
                : Integer.valueOf(String.valueOf(request.get("qps")));
        Integer daily = request.get("dailyLimit") == null ? null
                : Integer.valueOf(String.valueOf(request.get("dailyLimit")));
        boolean enabled = request.get("enabled") == null
                || Boolean.parseBoolean(String.valueOf(request.get("enabled")));
        String remark = request.get("remark") == null ? null
                : String.valueOf(request.get("remark"));
        return ApiResponse.ok(agentQuotaService.upsert(agentCode, qps, daily, enabled, remark));
    }

    @DeleteMapping("/quotas/{agentCode}")
    @RequirePermission(Permissions.AGENT_PUBLISH)
    public ApiResponse<Void> deleteQuota(@PathVariable String agentCode) {
        agentQuotaService.delete(agentCode);
        return ApiResponse.ok(null);
    }
}
