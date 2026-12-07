package com.skill.platform.gateway.dal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * Agent 对话会话（V3.4）：REMOTE_MCP 运行时的多轮会话主体；
 * AppKey 为隔离边界（调用方只能看自己的会话）。
 */
@Data
@TableName("agent_session")
public class AgentSession {

    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_ARCHIVED = "ARCHIVED";

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 全局唯一会话 ID（sess_ 前缀） */
    private String sessionId;

    private Long agentId;

    private String agentCode;

    /** 会话时的 Agent 版本（快照） */
    private String agentVersion;

    private String tenantId;

    private String appKeyId;

    /** 会话标题（首条用户消息截断） */
    private String title;

    /** ACTIVE/ARCHIVED */
    private String status;

    private Integer messageCount;

    private LocalDateTime lastMessageAt;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
