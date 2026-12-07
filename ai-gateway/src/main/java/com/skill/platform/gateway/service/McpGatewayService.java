package com.skill.platform.gateway.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.skill.platform.gateway.common.BizException;
import com.skill.platform.gateway.common.ErrorCode;
import com.skill.platform.gateway.dal.entity.AgentToolGrant;
import com.skill.platform.gateway.dal.entity.McpServer;
import com.skill.platform.gateway.dal.entity.McpTool;
import com.skill.platform.gateway.dal.mapper.AgentToolGrantMapper;
import com.skill.platform.gateway.remote.McpHttpClient;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * MCP 网关代理（V3.3）：统一调用出口——授权校验 + 端点/凭据解析 + MCP 转发。
 * 消费方：引擎 TOOL 节点、沙箱 toolset（内部端点）、后续开放面工具 API。
 */
@Service
@RequiredArgsConstructor
public class McpGatewayService {

    private final McpRegistryService registryService;
    private final AgentToolGrantMapper grantMapper;
    private final McpHttpClient mcpHttpClient;
    private final com.skill.platform.gateway.remote.ServiceCircuitBreakers breakers;

    /** 授权校验：agent_version 是否被授予 server/tool（未授权 403） */
    public void assertAgentAllowed(Long agentVersionId, Long toolId) {
        Long count = grantMapper.selectCount(new LambdaQueryWrapper<AgentToolGrant>()
                .eq(AgentToolGrant::getAgentVersionId, agentVersionId)
                .eq(AgentToolGrant::getToolId, toolId));
        if (count == null || count == 0) {
            throw new BizException(ErrorCode.FORBIDDEN,
                    "未授权的 MCP 工具调用（agentVersion=" + agentVersionId
                            + ", toolId=" + toolId + "）——请在 Agent 版本上配置工具授权");
        }
    }

    /**
     * 代理调用：解析端点/凭据 → MCP tools/call（注册中心校验 Server/工具启用态）。
     *
     * @param requireGrant 非空时先校验 per-Agent 授权（agent_version_id）；null = 平台直调（引擎 TOOL 节点/管理面）
     */
    public McpHttpClient.McpResult invoke(String serverCode, String toolName,
                                          String instructions, JsonNode context,
                                          long timeoutMs, Long requireGrantAgentVersionId) {
        McpTool tool = registryService.mustGetEnabledTool(serverCode, toolName);
        if (requireGrantAgentVersionId != null) {
            assertAgentAllowed(requireGrantAgentVersionId, tool.getId());
        }
        McpServer server = registryService.mustGetEnabled(serverCode);
        String endpoint = registryService.resolveEndpoint(server);
        String breakerKey = "mcp:" + serverCode;
        if (!breakers.tryAcquire(breakerKey)) {
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE,
                    "MCP 工具熔断中（" + serverCode + "），请稍后重试");
        }
        try {
            var result = mcpHttpClient.callTool(endpoint, toolName, instructions, context,
                    timeoutMs, registryService.authHeaders(server));
            breakers.record(breakerKey, !result.isError() && result.text() != null);
            return result;
        } catch (BizException e) {
            boolean connectivity = e.errorCode() == ErrorCode.INTERNAL_ERROR
                    || e.errorCode() == ErrorCode.SERVICE_UNAVAILABLE;
            breakers.record(breakerKey, !connectivity);
            throw e;
        } catch (Exception e) {
            breakers.record(breakerKey, false);
            throw e;
        }
    }
}
