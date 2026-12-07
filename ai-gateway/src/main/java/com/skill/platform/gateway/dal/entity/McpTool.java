package com.skill.platform.gateway.dal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * MCP 工具聚合（V3.3）：tools/list 拉取缓存——目录检索与调用授权的数据源。
 */
@Data
@TableName("mcp_tool")
public class McpTool {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long serverId;

    private String toolName;

    private String description;

    /** 入参 JSON Schema */
    private String inputSchema;

    /** 1=可调用 0=停用 */
    private Integer enabled;

    private LocalDateTime updatedAt;
}
