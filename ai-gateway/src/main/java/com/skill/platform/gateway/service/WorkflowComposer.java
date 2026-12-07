package com.skill.platform.gateway.service;

import com.skill.platform.gateway.common.BizException;
import com.skill.platform.gateway.common.ErrorCode;
import com.skill.platform.gateway.dal.entity.Agent;
import com.skill.platform.gateway.dal.mapper.AgentMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * AI 生成编排（V3.1「自动编排」）：自然语言需求 → LLM 生成 DAG 草稿（不落库，
 * 前端应用到画布后再人工保存/发布）。经 {@link IntentModelClient} 走模型网关。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkflowComposer {

    private final IntentModelClient intentModelClient;
    private final AgentMapper agentMapper;
    private final WorkflowService workflowService;

    /** 生成结果：图草稿 + 说明（模型对自己编排的一句话解释，可为空） */
    public record GeneratedGraph(WorkflowDtos.Graph graph, String note) {
    }

    public GeneratedGraph generate(String requirement, String alias) {
        // 可用 Agent 目录（已发布启用）注入提示词——编排只能引用真实存在的 Agent
        List<Agent> agents = agentMapper.selectList(new LambdaQueryWrapper<Agent>()
                .eq(Agent::getStatus, 1)
                .isNotNull(Agent::getDefaultVersion));
        if (agents.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "暂无已登记的 Agent，请先在「Agent 管理」登记并发布");
        }
        StringBuilder catalog = new StringBuilder();
        for (Agent agent : agents) {
            catalog.append("- ").append(agent.getAgentCode())
                    .append("（").append(agent.getName()).append("）");
            if (agent.getDescription() != null && !agent.getDescription().isBlank()) {
                catalog.append("：").append(truncate(agent.getDescription(), 60));
            }
            catalog.append('\n');
        }
        String prompt = """
                你是工作流编排器。根据业务需求生成一个 Agent 工作流 DAG（JSON）。

                可用 Agent（只能使用这些 agentCode）：
                %s
                输出要求——严格只输出一个 JSON 对象，格式：
                {
                  "note": "一句话说明你的编排思路",
                  "graph": {
                    "nodes": [
                      {"key":"start","type":"START","name":"开始"},
                      {"key":"意图节点key","type":"INTENT","name":"意图识别","config":{"intents":[{"label":"标签","description":"判定说明"},...]}},
                      {"key":"agent节点key","type":"AGENT","name":"节点名","config":{"agentCode":"<可用Agent编码>","instructionsTemplate":"可选，支持 {{其他节点key}} 引用上游输出"}},
                      {"key":"end","type":"END","name":"结束"}
                    ],
                    "edges": [
                      {"from":"start","to":"意图节点key"},
                      {"from":"意图节点key","to":"agent节点key","condition":{"intent":"标签"}},
                      {"from":"agent节点key","to":"end"}
                    ]
                  }
                }
                约束：恰好 1 个 START 与 1 个 END；不允许环；按需分支（简单直线流程可省略 INTENT 节点）。

                业务需求：%s
                """.formatted(catalog, requirement);

        String body = JsonCodec.write(java.util.Map.of(
                "model", alias == null || alias.isBlank() ? "llm-text" : alias,
                "temperature", 0,
                "messages", List.of(java.util.Map.of("role", "user", "content", prompt))));
        try {
            ModelGatewayService.GatewayResult result = intentModelClient.chat(body);
            if (result.status() != 200) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "模型网关返回 " + result.status() + "（请检查「模型与能力」页供应商配置）");
            }
            String content = new String(result.body(), StandardCharsets.UTF_8);
            JsonNode graphNode = extractJson(content, "graph");
            if (graphNode == null || !graphNode.has("nodes")) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "模型未返回有效编排 JSON，请重试或换用更强模型");
            }
            WorkflowDtos.Graph graph = JsonCodec.read(
                    JsonCodec.write(graphNode), WorkflowDtos.Graph.class);
            workflowService.validateGraph(graph); // 复用全量校验（含环检测/Agent 存在性）
            String note = extractNote(content);
            log.info("workflow composed: requirement={}, nodes={}", truncate(requirement, 50),
                    graph.nodes() == null ? 0 : graph.nodes().size());
            return new GeneratedGraph(graph, note);
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.error("workflow generate failed", e);
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "生成失败：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
    }

    /** 从模型回复中提取指定字段的 JSON 对象（容错：截取首个平衡 JSON） */
    private JsonNode extractJson(String content, String field) {
        if (content == null) {
            return null;
        }
        String text = content.replaceAll("```json|```", "").trim();
        int start = text.indexOf('{');
        while (start >= 0) {
            JsonNode root = tryParse(text.substring(start));
            if (root != null) {
                JsonNode graph = root.has(field) ? root.path(field) : root;
                return graph.has("nodes") ? graph : root.path(field);
            }
            start = text.indexOf('{', start + 1);
        }
        return null;
    }

    private JsonNode tryParse(String candidate) {
        int depth = 0;
        boolean inString = false;
        for (int i = 0; i < candidate.length(); i++) {
            char c = candidate.charAt(i);
            if (c == '"' && (i == 0 || candidate.charAt(i - 1) != '\\')) {
                inString = !inString;
            }
            if (inString) {
                continue;
            }
            if (c == '{') depth++;
            if (c == '}') {
                depth--;
                if (depth == 0) {
                    try {
                        return JsonCodec.tree(candidate.substring(0, i + 1));
                    } catch (Exception e) {
                        return null;
                    }
                }
            }
        }
        return null;
    }

    private String extractNote(String content) {
        JsonNode root = tryParse(content == null ? "" : content.replaceAll("```json|```", "").trim());
        return root == null ? null : root.path("note").asText(null);
    }

    private static String truncate(String text, int max) {
        return text == null ? "" : text.length() <= max ? text : text.substring(0, max) + "…";
    }
}
