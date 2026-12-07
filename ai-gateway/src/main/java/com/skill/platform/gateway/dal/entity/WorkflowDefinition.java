package com.skill.platform.gateway.dal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 画布编排 DAG 定义（V3.1）：graph JSON DSL；节点类型 START/END/AGENT/INTENT，
 * 条件边 = 自动路由。每次保存 revision+1（历史图不回放，在途 run 依赖 graph_snapshot）。
 */
@Data
@TableName("workflow_definition")
public class WorkflowDefinition {

    public static final int STATUS_DRAFT = 0;
    public static final int STATUS_PUBLISHED = 1;
    public static final int STATUS_DISABLED = 2;

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 编排唯一编码（平台级，运营代管） */
    private String workflowCode;

    private String name;

    private String description;

    /** DAG 图 DSL JSON */
    private String graph;

    /** 0=草稿 1=已发布（可运行） 2=停用 */
    private Integer status;

    /** 保存版本号（每次保存 +1） */
    private Integer revision;

    private String createdBy;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
