package com.skill.platform.gateway.dal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 远程 Agent 运行侧遥测（V3.8）：Harness SDK（agentgate-sdk TelemetryReporter）
 * 批量回传的 Agent 内部工具级调用留痕——补全执行侧审计（平台只见输入输出，
 * Agent 内部子调用/耗时/失败由此表补全）。只读：无更新/删除端点。
 */
@Data
@TableName("agent_io_log")
public class AgentIoLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** Agent 编码（上报方声明，与服务名 mcp-agent-{agentCode} 约定一致） */
    private String agentCode;

    /** Agent 版本（上报方声明） */
    private String agentVersion;

    /** MCP 工具名 */
    private String tool;

    /** SUCCEEDED / FAILED */
    private String status;

    /** 工具执行耗时（毫秒） */
    private Long durationMs;

    /** 失败原因（截断） */
    private String errorMessage;

    /** 调用来源（remote-mcp / chat / eval） */
    private String callerHint;

    /** 事件发生时间（Agent 侧时钟，毫秒精度） */
    private LocalDateTime eventTs;

    private LocalDateTime createdAt;
}
