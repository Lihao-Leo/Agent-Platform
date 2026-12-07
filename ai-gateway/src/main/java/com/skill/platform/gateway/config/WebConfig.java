package com.skill.platform.gateway.config;

import com.skill.platform.gateway.security.AdminAuditInterceptor;
import com.skill.platform.gateway.security.AdminAuthInterceptor;
import com.skill.platform.gateway.security.AppKeyAuthInterceptor;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 拦截器注册：
 * <ul>
 *   <li>/api/v1/** 默认 AppKey HMAC 鉴权（管理 / 埋点子路径除外）</li>
 *   <li>/api/v1/admin/** 独立 admin token（互斥路径，先注册）</li>
 * </ul>
 */
@Configuration
@RequiredArgsConstructor
public class WebConfig implements WebMvcConfigurer {

    private final AppKeyAuthInterceptor appKeyAuthInterceptor;
    private final AdminAuthInterceptor adminAuthInterceptor;
    private final AdminAuditInterceptor adminAuditInterceptor;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // 审计：注册在最前——preHandle 先执行（记起始时间），认证拦截器拒绝时
        // afterCompletion 仍被回调，DENIED 请求不漏审计
        registry.addInterceptor(adminAuditInterceptor)
                .addPathPatterns("/api/v1/admin/**");
        registry.addInterceptor(adminAuthInterceptor)
                .addPathPatterns("/api/v1/admin/**");
        registry.addInterceptor(appKeyAuthInterceptor)
                .addPathPatterns("/api/v1/**")
                .excludePathPatterns("/api/v1/admin/**", "/api/v1/telemetry/**");
    }
}
