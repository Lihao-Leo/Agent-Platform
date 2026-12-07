package com.skill.platform.gateway.controller;

import com.skill.platform.gateway.common.ApiResponse;
import com.skill.platform.gateway.service.McpGatewayService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * MCP 工具代理内部端点（V3.3，X-Internal-Token 鉴权）：
 * 沙箱 toolset 的 mcp_call 消费——经平台代理实现授权拦截/审计/端点收敛
 * （沙箱不持有 MCP 凭据，凭据永不下发包，对齐「凭据平台管」原则）。
 */
@RestController
@RequestMapping("/api/internal/mcp")
@RequiredArgsConstructor
public class InternalMcpController {

    private final McpGatewayService mcpGatewayService;

    @Value("${INTERNAL_TOKEN:dev-internal-token}")
    private String internalToken;

    /**
     * 代理调用：{taskId, serverCode, toolName, instructions, context, agentVersionId?}
     * agentVersionId 非空时强制 per-Agent 授权校验（未授权 403）。
     */
    @PostMapping("/tools/call")
    public ApiResponse<Map<String, Object>> callTool(HttpServletRequest request,
                                                     @RequestBody Map<String, Object> body) {
        String token = request.getHeader("X-Internal-Token");
        if (token == null || !token.equals(internalToken)) {
            return ApiResponse.of(com.skill.platform.gateway.common.ErrorCode.UNAUTHORIZED,
                    "内部令牌无效", null);
        }
        String serverCode = String.valueOf(body.get("serverCode"));
        String toolName = String.valueOf(body.get("toolName"));
        String instructions = body.get("instructions") == null ? ""
                : String.valueOf(body.get("instructions"));
        Long agentVersionId = body.get("agentVersionId") == null
                ? null : Long.valueOf(String.valueOf(body.get("agentVersionId")));
        long timeoutMs = body.get("timeoutMs") == null ? 60_000L
                : Long.parseLong(String.valueOf(body.get("timeoutMs")));
        var result = mcpGatewayService.invoke(serverCode, toolName, instructions,
                null, timeoutMs, agentVersionId);
        return ApiResponse.ok(Map.of(
                "text", result.text() == null ? "" : result.text(),
                "isError", result.isError()));
    }
}
