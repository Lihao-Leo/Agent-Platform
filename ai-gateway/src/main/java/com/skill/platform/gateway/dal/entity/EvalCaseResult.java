package com.skill.platform.gateway.dal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 评测用例结果（V3.5）：评分明细/实际输出/错误隔离。
 */
@Data
@TableName("eval_case_result")
public class EvalCaseResult {

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_RUNNING = "RUNNING";
    public static final String STATUS_PASSED = "PASSED";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_ERROR = "ERROR";
    public static final String STATUS_SKIPPED = "SKIPPED";

    @TableId(type = IdType.AUTO)
    private Long id;

    private String runId;

    private Long caseId;

    private String caseName;

    private Integer seq;

    /** PENDING/RUNNING/PASSED/FAILED/ERROR/SKIPPED */
    private String status;

    private BigDecimal score;

    private String input;

    /** 实际输出（截断留存） */
    private String actualOutput;

    private String expected;

    /** 评分明细 JSON */
    private String judgeDetail;

    private Long latencyMs;

    private String errorMessage;

    private LocalDateTime startedAt;

    private LocalDateTime finishedAt;
}
