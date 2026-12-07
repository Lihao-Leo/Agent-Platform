package com.skill.platform.gateway.service;

import org.springframework.stereotype.Component;

/**
 * INTENT 节点的模型调用口（V3.1）：薄接口便于测试替身（避免 mock 具体类——
 * 新版 JDK 上 Byte Buddy 不支持 inline 转换具体类）。
 */
public interface IntentModelClient {

    /** 与模型网关同构的调用：入参 OpenAI chat JSON，出参（status/body/contentType） */
    ModelGatewayService.GatewayResult chat(String rawBody) throws Exception;

    /** 默认实现：委托平台模型网关（alias 路由 + 回退链复用） */
    @Component
    class GatewayIntentModelClient implements IntentModelClient {

        private final ModelGatewayService delegate;

        GatewayIntentModelClient(ModelGatewayService delegate) {
            this.delegate = delegate;
        }

        @Override
        public ModelGatewayService.GatewayResult chat(String rawBody) throws Exception {
            return delegate.chat(rawBody);
        }
    }
}
