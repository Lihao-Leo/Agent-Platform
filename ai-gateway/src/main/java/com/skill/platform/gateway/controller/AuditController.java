package com.skill.platform.gateway.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.skill.platform.gateway.common.ApiResponse;
import com.skill.platform.gateway.security.Permissions;
import com.skill.platform.gateway.security.RequirePermission;
import com.skill.platform.gateway.dal.entity.AuditLog;
import com.skill.platform.gateway.dal.mapper.AuditLogMapper;
import com.skill.platform.gateway.service.AuditWriter;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 审计日志查询（V3.6）：只读，防篡改语义（无更新/删除端点）。
 */
@RestController
@RequestMapping("/api/v1/admin/audit-logs")
@RequiredArgsConstructor
public class AuditController {

    private final AuditLogMapper auditLogMapper;
    private final AuditWriter auditWriter;

    @GetMapping
    @RequirePermission(Permissions.AUDIT_READ)
    public ApiResponse<Map<String, Object>> list(
            @RequestParam(required = false) String actor,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String result,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
            @RequestParam(defaultValue = "1") int pageNo,
            @RequestParam(defaultValue = "20") int pageSize) {
        LambdaQueryWrapper<AuditLog> wrapper = new LambdaQueryWrapper<>();
        if (actor != null && !actor.isBlank()) {
            wrapper.eq(AuditLog::getActor, actor.trim());
        }
        if (action != null && !action.isBlank()) {
            wrapper.like(AuditLog::getPath, action.trim());
        }
        if (keyword != null && !keyword.isBlank()) {
            wrapper.like(AuditLog::getPath, keyword.trim());
        }
        if (result != null && !result.isBlank()) {
            wrapper.eq(AuditLog::getResult, result);
        }
        if (from != null) {
            wrapper.ge(AuditLog::getOccurredAt, from);
        }
        if (to != null) {
            wrapper.le(AuditLog::getOccurredAt, to.plusDays(1));
        }
        wrapper.orderByDesc(AuditLog::getId);
        Page<AuditLog> page = auditLogMapper.selectPage(
                new Page<>(Math.max(pageNo, 1), Math.min(Math.max(pageSize, 1), 100)), wrapper);
        List<Map<String, Object>> rows = page.getRecords().stream().map(a -> {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("id", a.getId());
            out.put("occurredAt", a.getOccurredAt() == null ? null : a.getOccurredAt().toString());
            out.put("actorType", a.getActorType());
            out.put("actor", a.getActor());
            out.put("method", a.getMethod());
            out.put("path", a.getPath());
            out.put("resourceType", a.getResourceType());
            out.put("resourceId", a.getResourceId());
            out.put("statusCode", a.getStatusCode());
            out.put("result", a.getResult());
            out.put("detail", a.getDetail());
            out.put("ip", a.getIp());
            out.put("latencyMs", a.getLatencyMs());
            return out;
        }).toList();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", page.getTotal());
        out.put("pageNo", page.getCurrent());
        out.put("pageSize", page.getSize());
        out.put("rows", rows);
        out.put("droppedCount", auditWriter.droppedCount());
        return ApiResponse.ok(out);
    }
}
