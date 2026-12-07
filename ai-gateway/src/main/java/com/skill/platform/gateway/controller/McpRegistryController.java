package com.skill.platform.gateway.controller;

import com.skill.platform.gateway.common.ApiResponse;
import com.skill.platform.gateway.security.AdminContext;
import com.skill.platform.gateway.security.Permissions;
import com.skill.platform.gateway.security.RequirePermission;
import com.skill.platform.gateway.service.McpDtos;
import com.skill.platform.gateway.service.McpGatewayService;
import com.skill.platform.gateway.service.McpRegistryService;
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
 * MCP 注册中心管理面（V3.3）：目录 CRUD / 健康探测与工具聚合刷新 / 授权管理。
 * Nacos 管实例发现，这里管业务注册与治理。
 */
@RestController
@RequestMapping("/api/v1/admin/mcp-servers")
@RequiredArgsConstructor
public class McpRegistryController {

    private final McpRegistryService registryService;
    private final McpGatewayService mcpGatewayService;

    @GetMapping
    @RequirePermission(Permissions.MCP_READ)
    public ApiResponse<List<Map<String, Object>>> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer status,
            @RequestParam(defaultValue = "1") int pageNo,
            @RequestParam(defaultValue = "50") int pageSize) {
        return ApiResponse.ok(registryService.list(keyword, status, pageNo, pageSize));
    }

    @PostMapping("/{serverCode}")
    @RequirePermission(Permissions.MCP_MANAGE)
    public ApiResponse<Map<String, Object>> register(
            @RequestAttribute(AdminContext.ATTR_ADMIN) AdminContext admin,
            @PathVariable String serverCode,
            @RequestBody McpDtos.RegisterRequest request) {
        McpDtos.RegisterRequest withCode = new McpDtos.RegisterRequest(serverCode,
                request.name(), request.description(), request.endpointOverride(),
                request.nacosServiceName(), request.authType(), request.authHeader(),
                request.authCredential(), request.tags());
        return ApiResponse.ok(registryService.register(admin.username(), withCode));
    }

    @DeleteMapping("/{serverCode}")
    @RequirePermission(Permissions.MCP_MANAGE)
    public ApiResponse<Void> delete(@PathVariable String serverCode) {
        registryService.delete(serverCode);
        return ApiResponse.ok(null);
    }

    @PutMapping("/{serverCode}/status")
    @RequirePermission(Permissions.MCP_MANAGE)
    public ApiResponse<Void> setStatus(@PathVariable String serverCode,
                                       @RequestBody Map<String, Object> request) {
        boolean enabled = request.get("status") != null
                && Integer.parseInt(String.valueOf(request.get("status"))) == 1;
        registryService.setStatus(serverCode, enabled);
        return ApiResponse.ok(null);
    }

    /** 健康探测 + 工具聚合刷新（tools/list → mcp_tool 缓存；健康状态落库） */
    @PostMapping("/{serverCode}/refresh")
    @RequirePermission(Permissions.MCP_MANAGE)
    public ApiResponse<Map<String, Object>> refresh(@PathVariable String serverCode) {
        return ApiResponse.ok(registryService.refreshTools(serverCode));
    }

    /** 工具聚合列表（缓存读取） */
    @GetMapping("/{serverCode}/tools")
    @RequirePermission(Permissions.MCP_READ)
    public ApiResponse<List<Map<String, Object>>> tools(@PathVariable String serverCode) {
        return ApiResponse.ok(registryService.toolsOf(serverCode));
    }

    // ------------------------------------------------------------------
    // per-Agent 工具授权
    // ------------------------------------------------------------------

    /** 授权列表（agent 维度，agentCode 筛选） */
    @GetMapping("/grants")
    @RequirePermission(Permissions.MCP_READ)
    public ApiResponse<List<McpDtos.GrantView>> grants(
            @RequestParam(required = false) String agentCode) {
        return ApiResponse.ok(registryService.listGrants(agentCode));
    }

    /** 授权：给 Agent 版本授一个 MCP 工具 */
    @PostMapping("/grants")
    @RequirePermission(Permissions.MCP_MANAGE)
    public ApiResponse<McpDtos.GrantView> grant(
            @RequestAttribute(AdminContext.ATTR_ADMIN) AdminContext admin,
            @RequestBody GrantRequest request) {
        return ApiResponse.ok(registryService.grant(request.tenantId(), request.agentCode(),
                request.version(), request.serverCode(), request.toolName(),
                admin.username()));
    }

    @DeleteMapping("/grants/{grantId}")
    @RequirePermission(Permissions.MCP_MANAGE)
    public ApiResponse<Void> revoke(@PathVariable Long grantId) {
        registryService.revoke(grantId);
        return ApiResponse.ok(null);
    }

    /** 授权入参 */
    public record GrantRequest(String tenantId, String agentCode, String version,
                               String serverCode, String toolName) {
    }
}
