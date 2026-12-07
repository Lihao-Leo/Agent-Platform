package com.skill.platform.gateway.dal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 编排节点运行（V3.1）：每节点一次状态推进；AGENT 节点挂 execution 任务，
 * INTENT 节点由引擎同步执行（内置意图识别，经模型网关）。
 */
@Data
@TableName("workflow_node_run")
public class WorkflowNodeRun {

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_RUNNING = "RUNNING";
    public static final String STATUS_SUCCEEDED = "SUCCEEDED";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_SKIPPED = "SKIPPED";

    public static final String TYPE_START = "START";
    public static final String TYPE_END = "END";
    public static final String TYPE_AGENT = "AGENT";
    public static final String TYPE_INTENT = "INTENT";
    public static final String TYPE_TOOL = "TOOL";
    public static final String TYPE_LLM = "LLM";
    public static final String TYPE_CODE = "CODE";

    @TableId(type = IdType.AUTO)
    private Long id;

    private String runId;

    /** 图内节点 key */
    private String nodeKey;

    /** START/END/AGENT/INTENT */
    private String nodeType;

    private String nodeName;

    /** AGENT 节点绑定的 Agent（冗余） */
    private String agentCode;

    /** PENDING/RUNNING/SUCCEEDED/FAILED/SKIPPED */
    private String status;

    /** 同 run 内推进序号 */
    private Integer seq;

    /** AGENT 节点受理的任务 ID */
    private String taskId;

    /** 节点输出 JSON（INTENT={"intent":label}；AGENT=产物摘要） */
    private String output;

    private String errorMessage;

    private Integer attempts;

    private LocalDateTime createdAt;

    private LocalDateTime startedAt;

    private LocalDateTime finishedAt;
}
