package com.skill.platform.gateway.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.skill.platform.gateway.common.BizException;
import com.skill.platform.gateway.common.ErrorCode;
import com.skill.platform.gateway.dal.entity.AgentQuota;
import com.skill.platform.gateway.dal.mapper.AgentQuotaMapper;
import com.skill.platform.gateway.infra.KvStore;
import com.skill.platform.gateway.security.CallerContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * per-Agent 配额（V3.6）：配额链第三层（Key→租户→Agent）。
 *
 * <p>固定窗口计数（KvStore 原子 incr，与 RateLimitService 同构）：
 * QPS = agent:quota:qps:{code}:{epochSec}；日量 = agent:quota:daily:{code}:{yyyyMMdd}。
 * 引擎/评测走系统 Key 时自动豁免（否则自己把自己限死——生产踩坑点）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentQuotaService {

    private final AgentQuotaMapper quotaMapper;
    private final KvStore kv;
    private final com.skill.platform.gateway.service.SysConfigService sysConfigService;

    @org.springframework.beans.factory.annotation.Value(
            "${skill-platform.workflow.system-appkey:sk-workflow-system}")
    private String defaultSystemAppKeyId;

    // ------------------------------------------------------------------
    // 管理面
    // ------------------------------------------------------------------

    public Map<String, Object> upsert(String agentCode, Integer qps, Integer dailyLimit,
                                      boolean enabled, String remark) {
        if (agentCode == null || agentCode.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "agentCode 不能为空");
        }
        AgentQuota quota = quotaMapper.selectOne(new LambdaQueryWrapper<AgentQuota>()
                .eq(AgentQuota::getAgentCode, agentCode).last("LIMIT 1"));
        boolean isNew = quota == null;
        if (isNew) {
            quota = new AgentQuota();
            quota.setAgentCode(agentCode);
        }
        quota.setQps(qps);
        quota.setDailyLimit(dailyLimit);
        quota.setEnabled(enabled ? 1 : 0);
        quota.setRemark(remark);
        if (isNew) {
            quotaMapper.insert(quota);
        } else {
            quotaMapper.updateById(quota);
        }
        return view(quota);
    }

    public List<Map<String, Object>> list(String agentCode) {
        LambdaQueryWrapper<AgentQuota> wrapper = new LambdaQueryWrapper<>();
        if (agentCode != null && !agentCode.isBlank()) {
            wrapper.eq(AgentQuota::getAgentCode, agentCode.trim());
        }
        wrapper.orderByDesc(AgentQuota::getId);
        return quotaMapper.selectList(wrapper).stream().map(this::view).toList();
    }

    public void delete(String agentCode) {
        quotaMapper.delete(new LambdaQueryWrapper<AgentQuota>()
                .eq(AgentQuota::getAgentCode, agentCode));
    }

    public Map<String, Object> view(AgentQuota q) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("agentCode", q.getAgentCode());
        out.put("qps", q.getQps());
        out.put("dailyLimit", q.getDailyLimit());
        out.put("enabled", q.getEnabled());
        out.put("remark", q.getRemark());
        out.put("updatedAt", q.getUpdatedAt() == null ? null : q.getUpdatedAt().toString());
        return out;
    }

    // ------------------------------------------------------------------
    // 校验（chat / execute-for-agent 共用）
    // ------------------------------------------------------------------

    /**
     * 校验 per-Agent 配额：QPS 固定窗口 + 日量；超限抛 42901。
     * 引擎系统调用方自动豁免（引擎/评测自身调用，否则自己把自己限死）。
     */
    public void checkQuota(String agentCode, CallerContext caller) {
        if (isEngineCaller(caller)) {
            return;
        }
        AgentQuota quota = quotaMapper.selectOne(new LambdaQueryWrapper<AgentQuota>()
                .eq(AgentQuota::getAgentCode, agentCode)
                .eq(AgentQuota::getEnabled, 1)
                .last("LIMIT 1"));
        if (quota == null) {
            return; // 未配置即不限
        }
        String day = LocalDate.now().toString();
        if (quota.getQps() != null && quota.getQps() > 0) {
            long epochSec = System.currentTimeMillis() / 1000;
            long hits = kv.incr("agent:quota:qps:" + agentCode + ":" + epochSec,
                    Duration.ofSeconds(2));
            if (hits > quota.getQps()) {
                log.warn("agent qps quota exceeded: agent={}, hits={}, limit={}",
                        agentCode, hits, quota.getQps());
                throw new BizException(ErrorCode.RATE_LIMITED,
                        "Agent QPS 配额超限（" + quota.getQps() + "/s）: " + agentCode);
            }
        }
        if (quota.getDailyLimit() != null && quota.getDailyLimit() > 0) {
            long count = kv.incr("agent:quota:daily:" + agentCode + ":" + day,
                    Duration.ofHours(25));
            if (count > quota.getDailyLimit()) {
                log.warn("agent daily quota exceeded: agent={}, count={}, limit={}",
                        agentCode, count, quota.getDailyLimit());
                throw new BizException(ErrorCode.RATE_LIMITED,
                        "Agent 日调用量配额超限（" + quota.getDailyLimit() + "/日）: " + agentCode);
            }
        }
    }

    /** 是否引擎系统调用方（豁免配额）：sys_config 配置 key 或默认值与调用 AppKey 一致 */
    public boolean isEngineCaller(CallerContext caller) {
        if (caller == null) {
            return true;
        }
        String configured = sysConfigService.get("workflow.system-appkey");
        String keyId = configured == null || configured.isBlank()
                ? defaultSystemAppKeyId : configured.trim();
        return keyId.equals(caller.appKeyId());
    }
}
