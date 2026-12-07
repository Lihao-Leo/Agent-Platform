package com.skill.platform.gateway.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.skill.platform.gateway.common.ApiResponse;
import com.skill.platform.gateway.common.BizException;
import com.skill.platform.gateway.common.ErrorCode;
import com.skill.platform.gateway.dal.entity.Agent;
import com.skill.platform.gateway.dal.entity.Skill;
import com.skill.platform.gateway.dal.mapper.SkillMapper;
import com.skill.platform.gateway.security.AppKeyAuthInterceptor;
import com.skill.platform.gateway.security.CallerContext;
import com.skill.platform.gateway.service.AgentDirectoryService;
import com.skill.platform.gateway.service.AgentDtos.AgentExecuteRequest;
import com.skill.platform.gateway.service.AgentDtos.AgentExecuteResult;
import com.skill.platform.gateway.service.AgentDtos.DirectoryDetail;
import com.skill.platform.gateway.service.AgentDtos.DirectoryPage;
import com.skill.platform.gateway.service.AgentDtos.MatchPage;
import com.skill.platform.gateway.service.AgentDtos.MatchRequest;
import com.skill.platform.gateway.service.AgentExecuteService;
import com.skill.platform.gateway.service.AgentService;
import com.skill.platform.gateway.service.InvocationSpecExporter;
import jakarta.validation.Valid;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Agent 开放面（V3.0）：目录检索 / 详情 / 能力路由 / 受理执行。
 * 位于 /api/v1/** 之下，自动受 AppKey HMAC 拦截（与 marketplace 同语义：对持 key 业务方开放）。
 */
@RestController
@RequestMapping("/api/v1/agents")
@RequiredArgsConstructor
public class AgentController {

    private final AgentDirectoryService directoryService;
    private final AgentService agentService;
    private final AgentExecuteService agentExecuteService;
    private final com.skill.platform.gateway.service.AgentChatService agentChatService;
    private final SkillMapper skillMapper;
    private final InvocationSpecExporter specExporter;

    /** 目录列表（PUBLIC + 本租户；capability/keyword 过滤）。 */
    @GetMapping
    public ApiResponse<DirectoryPage> list(
            @RequestAttribute(AppKeyAuthInterceptor.ATTR_CALLER) CallerContext caller,
            @RequestParam(required = false) String capability,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int pageNo,
            @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResponse.ok(directoryService.list(caller.tenantId(), capability, keyword,
                pageNo, pageSize));
    }

    /** 目录详情（含 SLA/成本标签/绑定 Skill 调用契约摘要）。 */
    @GetMapping("/{agentCode}")
    public ApiResponse<DirectoryDetail> detail(
            @RequestAttribute(AppKeyAuthInterceptor.ATTR_CALLER) CallerContext caller,
            @PathVariable String agentCode) {
        return ApiResponse.ok(directoryService.detail(caller.tenantId(), agentCode));
    }

    /** 能力路由：requireCapabilities 命中数 × weight 打分 topN。 */
    @PostMapping("/match")
    public ApiResponse<MatchPage> match(
            @RequestAttribute(AppKeyAuthInterceptor.ATTR_CALLER) CallerContext caller,
            @RequestBody MatchRequest request) {
        return ApiResponse.ok(directoryService.match(caller.tenantId(), request));
    }

    /**
     * Agent 受理执行：解析默认版本绑定 → 复用受理五关（限流/冻结/MQ），
     * 归因随 execution 落库；查询/取消/重试复用 /api/v1/executions/**。
     */
    @PostMapping("/{agentCode}/execute")
    public ApiResponse<AgentExecuteResult> execute(
            @RequestAttribute(AppKeyAuthInterceptor.ATTR_CALLER) CallerContext caller,
            @PathVariable String agentCode,
            @Valid @RequestBody AgentExecuteRequest request) {
        return ApiResponse.ok(agentExecuteService.execute(caller, agentCode, request));
    }

    // ------------------------------------------------------------------
    // 对话（V3.4：REMOTE_MCP 运行时；会话存储 + 多轮上下文 + SSE 流式）
    // ------------------------------------------------------------------

    /**
     * 对话：{sessionId?, message, context?}。session 缺省=新建会话。
     * stream=true 或 Accept: text/event-stream → SSE（meta/delta/done/error 事件）；
     * 否则同步 JSON {sessionId, reply, messageCount, latencyMs}。
     */
    @PostMapping(value = "/{agentCode}/chat")
    public Object chat(
            @RequestAttribute(AppKeyAuthInterceptor.ATTR_CALLER) CallerContext caller,
            @PathVariable String agentCode,
            @RequestParam(required = false, defaultValue = "false") boolean stream,
            @RequestBody com.skill.platform.gateway.service.AgentChatService.ChatRequest request) {
        boolean sse = stream;
        if (sse) {
            return agentChatService.chatStream(caller, agentCode, request);
        }
        return ApiResponse.ok(agentChatService.chat(caller, agentCode, request));
    }

    /** 调用方会话列表（AppKey 隔离）。 */
    @GetMapping("/{agentCode}/chat/sessions")
    public ApiResponse<List<com.skill.platform.gateway.service.AgentChatService.SessionView>>
            chatSessions(
            @RequestAttribute(AppKeyAuthInterceptor.ATTR_CALLER) CallerContext caller,
            @PathVariable String agentCode,
            @RequestParam(defaultValue = "1") int pageNo,
            @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResponse.ok(agentChatService.listSessions(caller, agentCode, pageNo, pageSize));
    }

    /** 会话历史（AppKey 隔离）。 */
    @GetMapping("/{agentCode}/chat/sessions/{sessionId}/messages")
    public ApiResponse<List<com.skill.platform.gateway.service.AgentChatService.MessageView>>
            chatMessages(
            @RequestAttribute(AppKeyAuthInterceptor.ATTR_CALLER) CallerContext caller,
            @PathVariable String agentCode,
            @PathVariable String sessionId) {
        return ApiResponse.ok(agentChatService.messages(caller, sessionId));
    }

    /** 归档会话（不可续聊）。 */
    @PostMapping("/{agentCode}/chat/sessions/{sessionId}/archive")
    public ApiResponse<Void> archiveSession(
            @RequestAttribute(AppKeyAuthInterceptor.ATTR_CALLER) CallerContext caller,
            @PathVariable String agentCode,
            @PathVariable String sessionId) {
        agentChatService.archive(caller, sessionId);
        return ApiResponse.ok();
    }

    /** 调用说明导出（markdown）：以绑定 Skill 元数据生成，标题与入口换为 Agent。 */
    @GetMapping("/{agentCode}/invocation-spec")
    public ApiResponse<String> invocationSpec(
            @RequestAttribute(AppKeyAuthInterceptor.ATTR_CALLER) CallerContext caller,
            @PathVariable String agentCode,
            @RequestParam(defaultValue = "markdown") String format) {
        InvocationSpecExporter.Format parsed;
        try {
            parsed = InvocationSpecExporter.Format.valueOf(format.toUpperCase().replace('-', '_'));
        } catch (IllegalArgumentException e) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "format 仅支持 markdown / openapi / tool-schema");
        }
        Agent agent = agentService.resolveForCaller(caller.tenantId(), agentCode);
        var context = agentService.resolveExecContext(agent);
        Skill bound = skillMapper.selectOne(new LambdaQueryWrapper<Skill>()
                .eq(Skill::getTenantId, context.bindSkillTenant())
                .eq(Skill::getSkillCode, context.bindSkillCode())
                .last("LIMIT 1"));
        if (bound == null) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND,
                    "Agent 绑定的 Skill 不存在: " + context.bindSkillCode());
        }
        String markdown = specExporter.export(bound, parsed);
        if (parsed == InvocationSpecExporter.Format.MARKDOWN) {
            markdown = markdown.replaceFirst("^# .*\\n",
                    "# " + agent.getName() + "（" + agent.getAgentCode() + "）调用说明\n\n")
                    .replaceFirst("(POST [^`\\s]+)?/api/v1/execute",
                            "/api/v1/agents/" + agent.getAgentCode() + "/execute");
        }
        return ApiResponse.ok(markdown);
    }
}
