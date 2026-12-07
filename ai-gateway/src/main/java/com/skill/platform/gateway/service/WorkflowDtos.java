package com.skill.platform.gateway.service;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * 画布编排 DTO（V3.1）：图 DSL 与视图。
 */
public final class WorkflowDtos {

    private WorkflowDtos() {
    }

    /** DAG 图 DSL（graph JSON 的结构化形态） */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Graph(List<Node> nodes, List<Edge> edges) {

        /** 节点：type=START/END/AGENT/INTENT；config 按 type 解释 */
        @JsonInclude(JsonInclude.Include.NON_NULL)
        public record Node(String key, String type, String name,
                           Double x, Double y,
                           /** AGENT: agentCode/instructionsTemplate；INTENT: alias/intents/instructions */
                           Config config) {

            @JsonInclude(JsonInclude.Include.NON_NULL)
            public record Config(String agentCode, String instructionsTemplate,
                                 String alias, List<IntentOption> intents,
                                 String instructions,
                                 /** TOOL 节点：MCP 注册中心引用 */
                                 String serverCode, String toolName,
                                 /** LLM 节点：system prompt + user prompt 模板 */
                                 String systemPrompt, String userPrompt,
                                 /** CODE 节点：Aviator 表达式 */
                                 String expression) {
            }

            /** 意图候选（label 为路由匹配键；description 参与分类提示词） */
            @JsonInclude(JsonInclude.Include.NON_NULL)
            public record IntentOption(String label, String description) {
            }
        }

        /** 边：condition.intent 非空 = 条件边（自动路由），支持通配 *（兜底分支） */
        @JsonInclude(JsonInclude.Include.NON_NULL)
        public record Edge(String from, String to, Condition condition) {

            @JsonInclude(JsonInclude.Include.NON_NULL)
            public record Condition(String intent) {
            }
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Summary(String workflowCode, String name, String description,
                          Integer status, Integer revision, String createdBy,
                          String createdAt, String updatedAt) {
    }

    public record SummaryPage(long total, long pageNo, long pageSize, List<Summary> items) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Detail(Summary workflow, Graph graph) {
    }

    /** 保存入参（创建/更新共用；code 在路径上） */
    public record SaveRequest(String name, String description, Graph graph) {
    }

    /** 触发运行入参 */
    public record RunRequest(String instructions, JsonNodeLike context) {

        /** 结构化透传（避免 ExecuteDtos 依赖） */
        public record JsonNodeLike(java.util.Map<String, Object> value) {
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record NodeRunView(String nodeKey, String nodeType, String nodeName, String agentCode,
                              String status, Integer seq, String taskId, String output,
                              String errorMessage, Integer attempts, String startedAt,
                              String finishedAt) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RunView(String runId, String workflowCode, String status, String instructions,
                          String errorMessage, String triggeredBy, String createdAt,
                          String finishedAt, List<NodeRunView> nodes) {
    }

    public record RunPage(long total, long pageNo, long pageSize, List<RunView> items) {
    }
}
