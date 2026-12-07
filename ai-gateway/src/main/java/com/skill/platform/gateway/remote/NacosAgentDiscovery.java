package com.skill.platform.gateway.remote;

import com.alibaba.nacos.api.NacosFactory;
import com.alibaba.nacos.api.naming.NamingService;
import com.alibaba.nacos.api.naming.pojo.Instance;
import com.skill.platform.gateway.common.BizException;
import com.skill.platform.gateway.common.ErrorCode;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;
import java.util.Properties;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Nacos 服务发现（V3.2 远程 Agent）：业务服务自持 Agent 并注册到 Nacos
 * （约定服务名 mcp-agent-{agentCode}，或 agent_version.config.serviceName 显式声明），
 * 平台按服务名拉取健康实例做负载均衡转发。
 *
 * <p>未配置 server-addr 时发现层不可用——REMOTE_MCP 节点会得到明确错误提示
 * （SANDBOX 路径完全不受影响）；NamingService 懒初始化，避免本地启动即连注册中心。
 */
@Slf4j
@Component
public class NacosAgentDiscovery {

    @Value("${skill-platform.remote-agent.nacos.server-addr:}")
    private String serverAddr;

    @Value("${skill-platform.remote-agent.nacos.namespace:}")
    private String namespace;

    @Value("${skill-platform.remote-agent.nacos.group:DEFAULT_GROUP}")
    private String group;

    private volatile NamingService namingService;

    /** 是否已配置 Nacos（REMOTE_MCP 依赖此能力） */
    public boolean available() {
        return serverAddr != null && !serverAddr.isBlank();
    }

    /** 远程端点解析：健康实例随机一台 → http://ip:port（保持业务服务自持部署，平台不做代理常驻） */
    public String resolveBaseUrl(String serviceName) {
        if (!available()) {
            throw new BizException(ErrorCode.INTERNAL_ERROR,
                    "Nacos 未配置（skill-platform.remote-agent.nacos.server-addr），"
                            + "无法发现远程 Agent 服务: " + serviceName);
        }
        try {
            List<Instance> instances = naming().selectInstances(serviceName, group(), true);
            List<Instance> alive = instances == null ? List.of()
                    : instances.stream().filter(Objects::nonNull)
                    .filter(i -> i.isEnabled() && i.getIp() != null && i.getPort() > 0).toList();
            if (alive.isEmpty()) {
                throw new BizException(ErrorCode.INTERNAL_ERROR,
                        "远程 Agent 服务无健康实例: " + serviceName
                                + "（请确认业务服务已注册且心跳正常）");
            }
            Instance picked = alive.get(ThreadLocalRandom.current().nextInt(alive.size()));
            String scheme = picked.getMetadata() == null
                    || !"https".equalsIgnoreCase(String.valueOf(picked.getMetadata().get("scheme")))
                    ? "http" : "https";
            String base = scheme + "://" + picked.getIp() + ":" + picked.getPort();
            log.debug("remote agent instance resolved: service={}, instance={}", serviceName, base);
            return base;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.error("nacos resolve failed: service={}", serviceName, e);
            throw new BizException(ErrorCode.INTERNAL_ERROR,
                    "Nacos 发现失败: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
    }

    private NamingService naming() {
        if (namingService == null) {
            synchronized (this) {
                if (namingService == null) {
                    try {
                        Properties props = new Properties();
                        props.setProperty("serverAddr", serverAddr);
                        if (namespace != null && !namespace.isBlank()) {
                            props.setProperty("namespace", namespace);
                        }
                        namingService = NacosFactory.createNamingService(props);
                        log.info("nacos naming service initialized: server={}, group={}",
                                serverAddr, group());
                    } catch (Exception e) {
                        throw new BizException(ErrorCode.INTERNAL_ERROR,
                                "Nacos 连接失败: " + (e.getMessage() == null
                                        ? e.getClass().getSimpleName() : e.getMessage()));
                    }
                }
            }
        }
        return namingService;
    }

    private String group() {
        return group == null || group.isBlank() ? "DEFAULT_GROUP" : group;
    }

    @PreDestroy
    public void shutdown() {
        if (namingService != null) {
            try {
                namingService.shutDown();
            } catch (Exception ignore) {
                // 关闭失败无影响
            }
        }
    }
}
