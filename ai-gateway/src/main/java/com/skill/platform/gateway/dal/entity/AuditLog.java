package com.skill.platform.gateway.dal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 管理面审计日志（V3.6）：只增不改（无更新/删除端点，防篡改语义）。
 */
@Data
@TableName("audit_log")
public class AuditLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    private LocalDateTime occurredAt;

    /** ADMIN/SYSTEM/ANONYMOUS */
    private String actorType;

    private String actor;

    private String method;

    private String path;

    private String resourceType;

    private String resourceId;

    private Integer statusCode;

    /** OK/DENIED/ERROR */
    private String result;

    /** 参数摘要（脱敏后 JSON） */
    private String detail;

    private String ip;

    private String userAgent;

    private Long latencyMs;
}
