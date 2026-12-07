package com.skill.platform.gateway.dal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * per-Agent MCP 工具授权（V3.3）：哪些 Agent（版本）能用哪些工具；
 * 经平台网关代理调用时未授权 → 403。
 */
@Data
@TableName("agent_tool_grant")
public class AgentToolGrant {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 授权主体：agent_version.id */
    private Long agentVersionId;

    /** 授权对象：mcp_tool.id */
    private Long toolId;

    /** 约束（参数级/配额，预留） */
    private String scope;

    private String grantedBy;

    private LocalDateTime createdAt;
}
