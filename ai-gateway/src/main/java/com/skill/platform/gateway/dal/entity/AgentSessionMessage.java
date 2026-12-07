package com.skill.platform.gateway.dal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 会话消息（V3.4）：多轮上下文与审计留存；role=USER/ASSISTANT。
 */
@Data
@TableName("agent_session_message")
public class AgentSessionMessage {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String sessionId;

    /** 会话内序号（从 1 递增，含双方） */
    private Integer seq;

    /** USER/ASSISTANT */
    private String role;

    private String content;

    /** 扩展 JSON（延迟/工具轨迹等） */
    private String meta;

    private LocalDateTime createdAt;
}
