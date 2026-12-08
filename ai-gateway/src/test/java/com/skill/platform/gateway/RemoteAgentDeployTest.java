package com.skill.platform.gateway;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.skill.platform.gateway.common.BizException;
import com.skill.platform.gateway.dal.entity.Agent;
import com.skill.platform.gateway.dal.entity.AgentVersion;
import com.skill.platform.gateway.dal.mapper.AgentMapper;
import com.skill.platform.gateway.dal.mapper.AgentVersionMapper;
import com.skill.platform.gateway.remote.RemoteAgentDeployService;
import com.skill.platform.gateway.service.AgentDtos;
import com.skill.platform.gateway.service.AgentDtos.VersionRegisterRequest;
import com.skill.platform.gateway.service.AgentService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * V3.8 托管部署（H2）：REMOTE_MCP Agent 的 K8s 沙箱级隔离清单——
 * 加固标准 / 网络默认拒绝 / 密钥不出明文 / 登记校验。
 */
@SpringBootTest
@ActiveProfiles("local")
class RemoteAgentDeployTest {

    @Autowired
    private AgentService agentService;
    @Autowired
    private RemoteAgentDeployService deployService;
    @Autowired
    private AgentMapper agentMapper;
    @Autowired
    private AgentVersionMapper agentVersionMapper;

    private void registerAgent(String agentCode) {
        agentService.register("admin-console", "admin",
                new AgentDtos.RegisterRequest(agentCode, "托管部署测试", "desc", null, "PUBLIC"));
    }

    private void registerVersion(String agentCode, String config) {
        agentService.registerVersion("admin-console", agentCode, "admin",
                new VersionRegisterRequest("1.0.0", null, null, null,
                        AgentVersion.RUNTIME_REMOTE_MCP, config, null, null));
    }

    @Test
    void manifest_contains_sandbox_grade_hardening() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String agentCode = "deploy-e2e-" + suffix;
        registerAgent(agentCode);
        registerVersion(agentCode, """
                {"serviceName": "mcp-agent-deploy-e2e", "tool": "chat",
                 "deployment": {"managed": true, "image": "reg.example.com/biz/guide-agent:1.3.0",
                   "replicas": 2, "port": 8302, "cpu": "500m", "memory": "512Mi",
                   "egressCidrs": [{"cidr": "10.8.0.0/16", "port": 3306}]}}
                """);
        String yaml = deployService.manifest("admin-console", agentCode, "1.0.0");

        // 沙箱级加固（与 skill-worker sandbox Job 一致）
        assertTrue(yaml.contains("runAsNonRoot: true"), "非 root 运行");
        assertTrue(yaml.contains("readOnlyRootFilesystem: true"), "只读根文件系统");
        assertTrue(yaml.contains("allowPrivilegeEscalation: false"), "禁提权");
        assertTrue(yaml.contains("RuntimeDefault"), "seccomp 默认档");
        assertTrue(yaml.contains("pod-security.kubernetes.io/enforce: restricted"),
                "命名空间 PodSecurity restricted 强制");
        // 网络默认拒绝 + 白名单
        assertTrue(yaml.contains("kind: NetworkPolicy"), "网络策略");
        assertTrue(yaml.contains("policyTypes:"), "Ingress/Egress 双向管控");
        assertTrue(yaml.contains("10.8.0.0/16"), "声明式出网白名单");
        // 命名空间隔离
        assertTrue(yaml.contains("kind: ResourceQuota"), "资源硬顶");
        assertTrue(yaml.contains("kind: Namespace"), "专用命名空间");
        // 密钥不落明文
        assertFalse(yaml.contains("dev-internal-secret"), "无平台密钥明文");
        assertTrue(yaml.contains("secretKeyRef"), "密钥经 Secret 引用");
        // 审计归因元数据（SnakeYAML 对字符串 "true" 会加引号，只断言键）
        assertTrue(yaml.contains("ag.agent-platform/managed"), "平台托管标签");
    }

    @Test
    void managed_without_image_rejected() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String agentCode = "deploy-bad-" + suffix;
        registerAgent(agentCode);
        BizException e = assertThrows(BizException.class, () ->
                registerVersion(agentCode, "{\"deployment\": {\"managed\": true}}"));
        assertEquals(40001, e.errorCode().code());
    }

    @Test
    void managed_rejects_endpoint_override() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String agentCode = "deploy-ovr-" + suffix;
        registerAgent(agentCode);
        BizException e = assertThrows(BizException.class, () ->
                registerVersion(agentCode, "{\"endpointOverride\": \"http://1.2.3.4:8302\","
                        + "\"deployment\": {\"managed\": true,"
                        + "\"image\": \"reg.example.com/x:1\"}}"));
        assertEquals(40001, e.errorCode().code());
    }

    @Test
    void managed_autofills_convention_service_name() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String agentCode = "deploy-auto-" + suffix;
        registerAgent(agentCode);
        registerVersion(agentCode,
                "{\"deployment\": {\"managed\": true, \"image\": \"reg.example.com/biz/x:1\"}}");
        Agent agent = agentMapper.selectOne(new LambdaQueryWrapper<Agent>()
                .eq(Agent::getAgentCode, agentCode).last("LIMIT 1"));
        AgentVersion version = agentVersionMapper.selectOne(
                new LambdaQueryWrapper<AgentVersion>()
                        .eq(AgentVersion::getAgentId, agent.getId()).last("LIMIT 1"));
        assertTrue(version.getConfig().contains("mcp-agent-" + agentCode),
                "服务名按约定自动补全: " + version.getConfig());
    }

    @Test
    void non_managed_version_rejected_for_manifest() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String agentCode = "deploy-self-" + suffix;
        registerAgent(agentCode);
        registerVersion(agentCode, "{\"endpointOverride\": \"http://1.2.3.4:8302\"}");
        BizException e = assertThrows(BizException.class, () ->
                deployService.manifest("admin-console", agentCode, "1.0.0"));
        assertEquals(40001, e.errorCode().code());
    }

    @Test
    void missing_version_rejected_for_manifest() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String agentCode = "deploy-sbx-" + suffix;
        registerAgent(agentCode);
        BizException e = assertThrows(BizException.class, () ->
                deployService.manifest("admin-console", agentCode, "9.9.9"));
        assertEquals(40401, e.errorCode().code());
    }
}
