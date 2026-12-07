package com.skill.platform.gateway.dal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * Agent 版本（V3.0）：skill 绑定运行体 + Agent 级元数据载体。
 * 版本不覆盖（对齐 skill_version）；废弃为终态。
 */
@Data
@TableName("agent_version")
public class AgentVersion {

    /** 0=待审核 1=已发布可执行 2=已废弃（终态，流转规则对齐 skill_version） */
    public static final int STATUS_UPLOADED = 0;
    public static final int STATUS_PUBLISHED = 1;
    public static final int STATUS_DEPRECATED = 2;

    public static final String RUNTIME_SANDBOX = "SANDBOX";
    public static final String RUNTIME_REMOTE_MCP = "REMOTE_MCP";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long agentId;

    /** 语义化版本号，同一 agent 下唯一 */
    private String version;

    /** 绑定 Skill 归属租户（受理按此精确解析，不走 caller 两级回退，防同名劫持） */
    private String bindSkillTenant;

    /** 绑定 Skill 编码（运行体） */
    private String bindSkillCode;

    /** 绑定 Skill 版本；NULL=受理时固化该 Skill 当前默认版本（复现锚点=execution.skill_version+package_sha256） */
    private String bindSkillVersion;

    /** 运行时：SANDBOX=平台沙箱执行绑定 Skill；REMOTE_MCP=远程 MCP 服务（业务自持，Nacos 发现） */
    private String runtimeType;

    /** Agent 级运行配置 JSON：SANDBOX 存模型偏好/工具授权等（V3.0 起向前兼容）；
     *  REMOTE_MCP 额外承载 {"serviceName":"...","tool":"...","endpointOverride":"...","timeoutMs":...} */
    private String config;

    private String changelog;

    private Integer status;

    private String createdBy;

    /** 审核人（审计列） */
    private String reviewer;

    private LocalDateTime reviewedAt;

    /** 驳回原因（status=2 时） */
    private String rejectReason;

    private LocalDateTime createdAt;
}
