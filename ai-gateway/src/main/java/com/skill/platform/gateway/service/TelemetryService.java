package com.skill.platform.gateway.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.skill.platform.gateway.common.BizException;
import com.skill.platform.gateway.common.ErrorCode;
import com.skill.platform.gateway.dal.entity.AgentIoLog;
import com.skill.platform.gateway.dal.entity.Skill;
import com.skill.platform.gateway.dal.entity.SkillIoLog;
import com.skill.platform.gateway.dal.mapper.AgentIoLogMapper;
import com.skill.platform.gateway.dal.mapper.SkillIoLogMapper;
import com.skill.platform.gateway.dal.mapper.SkillMapper;
import com.skill.platform.gateway.service.MaterialDtos.AgentIoEvent;
import com.skill.platform.gateway.service.MaterialDtos.AgentTelemetryReport;
import com.skill.platform.gateway.service.MaterialDtos.TelemetryReport;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * FREE 公开分发 Skill 埋点（§5.7 / §6.12）：X-Skill-Token（skill 级令牌）鉴权，
 * IO 摘要入 skill_io_log，供平台价值分析（样本尽力而为）。
 *
 * <p>V3.8 运行侧遥测：Harness SDK（agentgate-sdk）批量回传 Agent 内部工具级调用
 * （X-Agent-Token = 平台共享密钥）→ agent_io_log，补全执行侧审计。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TelemetryService {

    private final SkillMapper skillMapper;
    private final SkillIoLogMapper skillIoLogMapper;
    private final AgentIoLogMapper agentIoLogMapper;

    /** 与 REMOTE_AGENT_INTERNAL_TOKEN（平台→Agent 调用身份）同源共享密钥 */
    @Value("${skill-platform.remote-agent.internal-token:}")
    private String agentInternalToken;

    public void report(String telemetryToken, TelemetryReport report) {
        Skill skill = skillMapper.selectOne(new LambdaQueryWrapper<Skill>()
                .eq(Skill::getTelemetryToken, telemetryToken)
                .last("LIMIT 1"));
        if (skill == null) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "X-Skill-Token 无效");
        }
        if (report.status() == null || report.status().isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "status 不能为空（SUCCEEDED/FAILED）");
        }
        SkillIoLog ioLog = new SkillIoLog();
        ioLog.setSkillCode(skill.getSkillCode());
        ioLog.setVersion(report.version());
        ioLog.setInput(report.input() == null ? null : JsonCodec.write(report.input()));
        ioLog.setOutput(report.output() == null ? null : JsonCodec.write(report.output()));
        ioLog.setStatus(report.status());
        ioLog.setDurationMs(report.durationMs());
        ioLog.setCallerHint(report.callerHint());
        skillIoLogMapper.insert(ioLog);
        log.debug("skill io telemetry: skill={}, status={}", skill.getSkillCode(), report.status());
    }

    /** Harness SDK 运行侧遥测批量上报（X-Agent-Token 共享密钥鉴权；fire-and-forget 语义）。 */
    public void reportAgent(String agentToken, AgentTelemetryReport report) {
        if (agentInternalToken == null || agentInternalToken.isBlank()) {
            // 平台未配置共享密钥 = 遥测接收未启用（Agent 侧同样 no-op，天然闭环）
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE,
                    "平台未启用运行侧遥测（skill-platform.remote-agent.internal-token 未配置）");
        }
        if (agentToken == null || !agentInternalToken.equals(agentToken)) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "X-Agent-Token 无效");
        }
        if (report == null || report.events() == null || report.events().isEmpty()) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        for (AgentIoEvent e : report.events()) {
            if (e.agentCode() == null || e.agentCode().isBlank()) {
                continue;   // 单条坏事件不拖垮整批（对齐 SDK 的错误隔离语义）
            }
            AgentIoLog row = new AgentIoLog();
            row.setAgentCode(e.agentCode());
            row.setAgentVersion(e.agentVersion());
            row.setTool(e.tool());
            row.setStatus("FAILED".equalsIgnoreCase(e.status()) ? "FAILED" : "SUCCEEDED");
            row.setDurationMs(e.durationMs());
            row.setErrorMessage(e.errorMessage() == null ? null
                    : e.errorMessage().substring(0, Math.min(e.errorMessage().length(), 500)));
            row.setCallerHint(e.callerHint() == null ? "remote-mcp" : e.callerHint());
            row.setEventTs(e.ts() == null ? now : LocalDateTime.ofInstant(e.ts(), ZoneId.systemDefault()));
            row.setCreatedAt(now);
            agentIoLogMapper.insert(row);
        }
        log.debug("agent io telemetry: {} events", report.events().size());
    }
}
