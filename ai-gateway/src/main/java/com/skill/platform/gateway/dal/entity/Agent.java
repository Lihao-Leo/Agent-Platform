package com.skill.platform.gateway.dal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * Agent 目录实体（V3.0 Agent 目录层）：目录与治理一等公民。
 * 运行体不在此表——由 {@link AgentVersion} 绑定 skill_code+version 承载；
 * 计费与产出契约同样以绑定 Skill 为唯一真相（sla_config/cost_tag 仅为治理与统计标签）。
 */
@Data
@TableName("agent")
public class Agent {

    public static final String VISIBILITY_PRIVATE = "PRIVATE";
    public static final String VISIBILITY_PUBLIC = "PUBLIC";

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 归属租户（解析=本租户优先→PUBLIC 回退，对齐 skill 语义） */
    private String tenantId;

    /** Agent 唯一编码，同租户下唯一 */
    private String agentCode;

    private String name;

    private String description;

    private String iconUrl;

    /** PRIVATE=仅本租户可见可调 PUBLIC=目录公开 */
    private String visibility;

    /** 当前默认执行版本号（切换/回滚=改标记，秒级生效） */
    private String defaultVersion;

    /** SLA 声明 JSON（展示与告警参考；执行超时真相仍为绑定 Skill 的 outputConfig.timeoutSeconds） */
    private String slaConfig;

    /** 成本归属标签 JSON（统计维度，非计费配置） */
    private String costTag;

    /** 1=启用 0=禁用（禁用拒绝受理） */
    private Integer status;

    private String createdBy;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
