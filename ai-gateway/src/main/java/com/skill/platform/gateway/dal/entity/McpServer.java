package com.skill.platform.gateway.dal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * MCP Server 注册目录（V3.3）：业务级注册与治理——这是谁的、什么能力、谁能调。
 * Nacos 管实例发现；本表管业务语义（端点/凭据/标签/健康/上下架）。
 */
@Data
@TableName("mcp_server")
public class McpServer {

    public static final String AUTH_NONE = "NONE";
    public static final String AUTH_BEARER = "BEARER";
    public static final String AUTH_HEADER = "HEADER";

    @TableId(type = IdType.AUTO)
    private Long id;

    /** MCP Server 唯一编码 */
    private String serverCode;

    private String name;

    private String description;

    /** 直连端点（本地/测试）；NULL=走 Nacos 发现 */
    private String endpointOverride;

    /** Nacos 服务名（生产推荐；端点=服务地址+/mcp） */
    private String nacosServiceName;

    /** NONE/BEARER/HEADER */
    private String authType;

    /** 自定义鉴权头名（auth_type=HEADER 时） */
    private String authHeader;

    /** 凭据（AES 加密存储） */
    private String authCredentialCipher;

    /** 标签 JSON 数组 */
    private String tags;

    /** 1=启用 0=停用 */
    private Integer status;

    /** UP/DOWN/UNKNOWN */
    private String healthStatus;

    private LocalDateTime healthCheckedAt;

    private String lastError;

    private String createdBy;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
