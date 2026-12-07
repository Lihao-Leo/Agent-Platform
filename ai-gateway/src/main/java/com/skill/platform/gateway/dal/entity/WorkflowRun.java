package com.skill.platform.gateway.dal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 编排运行记录（V3.1）：一次画布试运行/触发 = 一个 run；图快照防定义变更影响在途 run。
 */
@Data
@TableName("workflow_run")
public class WorkflowRun {

    public static final String STATUS_RUNNING = "RUNNING";
    public static final String STATUS_SUCCEEDED = "SUCCEEDED";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_PARTIAL = "PARTIAL";
    public static final String STATUS_CANCELLED = "CANCELLED";

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 全局唯一运行 ID（run_ 前缀） */
    private String runId;

    private Long workflowId;

    private String workflowCode;

    /** 运行时图快照 JSON */
    private String graphSnapshot;

    private String instructions;

    /** 运行入参上下文 JSON */
    private String context;

    /** 工作流共享上下文（节点输出合并流转） */
    private String wfContext;

    /** RUNNING/SUCCEEDED/FAILED/PARTIAL/CANCELLED */
    private String status;

    private String errorMessage;

    private String triggeredBy;

    private LocalDateTime createdAt;

    private LocalDateTime finishedAt;
}
