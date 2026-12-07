package com.skill.platform.gateway.service;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 评测体系 DTO（V3.5）。
 */
public final class EvalDtos {

    private EvalDtos() {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record DatasetSaveRequest(String name, String description, String targetAgentCode,
                                     String judgeAlias, Integer passThreshold,
                                     Boolean gateEnabled, Integer minPassRate) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CaseSaveRequest(String name, Integer sortNo, String input, String expected,
                                  String scoringType, Integer enabled) {
    }

    /** 触发入参（全部可选：缺省用评测集配置与默认版本） */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RunTriggerRequest(String targetAgentCode, String targetVersion,
                                    Integer concurrency, Long timeoutMs, String judgeAlias) {
    }
}
