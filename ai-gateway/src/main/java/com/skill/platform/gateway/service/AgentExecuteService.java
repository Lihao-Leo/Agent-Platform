package com.skill.platform.gateway.service;

import com.skill.platform.gateway.dal.entity.Agent;
import com.skill.platform.gateway.dal.entity.AgentVersion;
import com.skill.platform.gateway.security.CallerContext;
import com.skill.platform.gateway.service.AgentDtos.AgentExecuteRequest;
import com.skill.platform.gateway.service.AgentDtos.AgentExecuteResult;
import com.skill.platform.gateway.service.ExecuteDtos.ExecuteRequest;
import com.skill.platform.gateway.service.ExecuteDtos.ExecuteResult;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * Agent 受理前置（V3.0 开放面）：解析 Agent → 校验启用与默认版本已发布 →
 * 按运行时分派：SANDBOX=沙箱受理五关（{@link ExecuteService}）；
 * REMOTE_MCP=远程执行（{@link com.skill.platform.gateway.remote.RemoteAgentExecutionService}，
 * 受理即 RUNNING，异步 MCP 调用，终态经轮询查询）。
 */
@Service
@RequiredArgsConstructor
public class AgentExecuteService {

    private final AgentService agentService;
    private final ExecuteService executeService;
    private final AgentQuotaService agentQuotaService;
    private final com.skill.platform.gateway.remote.RemoteAgentExecutionService remoteExecutionService;

    public AgentExecuteResult execute(CallerContext caller, String agentCode,
                                      AgentExecuteRequest request) {
        Agent agent = agentService.resolveForCaller(caller.tenantId(), agentCode);
        ExecuteService.AgentExecContext context = agentService.resolveExecContext(agent);
        // per-Agent 配额（配额链第三层；引擎系统调用方豁免）
        agentQuotaService.checkQuota(agent.getAgentCode(), caller);
        if (AgentVersion.RUNTIME_REMOTE_MCP.equals(context.runtimeType())) {
            String taskId = remoteExecutionService.submit(caller, context, request, null);
            return new AgentExecuteResult(taskId, context.agentCode(), context.agentVersion(),
                    context.agentCode(), context.agentVersion(), null, "RUNNING", false);
        }
        ExecuteResult result = executeService.submitForAgent(caller, new ExecuteRequest(
                context.bindSkillCode(),
                context.bindSkillVersion(),
                request.count(),
                request.override(),
                request.clientRequestId(),
                request.materials(),
                request.instructions(),
                request.context(),
                request.callbackUrl()), context);
        return new AgentExecuteResult(result.taskId(), context.agentCode(), context.agentVersion(),
                context.bindSkillCode(), result.resolvedVersion(), result.count(), result.status(),
                result.idempotentHit());
    }
}
