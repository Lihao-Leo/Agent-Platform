package com.skill.platform.gateway.service;

import com.alibaba.nacos.api.NacosFactory;
import com.alibaba.nacos.api.PropertyKeyConst;
import com.alibaba.nacos.api.config.ConfigService;
import com.skill.platform.gateway.dal.entity.Agent;
import com.skill.platform.gateway.dal.entity.McpServer;
import com.skill.platform.gateway.dal.entity.Skill;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import jakarta.annotation.PreDestroy;
import java.time.LocalDateTime;
import java.util.Properties;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Nacos AI Registry 同步适配器（V3.7）。
 *
 * <p>定位：Agent Platform = AI Runtime（执行治理），Nacos = AI Asset Registry（注册发现）。
 * Agent Platform 的 Skill/Agent/MCP 数据变更时，异步同步元数据到 Nacos Config Center
 * （独立 namespace AGENTGATE_AI），让 Nacos 控制台可见、其他微服务可订阅。
 *
 * <p>同步是 fire-and-forget：失败只记日志，不阻塞主链路（注册/审核照常完成）。
 * 通过 {@code skill-platform.nacos-ai.enabled} 开关控制（默认关闭）。
 *
 * <p>DataId 命名约定：
 * <ul>
 *   <li>agent:{tenantId}:{agentCode}</li>
 *   <li>skill:{tenantId}:{skillCode}</li>
 *   <li>mcp:{serverCode}</li>
 * </ul>
 */
@Slf4j
@Service
public class NacosAiSyncService {

    @Value("${skill-platform.nacos-ai.enabled:false}")
    private boolean enabled;

    @Value("${skill-platform.nacos-ai.server-addr:}")
    private String serverAddr;

    @Value("${skill-platform.nacos-ai.namespace:AGENTGATE_AI}")
    private String namespace;

    @Value("${skill-platform.nacos-ai.group:AGENTGATE}")
    private String group;

    @Value("${skill-platform.nacos-ai.username:nacos}")
    private String username;

    @Value("${skill-platform.nacos-ai.password:nacos}")
    private String password;

    private volatile ConfigService configService;
    private final ExecutorService syncExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "nacos-ai-sync");
        t.setDaemon(true);
        return t;
    });
    private final AtomicLong syncCount = new AtomicLong();
    private final AtomicLong syncErrors = new AtomicLong();

    public boolean isEnabled() {
        return enabled;
    }

    // ------------------------------------------------------------------
    // 同步方法（fire-and-forget 异步）
    // ------------------------------------------------------------------

    /** 同步 Agent 元数据到 Nacos（Agent 登记或更新时调用） */
    public void syncAgent(Agent agent) {
        if (!isEnabled()) return;
        String dataId = "agent:" + agent.getTenantId() + ":" + agent.getAgentCode();
        String content = String.format(
                "{\"agentCode\":\"%s\",\"name\":\"%s\",\"description\":\"%s\","
                + "\"visibility\":\"%s\",\"defaultVersion\":\"%s\","
                + "\"syncSource\":\"Agent Platform\",\"syncedAt\":\"%s\"}",
                j(agent.getAgentCode()), j(agent.getName()),
                j(agent.getDescription()), j(agent.getVisibility()),
                j(agent.getDefaultVersion()),
                LocalDateTime.now().toString());
        publishAsync(dataId, content);
    }

    /** 同步 Skill 元数据到 Nacos（Skill 上传或更新时调用） */
    public void syncSkill(Skill skill) {
        if (!isEnabled()) return;
        String dataId = "skill:" + skill.getTenantId() + ":" + skill.getSkillCode();
        String content = String.format(
                "{\"skillCode\":\"%s\",\"name\":\"%s\",\"kind\":\"%s\","
                + "\"visibility\":\"%s\",\"defaultVersion\":\"%s\","
                + "\"pricingConfig\":%s,"
                + "\"syncSource\":\"Agent Platform\",\"syncedAt\":\"%s\"}",
                j(skill.getSkillCode()), j(skill.getName()),
                j(skill.getKind()), j(skill.getVisibility()),
                j(skill.getDefaultVersion()),
                skill.getPricingConfig() == null ? "{}" : skill.getPricingConfig(),
                LocalDateTime.now().toString());
        publishAsync(dataId, content);
    }

    /** 同步 MCP Server 元数据到 Nacos（MCP 登记或刷新时调用） */
    public void syncMcpServer(McpServer server) {
        if (!isEnabled()) return;
        String dataId = "mcp:" + server.getServerCode();
        String content = String.format(
                "{\"serverCode\":\"%s\",\"name\":\"%s\",\"description\":\"%s\","
                + "\"endpointOverride\":\"%s\",\"nacosServiceName\":\"%s\","
                + "\"status\":%d,\"healthStatus\":\"%s\","
                + "\"syncSource\":\"Agent Platform\",\"syncedAt\":\"%s\"}",
                j(server.getServerCode()), j(server.getName()),
                j(server.getDescription()),
                j(server.getEndpointOverride()), j(server.getNacosServiceName()),
                server.getStatus() == null ? 1 : server.getStatus(),
                j(server.getHealthStatus()),
                LocalDateTime.now().toString());
        publishAsync(dataId, content);
    }

    /** 从 Nacos 删除（Agent/Skill/MCP 删除时调用） */
    public void delete(String dataId) {
        if (!isEnabled()) return;
        syncExecutor.submit(() -> {
            try {
                configService().removeConfig(dataId, group);
                log.debug("nacos ai deleted: dataId={}", dataId);
            } catch (Exception e) {
                syncErrors.incrementAndGet();
                log.warn("nacos ai delete failed: dataId={}, error={}", dataId, e.getMessage());
            }
        });
    }

    public long syncCount() { return syncCount.get(); }
    public long syncErrors() { return syncErrors.get(); }

    // ------------------------------------------------------------------
    // internals
    // ------------------------------------------------------------------

    private void publishAsync(String dataId, String content) {
        syncExecutor.submit(() -> {
            try {
                configService().publishConfig(dataId, group, content);
                syncCount.incrementAndGet();
                log.debug("nacos ai synced: dataId={}", dataId);
            } catch (Exception e) {
                syncErrors.incrementAndGet();
                log.warn("nacos ai sync failed: dataId={}, error={}", dataId, e.getMessage());
            }
        });
    }

    private synchronized ConfigService configService() throws Exception {
        if (configService == null) {
            Properties props = new Properties();
            props.setProperty(PropertyKeyConst.SERVER_ADDR, serverAddr);
            props.setProperty(PropertyKeyConst.NAMESPACE, namespace);
            props.setProperty(PropertyKeyConst.USERNAME, username);
            props.setProperty(PropertyKeyConst.PASSWORD, password);
            configService = NacosFactory.createConfigService(props);
            log.info("nacos ai config service initialized: server={}, namespace={}",
                    serverAddr, namespace);
        }
        return configService;
    }

    /** JSON 字符串转义 */
    private static String j(String text) {
        if (text == null) return "";
        return text.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    @PreDestroy
    public void shutdown() {
        syncExecutor.shutdownNow();
    }
}
