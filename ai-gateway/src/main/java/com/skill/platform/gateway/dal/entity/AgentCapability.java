package com.skill.platform.gateway.dal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * Agent 能力标签字典（V3.0）：业务能力标签，决定目录检索与路由。
 * 区别于 skill.required_abilities（平台资源能力，决定沙箱镜像选择）。
 */
@Data
@TableName("agent_capability")
public class AgentCapability {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 能力编码（如 copywriting/data-analysis/legal-review） */
    private String capabilityCode;

    private String capabilityName;

    /** 分组（目录筛选） */
    private String groupName;

    private String description;

    /** 1=启用 0=停用 */
    private Integer enabled;

    private Integer sortNo;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
