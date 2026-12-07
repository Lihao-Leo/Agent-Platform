package com.skill.platform.gateway.dal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 评测运行（V3.5）：一次批量执行；error 单独统计不入通过率分母。
 */
@Data
@TableName("eval_run")
public class EvalRun {

    public static final String STATUS_RUNNING = "RUNNING";
    public static final String STATUS_SUCCEEDED = "SUCCEEDED";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_PARTIAL = "PARTIAL";
    public static final String STATUS_CANCELLED = "CANCELLED";

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 全局唯一（evalr_ 前缀） */
    private String runId;

    private Long datasetId;

    private String datasetCode;

    private String targetAgentCode;

    private String targetVersion;

    /** SANDBOX/REMOTE_MCP */
    private String runtimeType;

    private Integer concurrency;

    private Long timeoutMs;

    private String judgeAlias;

    /** RUNNING/SUCCEEDED/FAILED/PARTIAL/CANCELLED */
    private String status;

    private Integer total;

    private Integer passed;

    private Integer failed;

    private Integer errorCount;

    /** passed/(total-error)*100 取整 */
    private Integer passRate;

    private BigDecimal avgScore;

    private BigDecimal p95LatencyMs;

    private String errorMessage;

    private String triggeredBy;

    private LocalDateTime createdAt;

    private LocalDateTime finishedAt;
}
