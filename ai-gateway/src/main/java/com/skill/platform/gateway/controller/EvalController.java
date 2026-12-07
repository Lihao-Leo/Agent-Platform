package com.skill.platform.gateway.controller;

import com.skill.platform.gateway.common.ApiResponse;
import com.skill.platform.gateway.security.AdminContext;
import com.skill.platform.gateway.security.Permissions;
import com.skill.platform.gateway.security.RequirePermission;
import com.skill.platform.gateway.service.EvalDtos;
import com.skill.platform.gateway.service.EvalService;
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

import java.util.List;
import java.util.Map;

/**
 * 评测体系管理面（V3.5）：评测集/用例管理、批量运行触发/取消、报告查询。
 */
@RestController
@RequestMapping("/api/v1/admin/evals")
@RequiredArgsConstructor
public class EvalController {

    private final EvalService evalService;

    // ---- 评测集 ----

    @GetMapping("/datasets")
    @RequirePermission(Permissions.EVAL_READ)
    public ApiResponse<Map<String, Object>> listDatasets(
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int pageNo,
            @RequestParam(defaultValue = "50") int pageSize) {
        return ApiResponse.ok(evalService.listDatasets(keyword, pageNo, pageSize));
    }

    @PostMapping("/datasets/{datasetCode}")
    @RequirePermission(Permissions.EVAL_MANAGE)
    public ApiResponse<Map<String, Object>> saveDataset(
            @RequestAttribute(AdminContext.ATTR_ADMIN) AdminContext admin,
            @PathVariable String datasetCode,
            @RequestBody EvalDtos.DatasetSaveRequest request) {
        return ApiResponse.ok(evalService.saveDataset(admin.username(), datasetCode, request));
    }

    @DeleteMapping("/datasets/{datasetCode}")
    @RequirePermission(Permissions.EVAL_MANAGE)
    public ApiResponse<Void> deleteDataset(@PathVariable String datasetCode) {
        evalService.deleteDataset(datasetCode);
        return ApiResponse.ok(null);
    }

    @PutMapping("/datasets/{datasetCode}/status")
    @RequirePermission(Permissions.EVAL_MANAGE)
    public ApiResponse<Void> setDatasetStatus(@PathVariable String datasetCode,
                                              @RequestBody Map<String, Object> request) {
        boolean enabled = request.get("status") != null
                && Integer.parseInt(String.valueOf(request.get("status"))) == 1;
        evalService.setDatasetStatus(datasetCode, enabled);
        return ApiResponse.ok(null);
    }

    // ---- 用例 ----

    @GetMapping("/datasets/{datasetCode}/cases")
    @RequirePermission(Permissions.EVAL_READ)
    public ApiResponse<List<Map<String, Object>>> cases(@PathVariable String datasetCode) {
        return ApiResponse.ok(evalService.listCases(datasetCode));
    }

    @PostMapping("/datasets/{datasetCode}/cases")
    @RequirePermission(Permissions.EVAL_MANAGE)
    public ApiResponse<Map<String, Object>> saveCase(
            @PathVariable String datasetCode,
            @RequestBody EvalDtos.CaseSaveRequest request) {
        return ApiResponse.ok(evalService.saveCase(datasetCode, null, request));
    }

    @PutMapping("/datasets/{datasetCode}/cases/{caseId}")
    @RequirePermission(Permissions.EVAL_MANAGE)
    public ApiResponse<Map<String, Object>> updateCase(
            @PathVariable String datasetCode,
            @PathVariable Long caseId,
            @RequestBody EvalDtos.CaseSaveRequest request) {
        return ApiResponse.ok(evalService.saveCase(datasetCode, caseId, request));
    }

    @DeleteMapping("/datasets/{datasetCode}/cases/{caseId}")
    @RequirePermission(Permissions.EVAL_MANAGE)
    public ApiResponse<Void> deleteCase(@PathVariable String datasetCode,
                                        @PathVariable Long caseId) {
        evalService.deleteCase(datasetCode, caseId);
        return ApiResponse.ok(null);
    }

    // ---- 运行 ----

    /** 触发评测（同数据集互斥；异步执行，轮询 run 详情获取进度） */
    @PostMapping("/datasets/{datasetCode}/runs")
    @RequirePermission(Permissions.EVAL_MANAGE)
    public ApiResponse<Map<String, Object>> start(
            @RequestAttribute(AdminContext.ATTR_ADMIN) AdminContext admin,
            @PathVariable String datasetCode,
            @RequestBody(required = false) EvalDtos.RunTriggerRequest request) {
        return ApiResponse.ok(evalService.start(datasetCode, request, admin.username()));
    }

    @GetMapping("/runs")
    @RequirePermission(Permissions.EVAL_READ)
    public ApiResponse<Map<String, Object>> runs(
            @RequestParam(required = false) String datasetCode,
            @RequestParam(required = false) String targetAgentCode,
            @RequestParam(defaultValue = "1") int pageNo,
            @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResponse.ok(evalService.listRuns(datasetCode, targetAgentCode, pageNo, pageSize));
    }

    @GetMapping("/runs/{runId}")
    @RequirePermission(Permissions.EVAL_READ)
    public ApiResponse<Map<String, Object>> runDetail(@PathVariable String runId) {
        return ApiResponse.ok(evalService.runView(runId));
    }

    @GetMapping("/runs/{runId}/cases")
    @RequirePermission(Permissions.EVAL_READ)
    public ApiResponse<List<Map<String, Object>>> runCases(@PathVariable String runId) {
        return ApiResponse.ok(evalService.caseResults(runId));
    }

    @PostMapping("/runs/{runId}/cancel")
    @RequirePermission(Permissions.EVAL_MANAGE)
    public ApiResponse<Map<String, Object>> cancel(@PathVariable String runId) {
        return ApiResponse.ok(evalService.cancel(runId));
    }
}
