package com.skill.platform.gateway.dal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * per-Agent 配额（V3.6）：配额链第三层（Key→租户→Agent）。
 */
@Data
@TableName("agent_quota")
public class AgentQuota {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String agentCode;

    /** Agent 维度 QPS（NULL=不限） */
    private Integer qps;

    /** 日调用量（NULL=不限） */
    private Integer dailyLimit;

    private Integer enabled;

    private String remark;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
