package com.skill.platform.gateway.controller;

import com.skill.platform.gateway.common.ApiResponse;
import com.skill.platform.gateway.security.AdminContext;
import com.skill.platform.gateway.security.Permissions;
import com.skill.platform.gateway.security.RequirePermission;
import com.skill.platform.gateway.service.WorkflowDtos.Detail;
import com.skill.platform.gateway.service.WorkflowDtos.RunPage;
import com.skill.platform.gateway.service.WorkflowDtos.RunRequest;
import com.skill.platform.gateway.service.WorkflowDtos.RunView;
import com.skill.platform.gateway.service.WorkflowDtos.SaveRequest;
import com.skill.platform.gateway.service.WorkflowDtos.Summary;
import com.skill.platform.gateway.service.WorkflowDtos.SummaryPage;
import com.skill.platform.gateway.service.WorkflowEngineService;
import com.skill.platform.gateway.service.WorkflowService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 画布编排管理面（V3.1）：DAG 定义 CRUD / 发布 / 触发运行 / 运行详情与终止。
 * 运行推进由引擎 tick 周期驱动（受理五关全复用）。
 */
@RestController
@RequestMapping("/api/v1/admin/workflows")
@RequiredArgsConstructor
public class WorkflowController {

    private final WorkflowService workflowService;
    private final WorkflowEngineService workflowEngineService;
    private final com.skill.platform.gateway.service.WorkflowComposer workflowComposer;

    /** AI 生成编排（自动编排）：自然语言需求 → DAG 草稿（不落库，应用到画布后人工保存） */
    @PostMapping("/generate")
    @RequirePermission(Permissions.WORKFLOW_MANAGE)
    public ApiResponse<com.skill.platform.gateway.service.WorkflowComposer.GeneratedGraph> generate(
            @RequestBody Map<String, String> request) {
        return ApiResponse.ok(workflowComposer.generate(request.get("requirement"),
                request.get("alias")));
    }

    // ---- 定义 ----

    @GetMapping
    @RequirePermission(Permissions.WORKFLOW_READ)
    public ApiResponse<SummaryPage> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer status,
            @RequestParam(defaultValue = "1") int pageNo,
            @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResponse.ok(workflowService.list(keyword, status, pageNo, pageSize));
    }

    @GetMapping("/{workflowCode}")
    @RequirePermission(Permissions.WORKFLOW_READ)
    public ApiResponse<Detail> detail(@PathVariable String workflowCode) {
        return ApiResponse.ok(workflowService.detail(workflowCode));
    }

    @PostMapping("/{workflowCode}")
    @RequirePermission(Permissions.WORKFLOW_MANAGE)
    public ApiResponse<Summary> create(
            @RequestAttribute(AdminContext.ATTR_ADMIN) AdminContext admin,
            @PathVariable String workflowCode,
            @RequestBody SaveRequest request) {
        return ApiResponse.ok(workflowService.create(admin.username(), workflowCode, request));
    }

    /** 保存图（全量覆盖；revision+1；已发布回到草稿需重新发布） */
    @PutMapping("/{workflowCode}")
    @RequirePermission(Permissions.WORKFLOW_MANAGE)
    public ApiResponse<Summary> save(@PathVariable String workflowCode,
                                     @RequestBody SaveRequest request) {
        return ApiResponse.ok(workflowService.save(workflowCode, request));
    }

    @PutMapping("/{workflowCode}/status")
    @RequirePermission(Permissions.WORKFLOW_MANAGE)
    public ApiResponse<Summary> setStatus(@PathVariable String workflowCode,
                                          @RequestBody Map<String, Object> request) {
        boolean enabled = request.get("status") != null
                && Integer.parseInt(String.valueOf(request.get("status"))) == 1;
        return ApiResponse.ok(workflowService.setStatus(workflowCode, enabled));
    }

    @DeleteMapping("/{workflowCode}")
    @RequirePermission(Permissions.WORKFLOW_MANAGE)
    public ApiResponse<Void> delete(@PathVariable String workflowCode) {
        workflowService.delete(workflowCode);
        return ApiResponse.ok(null);
    }

    // ---- 运行 ----

    /** 触发运行（画布试运行 / API 触发）：仅已发布编排 */
    @PostMapping("/{workflowCode}/runs")
    @RequirePermission(Permissions.WORKFLOW_RUN)
    public ApiResponse<RunView> run(
            @RequestAttribute(AdminContext.ATTR_ADMIN) AdminContext admin,
            @PathVariable String workflowCode,
            @RequestBody RunRequest request) {
        return ApiResponse.ok(workflowEngineService.start(workflowCode, request,
                admin.username()));
    }

    @GetMapping("/runs")
    @RequirePermission(Permissions.WORKFLOW_READ)
    public ApiResponse<RunPage> runs(
            @RequestParam(required = false) String workflowCode,
            @RequestParam(defaultValue = "1") int pageNo,
            @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResponse.ok(workflowEngineService.runs(workflowCode, pageNo, pageSize));
    }

    @GetMapping("/runs/{runId}")
    @RequirePermission(Permissions.WORKFLOW_READ)
    public ApiResponse<RunView> runDetail(@PathVariable String runId) {
        return ApiResponse.ok(workflowEngineService.runView(runId));
    }

    @PostMapping("/runs/{runId}/cancel")
    @RequirePermission(Permissions.WORKFLOW_RUN)
    public ApiResponse<RunView> cancel(@PathVariable String runId) {
        return ApiResponse.ok(workflowEngineService.cancel(runId));
    }
}
