package com.skill.platform.gateway.service;

import org.springframework.stereotype.Component;

import java.util.regex.Pattern;

/**
 * Prompt 注入防御（V3.6 治理纵深）：LLM/INTENT 节点的用户输入消毒。
 *
 * <p>检测并中和常见 prompt injection 模式（指令覆盖/角色劫持/分隔符注入）。
 * 策略：检测到注入模式时截断该句并标注 [已过滤]，不整体拒绝（降低误杀率）。
 */
@Component
public class PromptSanitizer {

    private static final Pattern[] INJECTION_PATTERNS = {
        Pattern.compile("忽略(以上|上面|之前|所有|全部)(的)?(指令|提示|规则|设定)", Pattern.CASE_INSENSITIVE),
        Pattern.compile("无视(以上|上面|之前|所有|全部)(的)?(指令|提示|规则|设定)", Pattern.CASE_INSENSITIVE),
        Pattern.compile("你现在是|你的新角色是|从现在开始你是", Pattern.CASE_INSENSITIVE),
        Pattern.compile("(系统|system)\\s*[：:]\\s*", Pattern.CASE_INSENSITIVE),
        Pattern.compile("<\\|.*?\\|>"),
        Pattern.compile("ignore (all |any )?(previous |above |prior )(instructions?|prompts?|rules?)", Pattern.CASE_INSENSITIVE),
        Pattern.compile("disregard (all |any )?(previous |above )(instructions?|prompts?|rules?)", Pattern.CASE_INSENSITIVE),
        Pattern.compile("you are now|your new role is|act as (a |an )?system", Pattern.CASE_INSENSITIVE),
        Pattern.compile("(system|assistant)\\s*:\\s*", Pattern.CASE_INSENSITIVE),
    };

    private static final int MAX_LENGTH = 32_000;

    /** 消毒：检测注入模式并替换为安全标记；超长截断 */
    public String sanitize(String input) {
        if (input == null || input.isEmpty()) return input;
        String text = input.length() > MAX_LENGTH ? input.substring(0, MAX_LENGTH) + "…[truncated]" : input;
        for (Pattern pattern : INJECTION_PATTERNS) {
            text = pattern.matcher(text).replaceAll("[已过滤]");
        }
        return text;
    }

    /** 是否检测到注入尝试（审计用） */
    public boolean hasInjection(String input) {
        if (input == null || input.isEmpty()) return false;
        for (Pattern pattern : INJECTION_PATTERNS) {
            if (pattern.matcher(input).find()) return true;
        }
        return false;
    }
}
