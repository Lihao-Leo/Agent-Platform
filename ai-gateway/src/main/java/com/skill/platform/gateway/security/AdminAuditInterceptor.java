package com.skill.platform.gateway.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.skill.platform.gateway.dal.entity.AuditLog;
import com.skill.platform.gateway.service.AuditWriter;
import com.skill.platform.gateway.service.JsonCodec;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.HandlerInterceptor;

import java.time.LocalDateTime;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

/**
 * 管理面审计拦截器（V3.6）：/api/v1/admin/** 的变更请求（POST/PUT/DELETE）+
 * 一切失败请求（DENIED/ERROR）统一留痕。参数脱敏（机密字段掩码）后异步落库。
 *
 * <p>注册在 AdminAuthInterceptor 之后（order 靠后）：preHandle 可见认证结果属性；
 * afterCompletion 拿到最终状态码与耗时。
 */
@Slf4j
@org.springframework.stereotype.Component
public class AdminAuditInterceptor implements HandlerInterceptor {

    /** 只审计变更方法 + 全部失败请求 */
    private static final Set<String> AUDITED_METHODS = Set.of("POST", "PUT", "DELETE", "PATCH");

    /** detail 中命中的字段名（忽略大小写）一律掩码 */
    private static final List<String> SENSITIVE_KEYS = List.of(
            "password", "secret", "credential", "token", "apikey", "auth");

    private static final int DETAIL_MAX_BYTES = 4096;

    private final AuditWriter auditWriter;

    public AdminAuditInterceptor(AuditWriter auditWriter) {
        this.auditWriter = auditWriter;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response,
                             Object handler) {
        request.setAttribute("_audit_start", System.currentTimeMillis());
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        try {
            String method = request.getMethod().toUpperCase();
            boolean failed = response.getStatus() >= 400;
            if (!AUDITED_METHODS.contains(method) && !failed) {
                return; // 成功的读请求不留痕
            }
            Object startAttr = request.getAttribute("_audit_start");
            long start = startAttr instanceof Long l ? l : System.currentTimeMillis();
            long latency = System.currentTimeMillis() - start;

            Object adminAttr = request.getAttribute(AdminContext.ATTR_ADMIN);
            String actor = adminAttr instanceof AdminContext ctx && ctx.username() != null
                    ? ctx.username() : "anonymous";
            String actorType = adminAttr instanceof AdminContext ? "ADMIN" : "ANONYMOUS";

            AuditLog entry = new AuditLog();
            entry.setOccurredAt(LocalDateTime.now());
            entry.setActorType(actorType);
            entry.setActor(actor);
            entry.setMethod(method);
            String path = request.getRequestURI();
            entry.setPath(truncate(path, 256));
            entry.setResourceType(resourceTypeOf(path));
            entry.setResourceId(truncate(resourceIdOf(path), 128));
            entry.setStatusCode(response.getStatus());
            entry.setResult(response.getStatus() >= 500 ? "ERROR"
                    : response.getStatus() >= 400 ? "DENIED" : "OK");
            entry.setDetail(truncate(sanitizeBody(
                    request.getAttribute("gateway.cachedBody")), DETAIL_MAX_BYTES));
            entry.setIp(truncate(clientIp(request), 45));
            entry.setUserAgent(truncate(request.getHeader("User-Agent"), 256));
            entry.setLatencyMs(latency);
            auditWriter.enqueue(entry);
        } catch (Exception e) {
            log.warn("audit capture failed: {}", e.getMessage());
        }
    }

    /** body 来自 CachedBodyFilter 的缓存 attribute（byte[]），JSON 解析+脱敏后序列化；非 JSON 留空 */
    private String sanitizeBody(Object bodyAttr) {
        if (!(bodyAttr instanceof byte[] bytes) || bytes.length == 0) {
            return null;
        }
        try {
            JsonNode node = JsonCodec.tree(new String(bytes, StandardCharsets.UTF_8));
            if (node.isObject()) {
                maskSensitive(node);
            }
            return node.toString();
        } catch (Exception e) {
            return null;
        }
    }

    private void maskSensitive(JsonNode node) {
        if (!(node instanceof ObjectNode obj)) {
            return;
        }
        List<String> toMask = new java.util.ArrayList<>();
        obj.fieldNames().forEachRemaining(f -> {
            if (SENSITIVE_KEYS.stream().anyMatch(s -> f.toLowerCase().contains(s))) {
                toMask.add(f);
            }
        });
        for (String f : toMask) {
            obj.put(f, "***");
        }
        obj.fieldNames().forEachRemaining(f -> maskSensitive(obj.get(f)));
    }

    /** /api/v1/admin/{域}/{资源标识...} → 资源类型=域大写 */
    private String resourceTypeOf(String path) {
        String[] parts = path.split("/");
        // /api/v1/admin/{domain}/...
        if (parts.length > 4) {
            return truncate(parts[4].toUpperCase(), 32);
        }
        return null;
    }

    /** 取路径中第一个非字面资源段（{tenantId}/{agentCode}/{code}...） */
    private String resourceIdOf(String path) {
        String[] parts = path.split("/");
        if (parts.length > 5) {
            return truncate(parts[5], 128);
        }
        return null;
    }

    private String clientIp(HttpServletRequest request) {
        String xff = request.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            return xff.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max);
    }
}
