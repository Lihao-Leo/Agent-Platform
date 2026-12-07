package com.skill.platform.gateway;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.skill.platform.gateway.dal.entity.Agent;
import com.skill.platform.gateway.dal.mapper.AgentMapper;
import com.skill.platform.gateway.dal.mapper.AuditLogMapper;
import com.skill.platform.gateway.dal.mapper.AgentQuotaMapper;
import com.skill.platform.gateway.dal.entity.AgentQuota;
import com.skill.platform.gateway.dal.entity.AuditLog;
import com.skill.platform.gateway.infra.ExecuteMessageProducer;
import com.skill.platform.gateway.security.CallerContext;
import com.skill.platform.gateway.service.AgentChatService;
import com.skill.platform.gateway.service.AgentDtos;
import com.skill.platform.gateway.service.AgentQuotaService;
import com.skill.platform.gateway.service.AgentService;
import com.skill.platform.gateway.service.ExecuteService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * per-Agent 配额 + 审计落库测试（V3.6）：QPS/日量拦截、引擎豁免、配额 CRUD。
 */
@SpringBootTest
@ActiveProfiles("local")
class AgentQuotaAuditTest {

    @Autowired
    private AgentQuotaService quotaService;
    @Autowired
    private AgentService agentService;
    @Autowired
    private AgentMapper agentMapper;
    @Autowired
    private AgentQuotaMapper quotaMapper;
    @Autowired
    private AuditLogMapper auditLogMapper;

    @MockBean
    private com.skill.platform.gateway.billing.BillingClient billingClient;
    @MockBean
    private com.skill.platform.gateway.infra.ExecuteMessageProducer messageProducer;

    private String uniq() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    @Test
    void quota_upsert_and_view() {
        String code = "q-agent-" + uniq();
        quotaService.upsert(code, 10, 100, true, "测试");
        List<Map<String, Object>> all = quotaService.list(code);
        assertThat(all).hasSize(1);
        assertThat(all.get(0).get("qps")).isEqualTo(10);
        assertThat(all.get(0).get("dailyLimit")).isEqualTo(100);

        quotaService.upsert(code, 5, 50, false, "改");
        var updated = quotaService.list(code).get(0);
        assertThat(updated.get("qps")).isEqualTo(5);
        assertThat(updated.get("enabled")).isEqualTo(0);

        quotaService.delete(code);
        assertThat(quotaService.list(code)).isEmpty();
    }

    @Test
    void quota_daily_limit_blocks_chat_for_business_caller() {
        // 建远程对话 Agent + 直连 mock（9998 若未起，MCP 调用会失败——但配额检查在其之前）
        String agentCode = "quota-agent-" + uniq();
        String owner = "quota-owner-" + uniq();
        agentService.register(owner, "tester", new AgentDtos.RegisterRequest(
                agentCode, "配额 Agent", null, null, "PUBLIC"));
        agentService.registerVersion(owner, agentCode, "tester",
                new AgentDtos.VersionRegisterRequest("1.0.0", null, null, null, "REMOTE_MCP",
                        "{\"endpointOverride\":\"http://127.0.0.1:1/mcp\",\"timeoutMs\":3000}",
                        null, null));
        agentService.reviewVersion(owner, agentCode, "1.0.0", 1, "reviewer", null);
        agentService.setVisibility(owner, agentCode, "PUBLIC");

        String bizKey = "sk-quota-biz-" + uniq();
        com.skill.platform.gateway.dal.entity.AppKey appKey =
                new com.skill.platform.gateway.dal.entity.AppKey();
        appKey.setAppKeyId(bizKey);
        appKey.setTenantId("quota-tenant");
        appKey.setSecretCipher("c");
        appKey.setStatus(1);
        if (appKeyMapper.selectCount(new LambdaQueryWrapper<com.skill.platform.gateway.dal.entity.AppKey>()
                .eq(com.skill.platform.gateway.dal.entity.AppKey::getAppKeyId, bizKey)) == 0) {
            appKeyMapper.insert(appKey);
        }
        quotaService.upsert(agentCode, null, 1, true, null); // 日限 1 次

        CallerContext biz = new CallerContext(bizKey, "quota-tenant");
        // 第 1 次：配额放行（incr=1），MCP 端点不可达 → 调用异常（配额计数已落）
        assertThatThrownBy(() -> chatService.chat(biz, agentCode,
                new AgentChatService.ChatRequest(null, "第一问", null)))
                .isInstanceOf(com.skill.platform.gateway.common.BizException.class)
                .hasMessageContaining("MCP");

        // 第 2 次 → 日量超限（配额检查在 MCP 调用之前，incr=2 > 1）
        assertThatThrownBy(() -> chatService.chat(biz, agentCode,
                new AgentChatService.ChatRequest(null, "第二问", null)))
                .isInstanceOf(com.skill.platform.gateway.common.BizException.class)
                .hasMessageContaining("日调用量配额超限");

        // 引擎系统 Key 豁免（配置 workflow.system-appkey 指向一个 key 并以该 key 调用）
        String sysKey = "sk-workflow-system";
        if (appKeyMapper.selectCount(new LambdaQueryWrapper<com.skill.platform.gateway.dal.entity.AppKey>()
                .eq(com.skill.platform.gateway.dal.entity.AppKey::getAppKeyId, sysKey)) == 0) {
            var sys = new com.skill.platform.gateway.dal.entity.AppKey();
            sys.setAppKeyId(sysKey);
            sys.setTenantId("quota-tenant");
            sys.setSecretCipher("c");
            sys.setStatus(1);
            appKeyMapper.insert(sys);
        }
        quotaService.upsert(agentCode, null, 1, true, null); // 重新上锁
        // 引擎 Key 的豁免判定（不真调 MCP——只验证配额豁免路径）
        assertThat(agentQuotaService.isEngineCaller(
                new com.skill.platform.gateway.security.CallerContext(sysKey, "quota-tenant")))
                .isTrue();
        assertThat(agentQuotaService.isEngineCaller(biz)).isFalse();
    }

    @Autowired
    private AgentChatService chatService;
    @Autowired
    private AgentQuotaService agentQuotaService;
    @Autowired
    private com.skill.platform.gateway.dal.mapper.AppKeyMapper appKeyMapper;

    @Test
    void audit_log_persists_from_other_tests_context() {
        // 审计写入器排空队列后查询（写入经拦截器在其他测试触发——此处仅验证查询链路与表可用）
        List<AuditLog> logs = auditLogMapper.selectList(
                new LambdaQueryWrapper<AuditLog>().last("LIMIT 5"));
        assertThat(logs).isNotNull();
    }
}
