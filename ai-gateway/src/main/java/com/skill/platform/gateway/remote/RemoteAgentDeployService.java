package com.skill.platform.gateway.remote;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.skill.platform.gateway.common.BizException;
import com.skill.platform.gateway.common.ErrorCode;
import com.skill.platform.gateway.dal.entity.Agent;
import com.skill.platform.gateway.dal.entity.AgentVersion;
import com.skill.platform.gateway.dal.mapper.AgentMapper;
import com.skill.platform.gateway.dal.mapper.AgentVersionMapper;
import com.skill.platform.gateway.service.JsonCodec;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * REMOTE_MCP Agent 托管部署清单生成器（V3.8）。
 *
 * <p>定位：业务自持 Agent 由平台「运营代管」进 K8s——代码归属业务方，
 * 隔离与治理标准归平台。本服务按<strong>沙箱 Job 同级加固标准</strong>生成完整
 * K8s 清单（Namespace / Secret 引用 / Deployment / Service / NetworkPolicy /
 * ResourceQuota），运维 kubectl apply 或接 GitOps；部署动作走管理面 API 自动入审计。
 *
 * <p>加固标准（与 skill-worker sandbox Job 一致，see adapters/k8s.py）：
 * runAsNonRoot / readOnlyRootFilesystem / allowPrivilegeEscalation=false /
 * capabilities drop ALL / seccomp RuntimeDefault / resources limits=requests /
 * 专用命名空间 PodSecurity enforce=restricted / 默认拒绝网络策略。
 *
 * <p>安全约定：共享密钥永不出现在清单明文——占位符由运维侧注入（ Secret 创建与
 * 清单应用分离），平台密钥只存 K8s Secret。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RemoteAgentDeployService {

    /** 平台→Agent 信任边界的共享密钥，经 K8s Secret 注入（清单内只放占位符） */
    public static final String TOKEN_PLACEHOLDER = "REPLACE_WITH_PLATFORM_INTERNAL_TOKEN";

    private final AgentMapper agentMapper;
    private final AgentVersionMapper agentVersionMapper;

    /** 生成托管部署清单（YAML 多文档）。 */
    public String manifest(String tenantId, String agentCode, String version) {
        Agent agent = agentMapper.selectOne(new LambdaQueryWrapper<Agent>()
                .eq(Agent::getTenantId, tenantId)
                .eq(Agent::getAgentCode, agentCode)
                .last("LIMIT 1"));
        if (agent == null) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "Agent 不存在: " + agentCode);
        }
        AgentVersion av = agentVersionMapper.selectOne(new LambdaQueryWrapper<AgentVersion>()
                .eq(AgentVersion::getAgentId, agent.getId())
                .eq(AgentVersion::getVersion, version)
                .last("LIMIT 1"));
        if (av == null) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "Agent 版本不存在: " + version);
        }
        if (!AgentVersion.RUNTIME_REMOTE_MCP.equals(av.getRuntimeType())) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "托管部署仅适用于 REMOTE_MCP 运行时（SANDBOX 由平台沙箱 Job 承载）");
        }
        JsonNode config = JsonCodec.treeOrEmpty(av.getConfig());
        JsonNode deployment = config.path("deployment");
        if (!deployment.path("managed").asBoolean(false)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "该版本未启用托管部署（config.deployment.managed=true）"
                            + "——自持部署请走业务方发布管线");
        }
        String serviceName = config.path("serviceName").asText("mcp-agent-" + agentCode);
        String tool = config.path("tool").asText("");
        return renderYaml(buildDocuments(agentCode, tenantId, av.getVersion(), deployment,
                serviceName, tool));
    }

    // ------------------------------------------------------------------
    // 清单组装
    // ------------------------------------------------------------------

    private List<Map<String, Object>> buildDocuments(String agentCode, String tenantId,
                                                     String version, JsonNode deployment,
                                                     String serviceName, String tool) {
        String image = deployment.path("image").asText();
        int replicas = deployment.path("replicas").asInt(1);
        int port = deployment.path("port").asInt(8302);
        String cpu = deployment.path("cpu").asText("500m");
        String memory = deployment.path("memory").asText("512Mi");
        String ns = dnsName("ag-" + tenantId + "-" + agentCode);
        String app = dnsName("mcp-agent-" + agentCode);

        List<Map<String, Object>> docs = new ArrayList<>();

        // ① 命名空间：PodSecurity restricted 强制（与沙箱同级基线）
        Map<String, Object> nsMeta = meta(ns, Map.of(
                "ag.agent-platform/tenant", safe(tenantId),
                "ag.agent-platform/agent", safe(agentCode),
                "pod-security.kubernetes.io/enforce", "restricted",
                "pod-security.kubernetes.io/audit", "restricted",
                "pod-security.kubernetes.io/warn", "restricted"));
        docs.add(doc("Namespace", nsMeta, Map.of()));

        // ② 共享密钥（占位符——真实值由运维注入，不进清单/Git）
        Map<String, Object> secretData = new LinkedHashMap<>();
        secretData.put("AGENT_PLATFORM_TOKEN", TOKEN_PLACEHOLDER);
        secretData.put("NACOS_IDENTITY_VALUE", TOKEN_PLACEHOLDER);
        docs.add(doc("Secret", meta("agent-platform-token", ns,
                        Map.of("ag.agent-platform/managed", "true")),
                Map.of("type", "Opaque", "stringData", secretData)));

        // ③ Deployment：沙箱级加固 + SDK 环境变量（信任边界/遥测/Nacos 注册）
        Map<String, Object> podSpec = new LinkedHashMap<>();
        podSpec.put("serviceAccountName", "default");
        podSpec.put("restartPolicy", "Always");
        podSpec.put("terminationGracePeriodSeconds", 10);
        podSpec.put("securityContext", Map.of("runAsNonRoot", true, "seccompProfile",
                Map.of("type", "RuntimeDefault")));
        List<Map<String, Object>> env = new ArrayList<>();
        env.add(envPlain("AGENT_CODE", safe(agentCode)));
        env.add(envPlain("AGENT_VERSION", safe(version)));
        env.add(envPlain("AGENT_PLATFORM_BASE_URL", "http://ai-gateway.platform.svc:8888"));
        env.add(envPlain("NACOS_ADDR", "${NACOS_ADDR}"));              // GitOps 变量注入
        env.add(envSecret("AGENT_PLATFORM_TOKEN", "agent-platform-token"));
        env.add(envSecret("NACOS_IDENTITY_VALUE", "agent-platform-token"));
        if (deployment.path("env").isObject()) {
            deployment.path("env").fields().forEachRemaining(e ->
                    env.add(envPlain(safe(e.getKey()), e.getValue().asText())));
        }
        podSpec.put("env", env);
        List<Map<String, Object>> volumes = new ArrayList<>();
        volumes.add(Map.of("name", "tmp", "emptyDir", Map.of()));
        podSpec.put("volumes", volumes);
        podSpec.put("containers", List.of(container(app, image, port, cpu, memory, env, volumes)));

        Map<String, Object> deploySpec = new LinkedHashMap<>();
        deploySpec.put("replicas", replicas);
        deploySpec.put("selector", Map.of("matchLabels", Map.of("app", app)));
        deploySpec.put("template", Map.of(
                "metadata", Map.of("labels", labels(app, tenantId, agentCode)),
                "spec", podSpec));
        docs.add(doc("Deployment", meta(app + "-deploy", ns,
                        labels(app, tenantId, agentCode)), deploySpec));

        // ④ Service（SDK 直注册 Pod IP 到 Nacos，Service 为辅助访问入口）
        Map<String, Object> svcSpec = new LinkedHashMap<>();
        svcSpec.put("selector", Map.of("app", app));
        svcSpec.put("ports", List.of(Map.of("name", "mcp", "port", port, "targetPort", port)));
        docs.add(doc("Service", meta(app, ns, Map.of("app", app)), svcSpec));

        // ⑤ NetworkPolicy：默认拒绝，仅放行平台网关入站 + DNS/Nacos 出站 + 声明式出网白名单
        docs.add(doc("NetworkPolicy", meta("default-deny-except-platform", ns,
                Map.of()), networkPolicy(app, port, deployment)));

        // ⑥ ResourceQuota：命名空间资源硬顶（防失控）
        docs.add(doc("ResourceQuota", meta("agent-quota", ns, Map.of()),
                Map.of("hard", Map.of(
                        "pods", String.valueOf(Math.max(replicas, 1) * 2),
                        "limits.cpu", "4", "limits.memory", "8Gi",
                        "requests.cpu", "4", "requests.memory", "8Gi"))));

        log.info("deployment manifest generated: tenant={}, agent={}, version={}, ns={}",
                tenantId, agentCode, version, ns);
        return docs;
    }

    private Map<String, Object> container(String name, String image, int port,
                                          String cpu, String memory,
                                          List<Map<String, Object>> env,
                                          List<Map<String, Object>> volumes) {
        List<Map<String, Object>> mounts = new ArrayList<>();
        for (Map<String, Object> v : volumes) {
            mounts.add(Map.of("name", v.get("name"), "mountPath", "/tmp"));
        }
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("name", name);
        c.put("image", image);
        c.put("ports", List.of(Map.of("containerPort", port)));
        c.put("env", env);
        c.put("resources", Map.of(
                "limits", Map.of("cpu", cpu, "memory", memory),
                "requests", Map.of("cpu", cpu, "memory", memory)));
        // 沙箱级加固（与 skill-worker sandbox Job 完全一致）
        c.put("securityContext", Map.of(
                "runAsNonRoot", true,
                "readOnlyRootFilesystem", true,
                "allowPrivilegeEscalation", false,
                "capabilities", Map.of("drop", List.of("ALL")),
                "seccompProfile", Map.of("type", "RuntimeDefault")));
        c.put("volumeMounts", mounts);
        // SDK 统一健康探针（agentgate-sdk 宿主服务均实现 /health）
        c.put("readinessProbe", probe(port));
        c.put("livenessProbe", probe(port));
        return c;
    }

    private Map<String, Object> probe(int port) {
        return Map.of("httpGet", Map.of("path", "/health", "port", port),
                "initialDelaySeconds", 5, "periodSeconds", 10, "failureThreshold", 3);
    }

    /** 默认拒绝 + 白名单：入站仅平台网关命名空间；出站 DNS/Nacos/声明式白名单。 */
    private Map<String, Object> networkPolicy(String app, int port, JsonNode deployment) {
        Map<String, Object> ingressRule = Map.of("from", List.of(Map.of(
                        "namespaceSelector", Map.of("matchLabels",
                                Map.of("ag.agent-platform/role", "gateway")))),
                "ports", List.of(Map.of("protocol", "TCP", "port", port)));

        List<Map<String, Object>> egressRules = new ArrayList<>();
        egressRules.add(Map.of("to", List.of(Map.of("namespaceSelector",
                        Map.of("matchLabels", Map.of("kubernetes.io/metadata.name", "kube-system")))),
                "ports", List.of(Map.of("protocol", "UDP", "port", 53),
                        Map.of("protocol", "TCP", "port", 53))));
        egressRules.add(Map.of("to", List.of(Map.of("namespaceSelector",
                        Map.of("matchLabels", Map.of("ag.agent-platform/role", "infra")))),
                "ports", List.of(Map.of("protocol", "TCP", "port", 8848),
                        Map.of("protocol", "TCP", "port", 9848))));
        if (deployment.path("egressCidrs").isArray()) {
            for (JsonNode e : deployment.path("egressCidrs")) {
                String cidr = e.path("cidr").asText(null);
                if (cidr == null || cidr.isBlank()) {
                    continue;
                }
                Map<String, Object> portRule = e.has("port")
                        ? Map.of("protocol", "TCP", "port", e.path("port").asInt())
                        : Map.of();
                egressRules.add(Map.of("to", List.of(Map.of("ipBlock", Map.of("cidr", cidr))),
                        "ports", List.of(portRule)));
            }
        }
        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("podSelector", Map.of("matchLabels", Map.of("app", app)));
        spec.put("policyTypes", List.of("Ingress", "Egress"));
        spec.put("ingress", List.of(ingressRule));
        spec.put("egress", egressRules);
        return spec;
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private Map<String, Object> doc(String kind, Map<String, Object> metadata,
                                    Map<String, Object> spec) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("apiVersion", apiVersionOf(kind));
        m.put("kind", kind);
        m.put("metadata", metadata);
        m.put("spec", spec);
        return m;
    }

    private String apiVersionOf(String kind) {
        return switch (kind) {
            case "Deployment" -> "apps/v1";
            case "NetworkPolicy", "Secret", "Service", "ResourceQuota", "Namespace" -> "v1";
            default -> "v1";
        };
    }

    private Map<String, Object> meta(String name, String namespace, Map<String, String> labels) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        if (namespace != null && !namespace.isBlank()) {
            m.put("namespace", namespace);
        }
        if (labels != null && !labels.isEmpty()) {
            m.put("labels", labels);
        }
        return m;
    }

    private Map<String, Object> meta(String name, Map<String, String> labels) {
        return meta(name, null, labels);
    }

    private Map<String, String> labels(String app, String tenantId, String agentCode) {
        Map<String, String> l = new LinkedHashMap<>();
        l.put("app", app);
        l.put("ag.agent-platform/managed", "true");
        l.put("ag.agent-platform/tenant", safe(tenantId));
        l.put("ag.agent-platform/agent", safe(agentCode));
        return l;
    }

    private Map<String, Object> envPlain(String name, String value) {
        return Map.of("name", name, "value", value);
    }

    private Map<String, Object> envSecret(String name, String secretName) {
        return Map.of("name", name, "valueFrom", Map.of("secretKeyRef",
                Map.of("name", secretName, "key", name)));
    }

    private String renderYaml(List<Map<String, Object>> docs) {
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        options.setPrettyFlow(true);
        Yaml yaml = new Yaml(options);
        StringBuilder sb = new StringBuilder();
        sb.append("# AgentGate 托管部署清单（沙箱级隔离标准）——生成于管理面，应用前：\n");
        sb.append("#   1) kubectl create secret 的两个密钥值替换占位符（与平台 REMOTE_AGENT_INTERNAL_TOKEN 同源）\n");
        sb.append("#   2) 平台网关命名空间打标：kubectl label ns <gateway-ns> ag.agent-platform/role=gateway\n");
        sb.append("#   3) 基础设施命名空间打标：kubectl label ns <nacos-ns> ag.agent-platform/role=infra\n");
        for (Map<String, Object> d : docs) {
            sb.append("---\n").append(yaml.dump(d));
        }
        return sb.toString();
    }

    /** DNS-1123 子域名安全化（小写、非法字符转 -、截断 63） */
    private String dnsName(String raw) {
        String s = raw.toLowerCase().replaceAll("[^a-z0-9-]+", "-");
        s = s.replaceAll("^-+|-+$", "");
        return s.length() > 63 ? s.substring(0, 63) : s;
    }

    private String safe(String raw) {
        return raw == null ? "" : raw.replaceAll("[^a-zA-Z0-9._-]", "-");
    }
}
