package com.skill.platform.gateway.dal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * Agent 版本-能力标签关联（V3.0）：路由打分数据源。
 * 挂版本不挂主表——能力随版本演进，目录检索按 agent.default_version 对应版本 JOIN。
 */
@Data
@TableName("agent_capability_rel")
public class AgentCapabilityRel {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long agentVersionId;

    private String capabilityCode;

    /** 打分权重（路由排序） */
    private Integer weight;

    private LocalDateTime createdAt;
}
