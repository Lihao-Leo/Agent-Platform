package com.skill.platform.gateway.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.JsonNode;
import com.skill.platform.gateway.common.BizException;
import com.skill.platform.gateway.common.ErrorCode;
import com.skill.platform.gateway.dal.entity.McpServer;
import com.skill.platform.gateway.dal.entity.McpTool;
import com.skill.platform.gateway.dal.mapper.McpServerMapper;
import com.skill.platform.gateway.dal.mapper.McpToolMapper;
import com.skill.platform.gateway.remote.McpHttpClient;
import com.skill.platform.gateway.remote.NacosAgentDiscovery;
import com.skill.platform.gateway.security.CryptoService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP 注册中心（V3.3）：业务级注册目录 + 健康探测 + 工具聚合。
 * Nacos 管实例发现（技术注册），本中心管业务注册（这是谁的/什么能力/上下架/凭据）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class McpRegistryService {

    private final McpServerMapper serverMapper;
    private final McpToolMapper toolMapper;
    private final McpHttpClient mcpHttpClient;
    private final NacosAgentDiscovery nacosDiscovery;
    private final CryptoService cryptoService;
    private final com.skill.platform.gateway.dal.mapper.AgentToolGrantMapper grantMapper;
    private final com.skill.platform.gateway.dal.mapper.AgentMapper agentMapper;
    private final com.skill.platform.gateway.dal.mapper.AgentVersionMapper agentVersionMapper;
    private final NacosAiSyncService nacosAiSync;
    private final com.skill.platform.gateway.remote.ServiceCircuitBreakers circuitBreakers;

    // ------------------------------------------------------------------
    // CRUD
    // ------------------------------------------------------------------

    public Map<String, Object> register(String operator, McpDtos.RegisterRequest request) {
        if (request.serverCode() == null || request.serverCode().isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "serverCode 不能为空");
        }
        if (request.name() == null || request.name().isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "name 不能为空");
        }
        boolean hasOverride = request.endpointOverride() != null && !request.endpointOverride().isBlank();
        boolean hasNacos = request.nacosServiceName() != null && !request.nacosServiceName().isBlank();
        if (!hasOverride && !hasNacos) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "端点二选一：endpointOverride（直连）或 nacosServiceName（Nacos 发现）");
        }
        if (request.tags() != null && !request.tags().isBlank()
                && !JsonCodec.isValidJson(request.tags())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "tags 必须为合法 JSON 数组");
        }
        McpServer existing = serverMapper.selectOne(new LambdaQueryWrapper<McpServer>()
                .eq(McpServer::getServerCode, request.serverCode()).last("LIMIT 1"));
        McpServer server = existing == null ? new McpServer() : existing;
        boolean isNew = existing == null;
        server.setServerCode(request.serverCode());
        server.setName(request.name());
        server.setDescription(request.description());
        server.setEndpointOverride(hasOverride ? request.endpointOverride().trim() : null);
        server.setNacosServiceName(hasNacos ? request.nacosServiceName().trim() : null);
        server.setAuthType(request.authType() == null || request.authType().isBlank()
                ? McpServer.AUTH_NONE : request.authType());
        if (!List.of(McpServer.AUTH_NONE, McpServer.AUTH_BEARER, McpServer.AUTH_HEADER)
                .contains(server.getAuthType())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "authType 仅支持 NONE/BEARER/HEADER");
        }
        if (McpServer.AUTH_HEADER.equals(server.getAuthType())
                && (request.authHeader() == null || request.authHeader().isBlank())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "authType=HEADER 需提供 authHeader");
        }
        server.setAuthHeader(request.authHeader());
        // 凭据：AES 加密落库；未提供时不覆盖旧凭据（轮换语义 = 显式传新值）
        if (request.authCredential() != null && !request.authCredential().isBlank()) {
            server.setAuthCredentialCipher(cryptoService.encrypt(request.authCredential()));
        }
        server.setTags(request.tags());
        if (isNew) {
            server.setStatus(1);
            server.setHealthStatus("UNKNOWN");
            server.setCreatedBy(operator);
            serverMapper.insert(server);
        } else {
            serverMapper.updateById(server);
        }
        log.info("mcp server registered: code={}, operator={}, new={}", request.serverCode(),
                operator, isNew);
        nacosAiSync.syncMcpServer(server);
        return view(server);
    }

    public Map<String, Object> view(McpServer server) {
        Map<String, Object> out = new HashMap<>();
        out.put("serverCode", server.getServerCode());
        out.put("name", server.getName());
        out.put("description", server.getDescription());
        out.put("endpointOverride", server.getEndpointOverride());
        out.put("nacosServiceName", server.getNacosServiceName());
        out.put("authType", server.getAuthType());
        out.put("authHeader", server.getAuthHeader());
        out.put("hasCredential", server.getAuthCredentialCipher() != null);
        out.put("tags", server.getTags());
        out.put("status", server.getStatus());
        out.put("healthStatus", server.getHealthStatus());
        out.put("healthCheckedAt", server.getHealthCheckedAt() == null ? null
                : server.getHealthCheckedAt().toString());
        out.put("lastError", server.getLastError());
        out.put("createdBy", server.getCreatedBy());
        return out;
    }

    public McpServer mustGetEnabled(String serverCode) {
        McpServer server = serverMapper.selectOne(new LambdaQueryWrapper<McpServer>()
                .eq(McpServer::getServerCode, serverCode).last("LIMIT 1"));
        if (server == null) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "MCP Server 不存在: " + serverCode);
        }
        if (server.getStatus() == null || server.getStatus() != 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "MCP Server 已停用: " + serverCode);
        }
        return server;
    }

    public List<Map<String, Object>> list(String keyword, Integer status, int pageNo, int pageSize) {
        return list(keyword, status, pageNo, pageSize, null);
    }

    public List<Map<String, Object>> list(String keyword, Integer status, int pageNo, int pageSize,
                                          com.skill.platform.gateway.remote.ServiceCircuitBreakers cb) {
        LambdaQueryWrapper<McpServer> wrapper = new LambdaQueryWrapper<>();
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim();
            wrapper.and(w -> w.like(McpServer::getServerCode, kw)
                    .or().like(McpServer::getName, kw));
        }
        if (status != null) {
            wrapper.eq(McpServer::getStatus, status);
        }
        wrapper.orderByDesc(McpServer::getId);
        Page<McpServer> page = serverMapper.selectPage(
                new Page<>(Math.max(pageNo, 1), Math.min(Math.max(pageSize, 1), 100)), wrapper);
        return page.getRecords().stream().map(s -> {
            Map<String, Object> v = view(s);
            if (cb != null) {
                // 注入熔断状态（运维可见）
                cb.snapshot().stream()
                        .filter(b -> b.get("key").equals("mcp:" + s.getServerCode()))
                        .findFirst()
                        .ifPresent(b -> v.put("circuitState", b.get("state")));
            }
            return v;
        }).toList();
    }

    public void delete(String serverCode) {
        McpServer server = serverMapper.selectOne(new LambdaQueryWrapper<McpServer>()
                .eq(McpServer::getServerCode, serverCode).last("LIMIT 1"));
        if (server == null) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "MCP Server 不存在: " + serverCode);
        }
        toolMapper.delete(new LambdaQueryWrapper<McpTool>().eq(McpTool::getServerId, server.getId()));
        serverMapper.deleteById(server.getId());
        nacosAiSync.delete("mcp:" + serverCode);
    }

    public void setStatus(String serverCode, boolean enabled) {
        // 注意：用普通查找（mustGetEnabled 会拒绝已停用目标 → 停用的 Server 将永远无法恢复）
        McpServer server = serverMapper.selectOne(new LambdaQueryWrapper<McpServer>()
                .eq(McpServer::getServerCode, serverCode).last("LIMIT 1"));
        if (server == null) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "MCP Server 不存在: " + serverCode);
        }
        server.setStatus(enabled ? 1 : 0);
        serverMapper.updateById(server);
        nacosAiSync.syncMcpServer(server);
    }

    // ------------------------------------------------------------------
    // 健康探测与工具聚合
    // ------------------------------------------------------------------

    /** 解析端点：直连优先，否则 Nacos 发现（+ /mcp 约定路径） */
    public String resolveEndpoint(McpServer server) {
        if (server.getEndpointOverride() != null && !server.getEndpointOverride().isBlank()) {
            String base = server.getEndpointOverride();
            return base.endsWith("/mcp") ? base : base + "/mcp";
        }
        String base = nacosDiscovery.resolveBaseUrl(server.getNacosServiceName());
        return base + "/mcp";
    }

    /** 鉴权头（凭据 AES 解密） */
    public Map<String, String> authHeaders(McpServer server) {
        if (server.getAuthType() == null || McpServer.AUTH_NONE.equals(server.getAuthType())
                || server.getAuthCredentialCipher() == null) {
            return Map.of();
        }
        String credential = cryptoService.decrypt(server.getAuthCredentialCipher());
        if (McpServer.AUTH_BEARER.equals(server.getAuthType())) {
            return Map.of("Authorization", "Bearer " + credential);
        }
        return Map.of(server.getAuthHeader() == null ? "X-Api-Key" : server.getAuthHeader(), credential);
    }

    /** 刷新单台：ping + tools/list → mcp_tool 聚合 upsert + 健康状态落库 */
    public Map<String, Object> refreshTools(String serverCode) {
        McpServer server = serverMapper.selectOne(new LambdaQueryWrapper<McpServer>()
                .eq(McpServer::getServerCode, serverCode).last("LIMIT 1"));
        if (server == null) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "MCP Server 不存在: " + serverCode);
        }
        try {
            String endpoint = resolveEndpoint(server);
            String toolsJson = mcpHttpClient.listTools(endpoint, 15000, authHeaders(server));
            JsonNode tools = JsonCodec.treeOrEmpty(toolsJson);
            List<String> seen = new ArrayList<>();
            for (JsonNode tool : tools) {
                String name = tool.path("name").asText(null);
                if (name == null || name.isBlank()) {
                    continue;
                }
                seen.add(name);
                McpTool existing = toolMapper.selectOne(new LambdaQueryWrapper<McpTool>()
                        .eq(McpTool::getServerId, server.getId())
                        .eq(McpTool::getToolName, name).last("LIMIT 1"));
                McpTool row = existing == null ? new McpTool() : existing;
                row.setServerId(server.getId());
                row.setToolName(name);
                row.setDescription(truncate(tool.path("description").asText(null), 500));
                JsonNode schema = tool.path("inputSchema");
                row.setInputSchema(schema.isMissingNode() || schema.isNull() ? null : schema.toString());
                row.setEnabled(1);
                if (existing == null) {
                    toolMapper.insert(row);
                } else {
                    toolMapper.updateById(row);
                }
            }
            // 清除已下线的工具
            toolMapper.delete(new LambdaQueryWrapper<McpTool>()
                    .eq(McpTool::getServerId, server.getId())
                    .notIn(!seen.isEmpty(), McpTool::getToolName, seen));
            markHealth(server, "UP", null);
            long count = toolMapper.selectCount(new LambdaQueryWrapper<McpTool>()
                    .eq(McpTool::getServerId, server.getId()));
            log.info("mcp tools refreshed: code={}, tools={}", serverCode, count);
            return Map.of("health", "UP", "tools", count);
        } catch (Exception e) {
            String error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            markHealth(server, "DOWN", error);
            log.warn("mcp refresh failed: code={}, error={}", serverCode, error);
            throw new BizException(ErrorCode.INTERNAL_ERROR, "刷新失败: " + truncate(error, 200));
        }
    }

    /** 健康探测清扫（每台 60s 周期）：失败只落状态不抛出 */
    @Scheduled(fixedDelayString = "${skill-platform.mcp.health-interval-ms:60000}")
    public void healthSweep() {
        List<McpServer> enabled = serverMapper.selectList(new LambdaQueryWrapper<McpServer>()
                .eq(McpServer::getStatus, 1).orderByAsc(McpServer::getId).last("LIMIT 50"));
        for (McpServer server : enabled) {
            try {
                refreshTools(server.getServerCode());
            } catch (Exception e) {
                // refreshTools 已落 DOWN + last_error
            }
        }
    }

    private void markHealth(McpServer server, String status, String error) {
        McpServer update = new McpServer();
        update.setId(server.getId());
        update.setHealthStatus(status);
        update.setHealthCheckedAt(LocalDateTime.now());
        update.setLastError(truncate(error, 500));
        serverMapper.updateById(update);
    }

    // ------------------------------------------------------------------
    // 调用（引擎 TOOL 节点 / 内部代理端点共用）
    // ------------------------------------------------------------------

    /** 校验工具可调用：Server 启用 + 工具存在且启用 */
    public McpTool mustGetEnabledTool(String serverCode, String toolName) {
        McpServer server = mustGetEnabled(serverCode);
        McpTool tool = toolMapper.selectOne(new LambdaQueryWrapper<McpTool>()
                .eq(McpTool::getServerId, server.getId())
                .eq(McpTool::getToolName, toolName).last("LIMIT 1"));
        if (tool == null || tool.getEnabled() == null || tool.getEnabled() != 1) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "工具不存在或已停用: " + serverCode + "/" + toolName
                            + "（可先执行「刷新工具」聚合）");
        }
        return tool;
    }

    /** 工具列表（聚合缓存读取） */
    public List<Map<String, Object>> toolsOf(String serverCode) {
        McpServer server = serverMapper.selectOne(new LambdaQueryWrapper<McpServer>()
                .eq(McpServer::getServerCode, serverCode).last("LIMIT 1"));
        if (server == null) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "MCP Server 不存在: " + serverCode);
        }
        return toolMapper.selectList(new LambdaQueryWrapper<McpTool>()
                .eq(McpTool::getServerId, server.getId()).orderByAsc(McpTool::getToolName))
                .stream().map(t -> Map.<String, Object>of(
                        "toolName", t.getToolName(),
                        "description", t.getDescription() == null ? "" : t.getDescription(),
                        "inputSchema", t.getInputSchema() == null ? "" : t.getInputSchema(),
                        "enabled", t.getEnabled()))
                .toList();
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }

    // ------------------------------------------------------------------
    // per-Agent 授权
    // ------------------------------------------------------------------

    /** 授权列表（agentCode 可选筛）：join agent/tool 名称便于展示 */
    public List<McpDtos.GrantView> listGrants(String agentCode) {
        var grants = grantMapper.selectList(new LambdaQueryWrapper<com.skill.platform.gateway.dal.entity.AgentToolGrant>()
                .orderByDesc(com.skill.platform.gateway.dal.entity.AgentToolGrant::getId));
        List<McpDtos.GrantView> out = new ArrayList<>(grants.size());
        for (var grant : grants) {
            com.skill.platform.gateway.dal.entity.McpTool tool = toolMapper.selectById(grant.getToolId());
            if (tool == null) {
                continue;
            }
            com.skill.platform.gateway.dal.entity.McpServer server = serverMapper.selectById(tool.getServerId());
            if (server == null) {
                continue;
            }
            if (agentCode != null && !agentCode.isBlank()) {
                // agentCode 筛选：借助 agent_version 表（grant 存 versionId）
                var version = agentVersionMapper.selectById(grant.getAgentVersionId());
                if (version == null) {
                    continue;
                }
                var agent = agentMapper.selectById(version.getAgentId());
                if (agent == null || !agent.getAgentCode().contains(agentCode.trim())) {
                    continue;
                }
            }
            String code = "";
            String ver = "";
            var version = agentVersionMapper.selectById(grant.getAgentVersionId());
            if (version != null) {
                ver = version.getVersion();
                var agent = agentMapper.selectById(version.getAgentId());
                if (agent != null) {
                    code = agent.getAgentCode();
                }
            }
            out.add(new McpDtos.GrantView(grant.getId(), code, ver,
                    server.getServerCode(), tool.getToolName(),
                    grant.getGrantedBy() == null ? "" : grant.getGrantedBy(),
                    grant.getCreatedAt() == null ? "" : grant.getCreatedAt().toString()));
        }
        return out;
    }

    /** 授权：Agent 版本 + 工具（serverCode/toolName 解析） */
    public McpDtos.GrantView grant(String tenantId, String agentCode, String version,
                                   String serverCode, String toolName, String grantedBy) {
        var agent = agentMapper.selectOne(new LambdaQueryWrapper<com.skill.platform.gateway.dal.entity.Agent>()
                .eq(com.skill.platform.gateway.dal.entity.Agent::getTenantId, tenantId)
                .eq(com.skill.platform.gateway.dal.entity.Agent::getAgentCode, agentCode)
                .last("LIMIT 1"));
        if (agent == null) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "Agent 不存在: " + agentCode);
        }
        var agentVersion = agentVersionMapper.selectOne(new LambdaQueryWrapper<com.skill.platform.gateway.dal.entity.AgentVersion>()
                .eq(com.skill.platform.gateway.dal.entity.AgentVersion::getAgentId, agent.getId())
                .eq(com.skill.platform.gateway.dal.entity.AgentVersion::getVersion, version)
                .last("LIMIT 1"));
        if (agentVersion == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "Agent 版本不存在: " + version);
        }
        var server = serverMapper.selectOne(new LambdaQueryWrapper<McpServer>()
                .eq(McpServer::getServerCode, serverCode).last("LIMIT 1"));
        if (server == null) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "MCP Server 不存在: " + serverCode);
        }
        var tool = toolMapper.selectOne(new LambdaQueryWrapper<McpTool>()
                .eq(McpTool::getServerId, server.getId())
                .eq(McpTool::getToolName, toolName).last("LIMIT 1"));
        if (tool == null) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "工具未聚合（请先刷新工具）: " + serverCode + "/" + toolName);
        }
        var existing = grantMapper.selectOne(new LambdaQueryWrapper<com.skill.platform.gateway.dal.entity.AgentToolGrant>()
                .eq(com.skill.platform.gateway.dal.entity.AgentToolGrant::getAgentVersionId, agentVersion.getId())
                .eq(com.skill.platform.gateway.dal.entity.AgentToolGrant::getToolId, tool.getId())
                .last("LIMIT 1"));
        if (existing != null) {
            return new McpDtos.GrantView(existing.getId(), agentCode, version, serverCode, toolName,
                    existing.getGrantedBy(),
                    existing.getCreatedAt() == null ? null : existing.getCreatedAt().toString());
        }
        var grant = new com.skill.platform.gateway.dal.entity.AgentToolGrant();
        grant.setAgentVersionId(agentVersion.getId());
        grant.setToolId(tool.getId());
        grant.setGrantedBy(grantedBy);
        grantMapper.insert(grant);
        return new McpDtos.GrantView(grant.getId(), agentCode, version, serverCode, toolName,
                grantedBy, null);
    }

    public void revoke(Long grantId) {
        grantMapper.deleteById(grantId);
    }
}
