package com.skill.platform.gateway.service;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * MCP 注册中心 DTO（V3.3）。
 */
public final class McpDtos {

    private McpDtos() {
    }

    /** 登记入参（upsert：serverCode 唯一） */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RegisterRequest(String serverCode, String name, String description,
                                  String endpointOverride, String nacosServiceName,
                                  String authType, String authHeader, String authCredential,
                                  String tags) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ToolView(String toolName, String description, String inputSchema,
                           Integer enabled, String updatedAt) {
    }

    /** 授权视图 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record GrantView(Long id, String agentCode, String version,
                            String serverCode, String toolName, String grantedBy,
                            String createdAt) {
    }
}
