package com.skill.platform.gateway.service;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.nio.charset.StandardCharsets;

/**
 * 评测评分器（V3.5）：规则类（CONTAINS_ALL/CONTAINS_ANY/REGEX）+ LLM-as-judge。
 * 输出统一 ScoreResult（score 0-100 + passed + 明细），供用例结果落库与报告聚合。
 */
@Component
@RequiredArgsConstructor
public class EvalScorer {

    /** 评分结果 */
    public record ScoreResult(double score, boolean passed, Map<String, Object> detail) {
    }

    /** LLM 判分客户端（接口化：具体类 mock 受 JDK 限制，见 IntentModelClient 先例） */
    public interface JudgeClient {
        ModelGatewayService.GatewayResult chat(String rawBody) throws Exception;
    }

    @Component
    @RequiredArgsConstructor
    public static class GatewayJudgeClient implements JudgeClient {
        private final ModelGatewayService delegate;

        @Override
        public ModelGatewayService.GatewayResult chat(String rawBody) throws Exception {
            return delegate.chat(rawBody);
        }
    }

    private final JudgeClient judgeClient;

    /**
     * 评分入口。
     *
     * @param scoringType  CONTAINS_ALL/CONTAINS_ANY/REGEX/LLM_JUDGE
     * @param output       被测实际输出
     * @param expected     期望 JSON：keywords/pattern/reference
     * @param input        用户输入（LLM judge 提示词用）
     * @param judgeAlias   判分模型 alias（LLM_JUDGE；NULL=默认）
     * @param passThreshold LLM_JUDGE 通过阈值（0-100）
     */
    public ScoreResult score(String scoringType, String output, JsonNode expected,
                             String input, String judgeAlias, int passThreshold) {
        String normalized = output == null ? "" : output;
        String type = scoringType == null ? "CONTAINS_ALL" : scoringType.toUpperCase(Locale.ROOT);
        return switch (type) {
            case "CONTAINS_ALL" -> containsScore(normalized, expected, true);
            case "CONTAINS_ANY" -> containsScore(normalized, expected, false);
            case "REGEX" -> regexScore(normalized, expected);
            case "LLM_JUDGE" -> llmJudge(normalized, expected, input, judgeAlias, passThreshold);
            default -> new ScoreResult(0, false,
                    Map.of("mode", "unknown", "reason", "未知评分类型: " + type));
        };
    }

    // ------------------------------------------------------------------
    // 规则评分
    // ------------------------------------------------------------------

    private ScoreResult containsScore(String output, JsonNode expected, boolean all) {
        List<String> keywords = new ArrayList<>();
        if (expected != null && expected.path("keywords").isArray()) {
            expected.path("keywords").forEach(k -> {
                String kw = k.asText();
                if (!kw.isBlank()) keywords.add(kw);
            });
        }
        if (keywords.isEmpty()) {
            return new ScoreResult(0, false, Map.of("mode", all ? "contains_all" : "contains_any",
                    "reason", "未配置 keywords"));
        }
        String lower = output.toLowerCase(Locale.ROOT);
        List<String> hit = new ArrayList<>();
        List<String> miss = new ArrayList<>();
        for (String kw : keywords) {
            if (lower.contains(kw.toLowerCase(Locale.ROOT))) {
                hit.add(kw);
            } else {
                miss.add(kw);
            }
        }
        double score = all
                ? hit.size() * 100.0 / keywords.size()
                : (hit.isEmpty() ? 0 : 100);
        boolean passed = all ? miss.isEmpty() : !hit.isEmpty();
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("mode", all ? "contains_all" : "contains_any");
        detail.put("hit", hit);
        detail.put("miss", miss);
        return new ScoreResult(score, passed, detail);
    }

    private ScoreResult regexScore(String output, JsonNode expected) {
        String pattern = expected == null ? null : expected.path("pattern").asText(null);
        if (pattern == null || pattern.isBlank()) {
            return new ScoreResult(0, false, Map.of("mode", "regex", "reason", "未配置 pattern"));
        }
        try {
            boolean found = Pattern.compile(pattern).matcher(output).find();
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("mode", "regex");
            detail.put("pattern", pattern);
            detail.put("matched", found);
            return new ScoreResult(found ? 100 : 0, found, detail);
        } catch (Exception e) {
            return new ScoreResult(0, false, Map.of("mode", "regex",
                    "reason", "正则无效: " + truncate(e.getMessage(), 100)));
        }
    }

    // ------------------------------------------------------------------
    // LLM-as-judge
    // ------------------------------------------------------------------

    private ScoreResult llmJudge(String output, JsonNode expected, String input,
                                 String judgeAlias, int passThreshold) {
        String reference = expected == null ? null : expected.path("reference").asText(null);
        String rubric = expected == null ? null : expected.path("rubric").asText(null);
        String prompt = buildJudgePrompt(input, output, reference, rubric);
        String body = JsonCodec.write(Map.of(
                "model", judgeAlias == null || judgeAlias.isBlank() ? "llm-text" : judgeAlias,
                "temperature", 0,
                "messages", List.of(Map.of("role", "user", "content", prompt))));
        try {
            ModelGatewayService.GatewayResult result = judgeClient.chat(body);
            if (result.status() != 200) {
                return new ScoreResult(0, false, Map.of("mode", "llm_judge",
                        "reason", "判分模型返回 " + result.status()));
            }
            JsonNode reply = JsonCodec.treeOrEmpty(new String(result.body(), StandardCharsets.UTF_8));
            String content = reply.path("choices").path(0).path("message").path("content").asText("");
            Double score = extractScore(content);
            if (score == null) {
                return new ScoreResult(0, false, Map.of("mode", "llm_judge",
                        "reason", "判分输出无有效分数", "raw", truncate(content, 300)));
            }
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("mode", "llm_judge");
            detail.put("score", score);
            detail.put("threshold", passThreshold);
            detail.put("reason", truncate(extractReason(content), 400));
            return new ScoreResult(score, score >= passThreshold, detail);
        } catch (Exception e) {
            return new ScoreResult(0, false, Map.of("mode", "llm_judge",
                    "reason", "判分调用失败: " + truncate(
                            e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), 200)));
        }
    }

    private String buildJudgePrompt(String input, String output, String reference, String rubric) {
        StringBuilder sb = new StringBuilder("你是 AI 输出质量评审员。根据评分标准对【实际输出】打分（0-100）。\n\n");
        if (rubric != null && !rubric.isBlank()) {
            sb.append("评分标准：\n").append(rubric).append("\n\n");
        } else {
            sb.append("评分标准：输出是否正确、完整、直接回应了用户输入；参考答案仅作对照，不必逐字匹配。\n\n");
        }
        sb.append("【用户输入】\n").append(input == null ? "" : input).append("\n\n");
        if (reference != null && !reference.isBlank()) {
            sb.append("【参考答案】\n").append(reference).append("\n\n");
        }
        sb.append("【实际输出】\n").append(output == null ? "（空）" : output);
        sb.append("\n\n只输出一个 JSON 对象：{\"score\": <0-100 整数>, \"reason\": \"一句话理由\"}");
        return sb.toString();
    }

    /** 从判分回复提取分数：JSON 优先，正则兜底 */
    private Double extractScore(String content) {
        if (content == null) {
            return null;
        }
        java.util.regex.Matcher json = java.util.regex.Pattern
                .compile("\\{[^}]*\\}").matcher(content);
        while (json.find()) {
            try {
                JsonNode node = JsonCodec.tree(json.group());
                if (node.has("score") && node.path("score").isNumber()) {
                    return node.path("score").asDouble();
                }
            } catch (Exception ignore) {
                // 尝试下一个 JSON 片段
            }
        }
        java.util.regex.Matcher num = java.util.regex.Pattern
                .compile("(?:score|得分|分数)[：:\\s]*([0-9]{1,3})").matcher(content);
        if (num.find()) {
            return Double.parseDouble(num.group(1));
        }
        return null;
    }

    private String extractReason(String content) {
        try {
            JsonNode node = JsonCodec.tree(content);
            String reason = node.path("reason").asText(null);
            if (reason != null) {
                return reason;
            }
        } catch (Exception ignore) {
            // 退回原文
        }
        return content;
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }
}
