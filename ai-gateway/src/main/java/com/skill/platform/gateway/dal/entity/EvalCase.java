package com.skill.platform.gateway.dal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 评测用例（V3.5）：输入 + 期望 + 评分方式。
 */
@Data
@TableName("eval_case")
public class EvalCase {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long datasetId;

    private String name;

    private Integer sortNo;

    /** 输入（用户消息/指令） */
    private String input;

    /** 期望 JSON：{"keywords":[],"pattern":"...","reference":"..."} */
    private String expected;

    /** CONTAINS_ALL/CONTAINS_ANY/REGEX/LLM_JUDGE */
    private String scoringType;

    /** 1=参与评测 0=跳过 */
    private Integer enabled;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
