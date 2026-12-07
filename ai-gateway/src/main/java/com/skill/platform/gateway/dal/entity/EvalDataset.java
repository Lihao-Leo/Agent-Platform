package com.skill.platform.gateway.dal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 评测集（V3.5 评测体系）：绑定默认被测 Agent；可绑发布门禁。
 */
@Data
@TableName("eval_dataset")
public class EvalDataset {

    public static final String SCORING_CONTAINS_ALL = "CONTAINS_ALL";
    public static final String SCORING_CONTAINS_ANY = "CONTAINS_ANY";
    public static final String SCORING_REGEX = "REGEX";
    public static final String SCORING_LLM_JUDGE = "LLM_JUDGE";

    @TableId(type = IdType.AUTO)
    private Long id;

    private String datasetCode;

    private String name;

    private String description;

    /** 默认被测 Agent 编码 */
    private String targetAgentCode;

    /** LLM_JUDGE 判分模型 alias（NULL=默认 llm-text） */
    private String judgeAlias;

    /** LLM_JUDGE 通过分阈值（0-100） */
    private Integer passThreshold;

    /** 1=发布门禁 */
    private Integer gateEnabled;

    /** 门禁最低通过率（0-100） */
    private Integer minPassRate;

    /** 1=启用 0=停用 */
    private Integer status;

    private String createdBy;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
