-- =====================================================================
-- skill_platform 库生产 DDL（技术方案 v6.5 §6.1-6.7、§6.11-6.12，MySQL 8）
-- =====================================================================

CREATE TABLE IF NOT EXISTS `skill` (
    `id`                 BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `tenant_id`          VARCHAR(64)  NOT NULL                COMMENT '租户标识（由 AppKey 推导）',
    `skill_code`         VARCHAR(128) NOT NULL                COMMENT 'Skill 唯一编码，同租户下唯一',
    `name`               VARCHAR(256) NOT NULL                COMMENT 'Skill 显示名称',
    `description`        TEXT                                 COMMENT 'Skill 功能描述，供市场与管理页展示',
    `visibility`         VARCHAR(16)  NOT NULL DEFAULT 'PRIVATE' COMMENT '可见性：PRIVATE=仅本租户 PUBLIC=市场公开',
    `kind`               VARCHAR(16)  NOT NULL DEFAULT 'CODE'   COMMENT '包类型：CODE=main.py 代码技能 AGENT=SKILL.md 智能体技能（平台 agent runner 执行）',
    `required_abilities` JSON                                 COMMENT '所需平台能力列表',
    `output_config`      JSON                                 COMMENT '产出能力声明（运营性配置）',
    `pricing_config`     JSON                                 COMMENT '定价（运营性配置）',
    `invocation_spec`    JSON                                 COMMENT '调用说明元数据，一键导出 markdown/openapi/tool-schema',
    `kb_bindings`        JSON                                 COMMENT '默认授权知识库集 [{kbId,topK}]（V2.0 声明绑定；沙箱授权集=声明∪context.kbIds）',
    `telemetry_token`    VARCHAR(64)  NULL                    COMMENT '埋点令牌（skt- 前缀）；NULL=非公开分发',
    `default_version`    VARCHAR(32)  NULL                    COMMENT '当前默认执行版本号',
    `status`             TINYINT      NOT NULL DEFAULT 1      COMMENT '状态：1=启用 0=禁用',
    `created_by`         VARCHAR(64)  NOT NULL                COMMENT '上传人',
    `created_at`         DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`         DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最后更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_tenant_skill` (`tenant_id`, `skill_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='Skill 元数据表';

CREATE TABLE IF NOT EXISTS `skill_version` (
    `id`              BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `skill_id`        BIGINT       NOT NULL                COMMENT '关联 skill 表 id',
    `version`         VARCHAR(32)  NOT NULL                COMMENT '语义化版本号；同一 skill 下唯一',
    `oss_key`         VARCHAR(512) NOT NULL                COMMENT 'skill/{tenantId}/{skillCode}/{version}/skill.zip（桶内相对路径）',
    `oss_url`         VARCHAR(1024) NULL                    COMMENT '对象绝对访问地址（bucket endpoint + key 稳定指针；读写仍走预签名）',
    `package_sha256`  CHAR(64)     NOT NULL                COMMENT '包 SHA-256（复现锚点 + 沙箱缓存 key）',
    `package_size`    BIGINT       NOT NULL                COMMENT '包大小（字节）',
    `changelog`       TEXT                                 COMMENT '本版变更说明',
    `status`          TINYINT      NOT NULL DEFAULT 0      COMMENT '0=已上传待审核 1=已发布可执行 2=已废弃',
    `uploaded_by`     VARCHAR(64)  NOT NULL                COMMENT '上传人',
    `created_at`      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '上传时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_skill_version` (`skill_id`, `version`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='Skill 版本表：包永不覆盖，保障历史任务可复现';

CREATE TABLE IF NOT EXISTS `execution` (
    `id`                BIGINT        NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `task_id`           VARCHAR(64)   NOT NULL COMMENT '全局唯一任务ID',
    `client_request_id` VARCHAR(128)  NULL    COMMENT '调用方幂等键；同 AppKey 下唯一',
    `app_key_id`        VARCHAR(64)   NOT NULL COMMENT '发起调用的 AppKey',
    `tenant_id`         VARCHAR(64)   NOT NULL COMMENT '租户标识',
    `skill_code`        VARCHAR(128)  NOT NULL COMMENT '执行的 Skill 编码',
    `skill_version`     VARCHAR(32)   NOT NULL COMMENT '实际解析使用的版本号',
    `package_sha256`    CHAR(64)      NOT NULL COMMENT 'Skill 包 SHA-256，复现锚点之一',
    `sandbox_digest`    VARCHAR(64)   NULL    COMMENT '沙箱镜像 digest，复现锚点之二',
    `input_ref`         VARCHAR(1024) NULL    COMMENT '完整入参 JSON 的 OSS key',
    `context`           JSON          NULL    COMMENT '调用方透传上下文（≤4KB）',
    `expected_count`    INT           NULL    COMMENT '期望产出数',
    `count_overridden`  TINYINT       NOT NULL DEFAULT 0 COMMENT 'count 超限经 override 放行：1=是',
    `output_config_snapshot` JSON     NULL    COMMENT '执行时 output_config 快照',
    `pricing_snapshot`  JSON          NULL    COMMENT '执行时 pricing_config 快照（计费按此复算）',
    `hold_id`           VARCHAR(64)   NULL    COMMENT '计费冻结单（FREE 任务为 NULL）',
    `status`            VARCHAR(32)   NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/RUNNING/CANCELLING/SUCCEEDED/FAILED/CANCELLED',
    `progress`          TINYINT       NULL    COMMENT '进度 0-100（NULL=不支持）',
    `error_code`        VARCHAR(32)   NULL    COMMENT 'TIMEOUT/BUDGET_EXCEEDED/EMPTY_OUTPUT/OUTPUT_LIMIT/NEED_MEDIA/INTERNAL/CANCELLED',
    `error_message`     TEXT          NULL    COMMENT '失败详细描述',
    `callback_url`      VARCHAR(512)  NULL    COMMENT '回调地址（可选通道）',
    `callback_status`   VARCHAR(16)   NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/SENT/RETRYING/DEAD_LETTER/NO_CALLBACK',
    `model_calls`       INT           NOT NULL DEFAULT 0 COMMENT '模型调用次数',
    `tokens_used`       INT           NOT NULL DEFAULT 0 COMMENT 'token 消耗',
    `duration_ms`       BIGINT        NULL    COMMENT '执行时长（毫秒）',
    `created_by`        VARCHAR(64)   NOT NULL COMMENT '发起人（AppKey 标识）',
    `created_at`        DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '任务创建时间',
    `started_at`        DATETIME      NULL    COMMENT '开始执行时间',
    `finished_at`       DATETIME      NULL    COMMENT '完成/终止时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_task_id` (`task_id`),
    UNIQUE KEY `uk_key_client_req` (`app_key_id`, `client_request_id`),
    KEY `idx_tenant_status` (`tenant_id`, `status`),
    KEY `idx_app_key` (`app_key_id`, `created_at`),
    KEY `idx_status_started` (`status`, `started_at`),
    KEY `idx_created` (`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='执行记录表：统一异步；idx_status_started 供看门狗扫描';

CREATE TABLE IF NOT EXISTS `execution_event` (
    `id`          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `task_id`     VARCHAR(64)  NOT NULL COMMENT '关联执行任务ID',
    `tenant_id`   VARCHAR(64)  NOT NULL COMMENT '租户标识',
    `seq`         INT          NOT NULL COMMENT '同任务内递增序号（按 task_id+seq 排序展示）',
    `stage`       VARCHAR(32)  NOT NULL COMMENT '阶段：ACCEPT/AUTH/RATE_LIMIT/FREEZE/ENQUEUE/CLAIM/STAGE/SANDBOX/COLLECT/ARTIFACT_PUT/SETTLE/FINALIZE/CALLBACK/WATCHDOG/KB_RETRIEVE',
    `status`      VARCHAR(16)  NOT NULL COMMENT 'OK / FAILED / SKIPPED',
    `service`     VARCHAR(16)  NOT NULL COMMENT 'gateway / worker / billing',
    `duration_ms` BIGINT       NULL     COMMENT '该阶段耗时',
    `detail`      JSON         NULL     COMMENT '扩展：error_code/hold_id/points/attempt/alias/tokens/tail 等',
    `trace_id`    VARCHAR(64)  NULL     COMMENT 'OTel traceId（预留关联 Jaeger）',
    `occurred_at` DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '事件时间',
    PRIMARY KEY (`id`),
    KEY `idx_task_seq` (`task_id`, `seq`),
    KEY `idx_tenant_time` (`tenant_id`, `occurred_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci
  COMMENT='执行事件链：观测数据，写入失败仅打日志不阻塞主链路';

CREATE TABLE IF NOT EXISTS `artifact` (
    `id`            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `artifact_id`   VARCHAR(64)  NOT NULL COMMENT '全局唯一产物ID',
    `task_id`       VARCHAR(64)  NOT NULL COMMENT '关联的执行任务ID',
    `tenant_id`     VARCHAR(64)  NOT NULL COMMENT '租户标识（冗余存储）',
    `type`          VARCHAR(32)  NOT NULL COMMENT '产物类型',
    `oss_key`       VARCHAR(512) NOT NULL COMMENT '{tenantId}/artifacts/{taskId}/{filename}',
    `file_size`     BIGINT       NOT NULL DEFAULT 0 COMMENT '文件大小（字节）',
    `content_type`  VARCHAR(128) NULL    COMMENT 'MIME 类型',
    `meta`          JSON         NULL    COMMENT '扩展元数据',
    `created_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '产出时间',
    `expires_at`    DATETIME     NULL    COMMENT '过期清理时间（默认90天）；NULL=永久保留',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_artifact_id` (`artifact_id`),
    KEY `idx_task` (`task_id`),
    KEY `idx_tenant_expires` (`tenant_id`, `expires_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='执行产物表';

CREATE TABLE IF NOT EXISTS `material` (
    `id`                 BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `material_id`        VARCHAR(64)  NOT NULL COMMENT '全局唯一素材ID',
    `tenant_id`          VARCHAR(64)  NOT NULL COMMENT '租户标识（受理时校验 oss:// 归属）',
    `material_type`      VARCHAR(32)  NOT NULL COMMENT 'video/image/audio/document/data/other',
    `oss_key`            VARCHAR(512) NOT NULL COMMENT '{tenantId}/materials/{materialId}.{ext}',
    `upload_channel`     VARCHAR(16)  NOT NULL DEFAULT 'multipart' COMMENT 'multipart / presign',
    `status`             TINYINT      NOT NULL DEFAULT 0 COMMENT '0=待上传 1=可用 2=确认失败',
    `filename`           VARCHAR(256) NULL    COMMENT '原始文件名',
    `content_type`       VARCHAR(128) NULL    COMMENT 'MIME 类型',
    `file_size`          BIGINT       NOT NULL DEFAULT 0 COMMENT '文件大小（字节）',
    `sha256`             CHAR(64)     NULL    COMMENT '内容 SHA-256（confirm 时回写校验）',
    `created_by`         VARCHAR(64)  NULL    COMMENT '上传人（AppKey 标识）',
    `created_at`         DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '上传时间',
    `last_referenced_at` DATETIME     NULL    COMMENT '最近被执行请求引用时间',
    `expires_at`         DATETIME     NULL    COMMENT '过期时间；NULL=永久',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_material_id` (`material_id`),
    KEY `idx_tenant` (`tenant_id`),
    KEY `idx_cleanup` (`last_referenced_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='素材表：双通道上传的输入文件；text/link 语义类型不落库';

CREATE TABLE IF NOT EXISTS `model_provider` (
    `id`              BIGINT        NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `alias`           VARCHAR(64)   NOT NULL COMMENT '模型能力别名',
    `provider`        VARCHAR(64)   NOT NULL COMMENT '供应商名称',
    `model_name`      VARCHAR(128)  NOT NULL COMMENT '供应商侧的模型名称',
    `endpoint`        VARCHAR(512)  NOT NULL COMMENT 'API 端点地址',
    `api_key_cipher`  VARCHAR(512)  NOT NULL COMMENT 'API Key（AES 加密存储）',
    `fallback_alias`  VARCHAR(64)   NULL    COMMENT '回退目标 alias；NULL=无回退',
    `max_qps`         INT           NOT NULL DEFAULT 10 COMMENT '该模型最大 QPS',
    `cost_per_1k_input_tokens`  DECIMAL(10,4) NULL COMMENT '每 1k 输入 token 成本（点数）',
    `cost_per_1k_output_tokens` DECIMAL(10,4) NULL COMMENT '每 1k 输出 token 成本（点数）',
    `cost_per_call`   DECIMAL(10,4) NULL COMMENT '按次成本（视频生成等）',
    `status`          TINYINT       NOT NULL DEFAULT 1 COMMENT '1=启用 0=禁用',
    `created_at`      DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`      DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最后更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_alias` (`alias`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='模型供应商配置表：Skill 只认 alias';

CREATE TABLE IF NOT EXISTS `app_key` (
    `id`               BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `app_key_id`       VARCHAR(64)  NOT NULL COMMENT '对外 AppKey（sk- 前缀）',
    `tenant_id`        VARCHAR(64)  NOT NULL COMMENT '租户标识',
    `secret_cipher`    VARCHAR(512) NOT NULL COMMENT 'AppSecret（AES 加密存储）',
    `quota`            JSON         NULL    COMMENT '限流配额 {"qps":10,"maxRunning":50,"dailyLimit":10000}',
    `callback_domains` JSON         NULL    COMMENT '回调域名白名单 JSON 数组',
    `status`           TINYINT      NOT NULL DEFAULT 1 COMMENT '1=启用 0=禁用',
    `created_at`       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '签发时间',
    `updated_at`       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最后更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_app_key` (`app_key_id`),
    KEY `idx_tenant` (`tenant_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='AppKey 表：V1 key 即账户主体';

CREATE TABLE IF NOT EXISTS `kb` (
    `id`                BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `kb_id`             VARCHAR(64)  NOT NULL COMMENT '知识库ID',
    `tenant_id`         VARCHAR(64)  NOT NULL COMMENT '租户标识（KB 隔离边界）',
    `name`              VARCHAR(128) NOT NULL COMMENT '知识库名称',
    `embedding_alias`   VARCHAR(64)  NOT NULL COMMENT '向量化模型 alias（经 LiteLLM）',
    `milvus_collection` VARCHAR(128) NOT NULL COMMENT '对应 Milvus collection（含 tenant 前缀）',
    `status`            TINYINT      NOT NULL DEFAULT 1 COMMENT '1=启用 0=禁用',
    `created_at`        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_kb` (`kb_id`),
    KEY `idx_tenant` (`tenant_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='知识库表';

CREATE TABLE IF NOT EXISTS `kb_document` (
    `id`          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `doc_id`      VARCHAR(64)  NOT NULL COMMENT '文档ID',
    `kb_id`       VARCHAR(64)  NOT NULL COMMENT '所属知识库',
    `tenant_id`   VARCHAR(64)  NOT NULL COMMENT '租户标识',
    `oss_key`     VARCHAR(512) NOT NULL COMMENT '原文 OSS 路径',
    `chunk_count` INT          NOT NULL DEFAULT 0 COMMENT '已入库分块数',
    `status`      TINYINT      NOT NULL DEFAULT 0 COMMENT '0=待入库 3=处理中 1=已入库 2=失败',
    `error_message` VARCHAR(512) NULL COMMENT '入库失败原因（status=2 时可见）',
    `created_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '上传时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_doc` (`doc_id`),
    KEY `idx_kb` (`kb_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='知识库文档表';

CREATE TABLE IF NOT EXISTS `kb_chunk` (
    `id`          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `chunk_id`    VARCHAR(80)  NOT NULL COMMENT '分块ID：{docId}::{idx}',
    `doc_id`      VARCHAR(64)  NOT NULL COMMENT '所属文档',
    `kb_id`       VARCHAR(64)  NOT NULL COMMENT '所属知识库',
    `tenant_id`   VARCHAR(64)  NOT NULL COMMENT '租户标识',
    `chunk_idx`   INT          NOT NULL COMMENT '文档内序号',
    `text`        TEXT         NOT NULL COMMENT '分块原文（预览/引用溯源）',
    `text_hash`   CHAR(64)     NOT NULL COMMENT '内容 SHA-256（变更检测）',
    `embed_model` VARCHAR(128) NOT NULL COMMENT '实际灌入的 embedding 模型（重灌判断依据）',
    `created_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_chunk` (`chunk_id`),
    KEY `idx_doc` (`doc_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='KB 分块表：入库幂等与溯源';

CREATE TABLE IF NOT EXISTS `skill_io_log` (
    `id`          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `skill_code`  VARCHAR(128) NOT NULL COMMENT 'Skill 编码',
    `version`     VARCHAR(32)  NULL    COMMENT 'Skill 版本（上报方声明）',
    `input`       JSON         NULL    COMMENT '输入摘要',
    `output`      JSON         NULL    COMMENT '输出产物元数据',
    `status`      VARCHAR(16)  NOT NULL COMMENT 'SUCCEEDED / FAILED',
    `duration_ms` BIGINT       NULL    COMMENT '执行耗时（毫秒）',
    `caller_hint` VARCHAR(128) NULL    COMMENT '调用方环境标识',
    `created_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '上报时间',
    PRIMARY KEY (`id`),
    KEY `idx_skill_created` (`skill_code`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='免费公开分发 Skill 的埋点日志';

CREATE TABLE IF NOT EXISTS `sys_config` (
    `id`            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `config_key`    VARCHAR(128) NOT NULL COMMENT '配置键（如 quota.qps）',
    `config_value`  VARCHAR(512) NOT NULL COMMENT '配置值（覆盖 yml 默认）',
    `remark`        VARCHAR(256) NULL    COMMENT '备注',
    `updated_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_config_key` (`config_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='平台系统配置：DB 覆盖 yml 默认值';

-- ============================================================
-- V2.0_1 增量（存量库幂等加列；新库由上方 CREATE TABLE 直接建全）
-- MySQL 8 无 ADD COLUMN IF NOT EXISTS，借助 information_schema 判存后 PREPARE 执行
-- ============================================================
SET @ddl_kb_doc = (SELECT IF(COUNT(*) = 0,
    'ALTER TABLE kb_document ADD COLUMN error_message VARCHAR(512) NULL AFTER status',
    'SELECT 1')
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_document' AND COLUMN_NAME = 'error_message');
PREPARE stmt1 FROM @ddl_kb_doc;
EXECUTE stmt1;
DEALLOCATE PREPARE stmt1;

SET @ddl_skill = (SELECT IF(COUNT(*) = 0,
    'ALTER TABLE skill ADD COLUMN kb_bindings JSON NULL AFTER invocation_spec',
    'SELECT 1')
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'skill' AND COLUMN_NAME = 'kb_bindings');
PREPARE stmt2 FROM @ddl_skill;
EXECUTE stmt2;
DEALLOCATE PREPARE stmt2;

-- ============================================================
-- V2.1_1 增量（管理后台账号/权限、告警规则中心、模型调用明细）
-- 新表 CREATE IF NOT EXISTS 对新库/存量库均幂等；加列沿用判存 PREPARE 模式
-- ============================================================

-- 管理后台账号（BCrypt 哈希；超管账号由 AdminUserSeeder 启动时空表种子，避免 SQL 硬编码哈希）
CREATE TABLE IF NOT EXISTS `admin_user` (
    `id`            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `username`      VARCHAR(64)  NOT NULL COMMENT '登录名',
    `password_hash` VARCHAR(100) NOT NULL COMMENT 'BCrypt 哈希（spring-security-crypto）',
    `display_name`  VARCHAR(64)  NULL    COMMENT '显示名',
    `role_code`     VARCHAR(32)  NOT NULL DEFAULT 'VIEWER' COMMENT '关联 admin_role.role_code',
    `status`        TINYINT      NOT NULL DEFAULT 1 COMMENT '1=启用 0=禁用',
    `last_login_at` DATETIME     NULL    COMMENT '最近登录时间',
    `created_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最后更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_admin_username` (`username`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='管理后台账号';

CREATE TABLE IF NOT EXISTS `admin_role` (
    `id`         BIGINT      NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `role_code`  VARCHAR(32) NOT NULL COMMENT '角色编码：SUPER_ADMIN/SKILL_MANAGER/REVIEWER/OPS/VIEWER 及自定义',
    `role_name`  VARCHAR(64) NOT NULL COMMENT '角色名称',
    `remark`     VARCHAR(256) NULL   COMMENT '备注',
    `builtin`    TINYINT     NOT NULL DEFAULT 0 COMMENT '1=预置角色（前端不可删除/改码）',
    `created_at` DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_role_code` (`role_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='后台角色表';

CREATE TABLE IF NOT EXISTS `admin_permission` (
    `id`         BIGINT      NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `perm_code`  VARCHAR(64) NOT NULL COMMENT '权限点：skill:upload / skill:review / execution:manage 等',
    `perm_name`  VARCHAR(64) NOT NULL COMMENT '权限点名称',
    `group_name` VARCHAR(32) NOT NULL COMMENT '前端菜单分组',
    `sort_no`    INT         NOT NULL DEFAULT 0 COMMENT '组内排序',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_perm_code` (`perm_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='权限点字典';

CREATE TABLE IF NOT EXISTS `admin_role_permission` (
    `id`        BIGINT      NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `role_code` VARCHAR(32) NOT NULL COMMENT '角色编码',
    `perm_code` VARCHAR(64) NOT NULL COMMENT '权限点编码',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_role_perm` (`role_code`, `perm_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='角色-权限点映射';

-- 告警规则（worker 经 /internal/runtime-config/alerts 60s 热下发）
CREATE TABLE IF NOT EXISTS `alert_rule` (
    `id`                   BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `rule_code`            VARCHAR(64)  NOT NULL COMMENT '规则编码（告警去重键组成部分）',
    `rule_name`            VARCHAR(128) NOT NULL COMMENT '规则名称',
    `rule_type`            VARCHAR(32)  NOT NULL COMMENT 'RUNNING_TIMEOUT/TOKEN_EXCESS/TASK_FAILED/PENDING_STUCK/CALLBACK_DEAD_LETTER/WATCHDOG_INTERVENTION',
    `skill_code`           VARCHAR(128) NULL COMMENT '限定 Skill 编码；NULL=全部 Skill',
    `threshold_value`      BIGINT       NULL COMMENT '阈值：秒（超时类）/ token 数（超量类）/ 次数',
    `severity`             VARCHAR(16)  NOT NULL DEFAULT 'WARN' COMMENT 'INFO/WARN/CRITICAL',
    `channels`             VARCHAR(128) NOT NULL DEFAULT 'feishu,record' COMMENT '通知通道：feishu=飞书 webhook record=仅落库',
    `dedup_window_seconds` INT          NOT NULL DEFAULT 86400 COMMENT '同任务同规则去重窗口（秒）',
    `enabled`              TINYINT      NOT NULL DEFAULT 1 COMMENT '1=启用 0=停用',
    `created_at`           DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`           DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最后更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_rule_code` (`rule_code`),
    KEY `idx_rule_type_enabled` (`rule_type`, `enabled`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='告警规则';

-- 告警记录（待处理数 = status=PENDING 计数；同任务同规则单条，重复触发刷 last_seen_at）
CREATE TABLE IF NOT EXISTS `alert_record` (
    `id`            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `rule_id`       BIGINT       NULL COMMENT '触发规则 id（legacy 阈值告警为 NULL）',
    `rule_code`     VARCHAR(64)  NOT NULL COMMENT '规则编码（legacy 告警写 legacy.running-timeout 等）',
    `rule_type`     VARCHAR(32)  NOT NULL COMMENT '同 alert_rule.rule_type',
    `severity`      VARCHAR(16)  NOT NULL DEFAULT 'WARN' COMMENT 'INFO/WARN/CRITICAL',
    `status`        VARCHAR(16)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/ACKED/RESOLVED',
    `task_id`       VARCHAR(64)  NULL COMMENT '关联任务（backlog 类可 NULL）',
    `skill_code`    VARCHAR(128) NULL COMMENT 'Skill 编码',
    `tenant_id`     VARCHAR(64)  NULL COMMENT '租户标识',
    `title`         VARCHAR(256) NOT NULL COMMENT '告警标题',
    `content`       TEXT         NULL COMMENT '告警正文',
    `detail`        JSON         NULL COMMENT '扩展明细（耗时/tokens/错误码等）',
    `notified`      TINYINT      NOT NULL DEFAULT 0 COMMENT '飞书是否已推送',
    `first_seen_at` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '首次触发时间',
    `last_seen_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '最近触发时间',
    `ack_by`        VARCHAR(64)  NULL COMMENT '认领人（admin username）',
    `ack_at`        DATETIME     NULL COMMENT '认领时间',
    `ack_note`      VARCHAR(512) NULL COMMENT '认领备注',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_task_rule` (`task_id`, `rule_code`),
    KEY `idx_alert_status_time` (`status`, `first_seen_at`),
    KEY `idx_alert_task` (`task_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='告警记录';

-- 逐次模型调用明细（token 消耗与费用；cost_points 由 gateway 落库时按 model_provider 费率折算）
CREATE TABLE IF NOT EXISTS `model_call` (
    `id`                BIGINT        NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `task_id`           VARCHAR(64)   NOT NULL COMMENT '关联执行任务ID',
    `tenant_id`         VARCHAR(64)   NULL COMMENT '租户标识',
    `skill_code`        VARCHAR(128)  NULL COMMENT 'Skill 编码',
    `seq`               INT           NOT NULL DEFAULT 0 COMMENT '任务内序号（与 task_id 联合防重）',
    `kind`              VARCHAR(16)   NOT NULL DEFAULT 'chat' COMMENT 'chat/embeddings/video',
    `alias`             VARCHAR(64)   NULL COMMENT '实际命中 alias（含 fallback 后）',
    `model_name`        VARCHAR(128)  NULL COMMENT '供应商侧模型名',
    `provider`          VARCHAR(64)   NULL COMMENT '供应商标识',
    `prompt_tokens`     INT           NULL COMMENT '输入 token',
    `completion_tokens` INT           NULL COMMENT '输出 token',
    `total_tokens`      INT           NULL COMMENT '总 token',
    `cost_points`       DECIMAL(12,4) NULL COMMENT '折算点数成本（费率 × token）',
    `duration_ms`       BIGINT        NULL COMMENT '调用耗时（毫秒）',
    `status`            VARCHAR(16)   NOT NULL DEFAULT 'OK' COMMENT 'OK/FAILED',
    `error_code`        VARCHAR(64)   NULL COMMENT '失败错误码',
    `created_at`        DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '调用时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_task_seq` (`task_id`, `seq`),
    KEY `idx_mc_task` (`task_id`),
    KEY `idx_mc_skill_created` (`skill_code`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='逐次模型调用明细';

-- skill_version 审计列（审核人/时间/驳回原因）
SET @ddl_sv_reviewer = (SELECT IF(COUNT(*) = 0,
    'ALTER TABLE skill_version ADD COLUMN reviewer VARCHAR(64) NULL COMMENT ''审核人（admin username）'' AFTER uploaded_by',
    'SELECT 1')
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'skill_version' AND COLUMN_NAME = 'reviewer');
PREPARE stmt3 FROM @ddl_sv_reviewer;
EXECUTE stmt3;
DEALLOCATE PREPARE stmt3;

SET @ddl_sv_reviewed_at = (SELECT IF(COUNT(*) = 0,
    'ALTER TABLE skill_version ADD COLUMN reviewed_at DATETIME NULL COMMENT ''审核时间'' AFTER reviewer',
    'SELECT 1')
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'skill_version' AND COLUMN_NAME = 'reviewed_at');
PREPARE stmt4 FROM @ddl_sv_reviewed_at;
EXECUTE stmt4;
DEALLOCATE PREPARE stmt4;

SET @ddl_sv_reject = (SELECT IF(COUNT(*) = 0,
    'ALTER TABLE skill_version ADD COLUMN reject_reason VARCHAR(512) NULL COMMENT ''驳回原因（status=2 时）'' AFTER reviewed_at',
    'SELECT 1')
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'skill_version' AND COLUMN_NAME = 'reject_reason');
PREPARE stmt5 FROM @ddl_sv_reject;
EXECUTE stmt5;
DEALLOCATE PREPARE stmt5;

-- 权限点字典（19 项；ON DUPLICATE 幂等，名称可随版本演进）
INSERT INTO admin_permission (perm_code, perm_name, group_name, sort_no) VALUES
    ('metrics:read',      '监控查看',   '监控',   1),
    ('skill:read',        '技能查看',   '技能',   1),
    ('skill:upload',      '上传技能',   '技能',   2),
    ('skill:review',      '审核版本',   '技能',   3),
    ('skill:publish',     '上架/下架',  '技能',   4),
    ('skill:rollback',    '版本回滚',   '技能',   5),
    ('skill:delete',      '删除技能',   '技能',   6),
    ('execution:read',    '执行查看',   '执行',   1),
    ('execution:manage',  '停止/重试',  '执行',   2),
    ('alert:read',        '告警查看',   '告警',   1),
    ('alert:manage',      '告警管理',   '告警',   2),
    ('model:read',        '模型查看',   '模型',   1),
    ('model:manage',      '模型管理',   '模型',   2),
    ('kb:manage',         '知识库管理', '知识库', 1),
    ('key:read',          'Key查看',    '接入',   1),
    ('key:manage',        'Key管理',    '接入',   2),
    ('user:manage',       '用户管理',   '系统',   1),
    ('sysconfig:read',    '配置查看',   '系统',   2),
    ('sysconfig:manage',  '配置管理',   '系统',   3)
ON DUPLICATE KEY UPDATE perm_name = VALUES(perm_name), group_name = VALUES(group_name), sort_no = VALUES(sort_no);

-- 预置角色
INSERT INTO admin_role (role_code, role_name, remark, builtin) VALUES
    ('SUPER_ADMIN',   '超级管理员', '全部权限',             1),
    ('SKILL_MANAGER', '技能管理',   '技能全生命周期',       1),
    ('REVIEWER',      '审核员',     '版本审核',             1),
    ('OPS',           '运维',       '执行/告警/模型运维',   1),
    ('VIEWER',        '只读',       '只读观察',             1)
ON DUPLICATE KEY UPDATE role_name = VALUES(role_name), builtin = 1;

-- 角色-权限映射
INSERT INTO admin_role_permission (role_code, perm_code) VALUES
    ('SUPER_ADMIN', 'metrics:read'), ('SUPER_ADMIN', 'skill:read'), ('SUPER_ADMIN', 'skill:upload'),
    ('SUPER_ADMIN', 'skill:review'), ('SUPER_ADMIN', 'skill:publish'), ('SUPER_ADMIN', 'skill:rollback'),
    ('SUPER_ADMIN', 'skill:delete'), ('SUPER_ADMIN', 'execution:read'), ('SUPER_ADMIN', 'execution:manage'),
    ('SUPER_ADMIN', 'alert:read'), ('SUPER_ADMIN', 'alert:manage'), ('SUPER_ADMIN', 'model:read'),
    ('SUPER_ADMIN', 'model:manage'), ('SUPER_ADMIN', 'kb:manage'), ('SUPER_ADMIN', 'key:read'),
    ('SUPER_ADMIN', 'key:manage'), ('SUPER_ADMIN', 'user:manage'), ('SUPER_ADMIN', 'sysconfig:read'),
    ('SUPER_ADMIN', 'sysconfig:manage'),
    ('SKILL_MANAGER', 'metrics:read'), ('SKILL_MANAGER', 'skill:read'), ('SKILL_MANAGER', 'skill:upload'),
    ('SKILL_MANAGER', 'skill:review'), ('SKILL_MANAGER', 'skill:publish'), ('SKILL_MANAGER', 'skill:rollback'),
    ('SKILL_MANAGER', 'skill:delete'), ('SKILL_MANAGER', 'execution:read'),
    ('REVIEWER', 'metrics:read'), ('REVIEWER', 'skill:read'), ('REVIEWER', 'skill:review'),
    ('OPS', 'metrics:read'), ('OPS', 'execution:read'), ('OPS', 'execution:manage'),
    ('OPS', 'alert:read'), ('OPS', 'alert:manage'), ('OPS', 'model:read'), ('OPS', 'key:read'),
    ('VIEWER', 'metrics:read'), ('VIEWER', 'skill:read'), ('VIEWER', 'execution:read'), ('VIEWER', 'alert:read')
ON DUPLICATE KEY UPDATE role_code = VALUES(role_code);

-- ============================================================
-- V2.2_1 增量（消耗看板：预算表 + 消耗权限点）
-- ============================================================

-- 消耗预算（月度；scope_value 用 '' 非 NULL，规避 MySQL 唯一索引 NULL 去重失效）
CREATE TABLE IF NOT EXISTS `budget` (
    `id`                  BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `scope_type`          VARCHAR(16)  NOT NULL COMMENT 'GLOBAL / TENANT / SKILL',
    `scope_value`         VARCHAR(128) NOT NULL DEFAULT '' COMMENT 'GLOBAL 为空串；TENANT=租户ID；SKILL=skillCode',
    `period_type`         VARCHAR(16)  NOT NULL DEFAULT 'MONTHLY' COMMENT '周期：MONTHLY（v1 仅月度）',
    `amount_points`       BIGINT       NOT NULL COMMENT '周期额度（点）',
    `alert_threshold_pct` INT          NOT NULL DEFAULT 80 COMMENT '告警阈值百分比（达阈值产生告警记录）',
    `enabled`             TINYINT      NOT NULL DEFAULT 1 COMMENT '1=启用 0=停用',
    `created_at`          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最后更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_budget_scope` (`scope_type`, `scope_value`, `period_type`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='消耗预算（月度）';

-- 权限点（消耗看板）
INSERT INTO admin_permission (perm_code, perm_name, group_name, sort_no) VALUES
    ('consumption:read',   '消耗查看',   '消耗',   1),
    ('consumption:manage', '预算管理',   '消耗',   2)
ON DUPLICATE KEY UPDATE perm_name = VALUES(perm_name), group_name = VALUES(group_name), sort_no = VALUES(sort_no);

INSERT INTO admin_role_permission (role_code, perm_code) VALUES
    ('SUPER_ADMIN', 'consumption:read'), ('SUPER_ADMIN', 'consumption:manage'),
    ('OPS', 'consumption:read'), ('OPS', 'consumption:manage'),
    ('VIEWER', 'consumption:read'), ('SKILL_MANAGER', 'consumption:read')
ON DUPLICATE KEY UPDATE role_code = VALUES(role_code);

-- ============================================================
-- V2.3_1 增量（租户双层限流配额、问题工单、单 Skill 监控索引）
-- ============================================================

-- ① 租户汇总配额（双层限流第 2 层；有行才启用租户级检查，行内 NULL=该维度不限）
CREATE TABLE IF NOT EXISTS `tenant_quota` (
    `id`          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `tenant_id`   VARCHAR(64)  NOT NULL COMMENT '租户标识',
    `qps`         INT          NULL COMMENT '租户聚合 QPS（NULL=不限）',
    `max_running` INT          NULL COMMENT '租户并发上限（NULL=回落 key 配额/全局默认）',
    `daily_limit` INT          NULL COMMENT '租户日调用量（NULL=不限）',
    `remark`      VARCHAR(256) NULL COMMENT '备注',
    `created_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最后更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_tenant_quota` (`tenant_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='租户汇总限流配额（双层限流第2层）';

-- ② 问题工单（告警/失败任务/手工三类来源；uk(type,source_id) 幂等转单）
CREATE TABLE IF NOT EXISTS `issue` (
    `id`              BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `ticket_no`       VARCHAR(40)  NOT NULL COMMENT '工单号 tk- 前缀全局唯一',
    `title`           VARCHAR(256) NOT NULL COMMENT '工单标题',
    `type`            VARCHAR(32)  NOT NULL COMMENT '来源类型：ALERT/EXECUTION_FAILED/MANUAL',
    `severity`        VARCHAR(16)  NOT NULL DEFAULT 'WARN' COMMENT 'INFO/WARN/CRITICAL',
    `status`          VARCHAR(16)  NOT NULL DEFAULT 'OPEN' COMMENT 'OPEN/FIXING/RESOLVED/CLOSED',
    `source_id`       VARCHAR(64)  NULL COMMENT '来源标识：alert_record.id 或 execution.task_id',
    `related_task_id` VARCHAR(64)  NULL COMMENT '关联执行任务（可跳执行详情）',
    `tenant_id`       VARCHAR(64)  NULL COMMENT '租户（从来源预填，筛选用）',
    `skill_code`      VARCHAR(128) NULL COMMENT 'Skill 编码（从来源预填，筛选用）',
    `description`     TEXT         NULL COMMENT '问题描述',
    `root_cause`      TEXT         NULL COMMENT '根因',
    `resolution`      TEXT         NULL COMMENT '解决方案（FIXING→RESOLVED 必填）',
    `assignee`        VARCHAR(64)  NULL COMMENT '负责人（admin username）',
    `created_by`      VARCHAR(64)  NOT NULL COMMENT '创建人（admin username）',
    `created_at`      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最后更新时间',
    `closed_at`       DATETIME     NULL COMMENT '关闭时间（仅 CLOSED 写入，不回退清除）',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_ticket_no` (`ticket_no`),
    UNIQUE KEY `uk_type_source` (`type`, `source_id`),
    KEY `idx_issue_status_time` (`status`, `created_at`),
    KEY `idx_issue_assignee` (`assignee`),
    KEY `idx_issue_task` (`related_task_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='问题工单（告警/失败任务/手工三类来源）';

-- ③ execution 补单 Skill 监控索引（存量库判存 ALTER；新库由上方基础 DDL 同步建全）
SET @ddl_idx_exec_skill = (SELECT IF(COUNT(*) = 0,
    'ALTER TABLE execution ADD INDEX idx_skill_created (skill_code, created_at)',
    'SELECT 1')
    FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'execution'
      AND INDEX_NAME = 'idx_skill_created');
PREPARE stmt_v231 FROM @ddl_idx_exec_skill;
EXECUTE stmt_v231;
DEALLOCATE PREPARE stmt_v231;

-- ④ 权限点种子（问题工单）
INSERT INTO admin_permission (perm_code, perm_name, group_name, sort_no) VALUES
    ('issue:read',   '工单查看',   '工单',   1),
    ('issue:manage', '工单管理',   '工单',   2)
ON DUPLICATE KEY UPDATE perm_name = VALUES(perm_name), group_name = VALUES(group_name), sort_no = VALUES(sort_no);

INSERT INTO admin_role_permission (role_code, perm_code) VALUES
    ('SUPER_ADMIN', 'issue:read'), ('SUPER_ADMIN', 'issue:manage'),
    ('OPS', 'issue:read'), ('OPS', 'issue:manage'),
    ('SKILL_MANAGER', 'issue:read'), ('VIEWER', 'issue:read')
ON DUPLICATE KEY UPDATE role_code = VALUES(role_code);

-- ============================================================
-- V3.0_1 增量（Agent 目录层：Agent 一等公民注册/版本/能力标签 + 执行归因）
-- 核心模型：Agent = 目录与治理实体，Skill = 执行资产；agent_version 绑定
-- skill_code+version 作运行体；执行时解析绑定复用受理五关（docs/ARCHITECTURE-AGENT-PLATFORM.md）
-- ============================================================

-- ① Agent 目录实体（运营代管登记；目录与治理一等公民）
CREATE TABLE IF NOT EXISTS `agent` (
    `id`              BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `tenant_id`       VARCHAR(64)  NOT NULL COMMENT '归属租户（解析=本租户优先→PUBLIC 回退，对齐 skill 语义）',
    `agent_code`      VARCHAR(128) NOT NULL COMMENT 'Agent 唯一编码，同租户下唯一',
    `name`            VARCHAR(256) NOT NULL COMMENT 'Agent 显示名称',
    `description`     TEXT         NULL    COMMENT 'Agent 简介（目录卡片展示）',
    `icon_url`        VARCHAR(512) NULL    COMMENT '图标地址（可选）',
    `visibility`      VARCHAR(16)  NOT NULL DEFAULT 'PRIVATE' COMMENT 'PRIVATE=仅本租户可见可调 PUBLIC=目录公开',
    `default_version` VARCHAR(32)  NULL    COMMENT '当前默认执行版本号（切换/回滚=改标记，秒级生效）',
    `sla_config`      JSON         NULL    COMMENT 'SLA 声明 {"expectDurationSeconds":300,"availability":"99.5","support":"..."}（展示与告警参考；执行超时真相仍为绑定 Skill 的 outputConfig.timeoutSeconds）',
    `cost_tag`        JSON         NULL    COMMENT '成本归属标签 {"costCenter":"...","project":"...","owner":"..."}（统计维度，非计费配置——计费真相为绑定 Skill 的 pricing_config）',
    `status`          TINYINT      NOT NULL DEFAULT 1 COMMENT '1=启用 0=禁用（禁用拒绝受理）',
    `created_by`      VARCHAR(64)  NOT NULL COMMENT '登记人（admin username）',
    `created_at`      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最后更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_tenant_agent` (`tenant_id`, `agent_code`),
    KEY `idx_agent_visibility` (`visibility`, `status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='Agent 目录实体：运行体绑定 agent_version';

-- ② Agent 版本（绑定 Skill 运行体 + Agent 级元数据载体；版本不覆盖，对齐 skill_version）
CREATE TABLE IF NOT EXISTS `agent_version` (
    `id`                 BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `agent_id`           BIGINT       NOT NULL COMMENT '关联 agent.id',
    `version`            VARCHAR(32)  NOT NULL COMMENT '语义化版本号，同一 agent 下唯一',
    `bind_skill_tenant`  VARCHAR(64)  NOT NULL COMMENT '绑定 Skill 归属租户（受理按此精确解析，不走 caller 两级回退，防同名劫持）',
    `bind_skill_code`    VARCHAR(128) NOT NULL COMMENT '绑定 Skill 编码（运行体；建议 AGENT 型，登记时校验存在且已发布版本）',
    `bind_skill_version` VARCHAR(32)  NULL    COMMENT '绑定 Skill 版本；NULL=受理时固化该 Skill 当前默认版本（审核页强提示复现性影响；后续阶段收紧为发布时固化）',
    `config`             JSON         NULL    COMMENT 'Agent 级运行配置，V3.0 仅存储不消费（向前兼容：{"modelPreference":{},"toolGrants":[],"memory":{},"workflowRef":"..."}）',
    `changelog`          TEXT         NULL    COMMENT '版本说明',
    `status`             TINYINT      NOT NULL DEFAULT 0 COMMENT '0=待审核 1=已发布可执行 2=已废弃（终态，流转规则对齐 skill_version）',
    `created_by`         VARCHAR(64)  NOT NULL COMMENT '登记人',
    `reviewer`           VARCHAR(64)  NULL    COMMENT '审核人（审计列）',
    `reviewed_at`        DATETIME     NULL    COMMENT '审核时间',
    `reject_reason`      VARCHAR(512) NULL    COMMENT '驳回原因（status=2 时）',
    `created_at`         DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_agent_version` (`agent_id`, `version`),
    KEY `idx_av_bind_skill` (`bind_skill_tenant`, `bind_skill_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='Agent 版本：skill 绑定运行体 + Agent 元数据';

-- ③ 能力标签字典（业务能力标签，决定目录检索与路由；区别于 skill.required_abilities 的平台资源能力 llm-text/video/kb——后者决定沙箱镜像）
CREATE TABLE IF NOT EXISTS `agent_capability` (
    `id`              BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `capability_code` VARCHAR(64)  NOT NULL COMMENT '能力编码（如 copywriting/data-analysis/legal-review）',
    `capability_name` VARCHAR(128) NOT NULL COMMENT '能力名称',
    `group_name`      VARCHAR(32)  NULL    COMMENT '分组（目录筛选）',
    `description`     VARCHAR(512) NULL    COMMENT '说明',
    `enabled`         TINYINT      NOT NULL DEFAULT 1 COMMENT '1=启用 0=停用',
    `sort_no`         INT          NOT NULL DEFAULT 0 COMMENT '排序',
    `created_at`      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最后更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_capability_code` (`capability_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='Agent 能力标签字典（运营维护）';

-- ④ 版本-能力关联（路由打分数据源；挂版本不挂主表：能力随版本演进，目录按 default_version 检索）
CREATE TABLE IF NOT EXISTS `agent_capability_rel` (
    `id`               BIGINT      NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `agent_version_id` BIGINT      NOT NULL COMMENT '关联 agent_version.id',
    `capability_code`  VARCHAR(64) NOT NULL COMMENT '能力编码',
    `weight`           INT         NOT NULL DEFAULT 1 COMMENT '打分权重（路由排序）',
    `created_at`       DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_av_capability` (`agent_version_id`, `capability_code`),
    KEY `idx_cap_rel_code` (`capability_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='Agent 版本-能力标签关联';

-- ⑤ execution 加列（Agent 执行归因快照；nullable 对 worker 显式列清单零影响；存量库判存 ALTER）
SET @ddl_exec_agent_code = (SELECT IF(COUNT(*) = 0,
    'ALTER TABLE execution ADD COLUMN agent_code VARCHAR(128) NULL AFTER skill_version',
    'SELECT 1')
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'execution' AND COLUMN_NAME = 'agent_code');
PREPARE stmt_v301a FROM @ddl_exec_agent_code;
EXECUTE stmt_v301a;
DEALLOCATE PREPARE stmt_v301a;

SET @ddl_exec_agent_version = (SELECT IF(COUNT(*) = 0,
    'ALTER TABLE execution ADD COLUMN agent_version VARCHAR(32) NULL AFTER agent_code',
    'SELECT 1')
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'execution' AND COLUMN_NAME = 'agent_version');
PREPARE stmt_v301b FROM @ddl_exec_agent_version;
EXECUTE stmt_v301b;
DEALLOCATE PREPARE stmt_v301b;

SET @ddl_exec_agent_id = (SELECT IF(COUNT(*) = 0,
    'ALTER TABLE execution ADD COLUMN agent_id BIGINT NULL AFTER agent_version',
    'SELECT 1')
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'execution' AND COLUMN_NAME = 'agent_id');
PREPARE stmt_v301c FROM @ddl_exec_agent_id;
EXECUTE stmt_v301c;
DEALLOCATE PREPARE stmt_v301c;

SET @ddl_idx_exec_agent = (SELECT IF(COUNT(*) = 0,
    'ALTER TABLE execution ADD INDEX idx_agent_created (agent_code, created_at)',
    'SELECT 1')
    FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'execution'
      AND INDEX_NAME = 'idx_agent_created');
PREPARE stmt_v301d FROM @ddl_idx_exec_agent;
EXECUTE stmt_v301d;
DEALLOCATE PREPARE stmt_v301d;

-- ⑥ 权限点种子（Agent 管理）
INSERT INTO admin_permission (perm_code, perm_name, group_name, sort_no) VALUES
    ('agent:read',     'Agent 查看',   'Agent', 1),
    ('agent:register', 'Agent 登记',   'Agent', 2),
    ('agent:review',   'Agent 审核',   'Agent', 3),
    ('agent:publish',  'Agent 上下架', 'Agent', 4),
    ('agent:delete',   'Agent 删除',   'Agent', 5)
ON DUPLICATE KEY UPDATE perm_name = VALUES(perm_name), group_name = VALUES(group_name), sort_no = VALUES(sort_no);

INSERT INTO admin_role_permission (role_code, perm_code) VALUES
    ('SUPER_ADMIN', 'agent:read'), ('SUPER_ADMIN', 'agent:register'), ('SUPER_ADMIN', 'agent:review'),
    ('SUPER_ADMIN', 'agent:publish'), ('SUPER_ADMIN', 'agent:delete'),
    ('SKILL_MANAGER', 'agent:read'), ('SKILL_MANAGER', 'agent:register'), ('SKILL_MANAGER', 'agent:publish'),
    ('REVIEWER', 'agent:read'), ('REVIEWER', 'agent:review'),
    ('OPS', 'agent:read'), ('VIEWER', 'agent:read')
ON DUPLICATE KEY UPDATE role_code = VALUES(role_code);

-- ============================================================
-- V3.1_1 增量（画布编排引擎：workflow DAG 定义/运行/节点运行 + 权限点）
-- 节点类型 START/END/AGENT/INTENT（内置意图识别）；条件边 = 自动路由；
-- 每个 AGENT 节点 = 一次既有受理（计费/限流/观测自然继承）
-- ============================================================

-- ① 编排定义（画布保存的 DAG；版本不覆盖语义 = 每次保存 revision+1，历史图不回放）
CREATE TABLE IF NOT EXISTS `workflow_definition` (
    `id`            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `workflow_code` VARCHAR(128) NOT NULL COMMENT '编排唯一编码（平台级，运营代管）',
    `name`          VARCHAR(256) NOT NULL COMMENT '编排名称',
    `description`   TEXT         NULL    COMMENT '描述',
    `graph`         JSON         NOT NULL COMMENT 'DAG 图 DSL {"nodes":[{key,type,name,x,y,config}],"edges":[{from,to,condition}]}；节点类型 START/END/AGENT/INTENT；条件边 condition={"intent":"label"} 支持通配 *',
    `status`        TINYINT      NOT NULL DEFAULT 0 COMMENT '0=草稿 1=已发布（可运行） 2=停用',
    `revision`      INT          NOT NULL DEFAULT 1 COMMENT '保存版本号（每次保存 +1）',
    `created_by`    VARCHAR(64)  NOT NULL COMMENT '创建人',
    `created_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最后更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_workflow_code` (`workflow_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='画布编排 DAG 定义';

-- ② 编排运行（一次画布试运行/触发 = 一个 run）
CREATE TABLE IF NOT EXISTS `workflow_run` (
    `id`            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `run_id`        VARCHAR(64)  NOT NULL COMMENT '全局唯一运行ID（run_ 前缀）',
    `workflow_id`   BIGINT       NOT NULL COMMENT '关联 workflow_definition.id',
    `workflow_code` VARCHAR(128) NOT NULL COMMENT '编排编码（冗余，检索用）',
    `graph_snapshot` JSON        NULL    COMMENT '运行时图快照（防定义变更影响在途 run）',
    `instructions`  TEXT         NULL    COMMENT '运行入参：自然语言指令',
    `context`       JSON         NULL    COMMENT '运行入参：上下文',
    `wf_context`    JSON         NULL    COMMENT '工作流共享上下文（节点输出合并到此处流转）',
    `status`        VARCHAR(16)  NOT NULL DEFAULT 'RUNNING' COMMENT 'RUNNING/SUCCEEDED/FAILED/PARTIAL/CANCELLED',
    `error_message` TEXT         NULL    COMMENT '失败原因',
    `triggered_by`  VARCHAR(64)  NOT NULL COMMENT '触发人',
    `created_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `finished_at`   DATETIME     NULL    COMMENT '结束时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_run_id` (`run_id`),
    KEY `idx_run_wf_time` (`workflow_code`, `id`),
    KEY `idx_run_status` (`status`, `id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='编排运行记录';

-- ③ 节点运行（每节点一次状态推进；AGENT 节点挂 execution 任务）
CREATE TABLE IF NOT EXISTS `workflow_node_run` (
    `id`            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `run_id`        VARCHAR(64)  NOT NULL COMMENT '关联 workflow_run.run_id',
    `node_key`      VARCHAR(64)  NOT NULL COMMENT '图内节点 key',
    `node_type`     VARCHAR(16)  NOT NULL COMMENT 'START/END/AGENT/INTENT',
    `node_name`     VARCHAR(128) NULL    COMMENT '节点显示名',
    `agent_code`    VARCHAR(128) NULL    COMMENT 'AGENT 节点绑定的 Agent（冗余）',
    `status`        VARCHAR(16)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/RUNNING/SUCCEEDED/FAILED/SKIPPED',
    `seq`           INT          NOT NULL DEFAULT 0 COMMENT '同 run 内推进序号',
    `task_id`       VARCHAR(64)  NULL    COMMENT 'AGENT 节点受理的任务（可跳执行详情）',
    `output`        JSON         NULL    COMMENT '节点输出（INTENT=intent 标签；AGENT=产物摘要+说明）',
    `error_message` TEXT         NULL    COMMENT '失败原因',
    `attempts`      INT          NOT NULL DEFAULT 0 COMMENT '受理次数',
    `created_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `started_at`    DATETIME     NULL    COMMENT '开始时间',
    `finished_at`   DATETIME     NULL    COMMENT '结束时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_run_node` (`run_id`, `node_key`),
    KEY `idx_node_task` (`task_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='编排节点运行';

-- ④ 权限点种子（画布编排）
INSERT INTO admin_permission (perm_code, perm_name, group_name, sort_no) VALUES
    ('workflow:read',    '编排查看',   '编排', 1),
    ('workflow:manage',  '编排管理',   '编排', 2),
    ('workflow:run',     '编排运行',   '编排', 3)
ON DUPLICATE KEY UPDATE perm_name = VALUES(perm_name), group_name = VALUES(group_name), sort_no = VALUES(sort_no);

INSERT INTO admin_role_permission (role_code, perm_code) VALUES
    ('SUPER_ADMIN', 'workflow:read'), ('SUPER_ADMIN', 'workflow:manage'), ('SUPER_ADMIN', 'workflow:run'),
    ('SKILL_MANAGER', 'workflow:read'), ('SKILL_MANAGER', 'workflow:manage'), ('SKILL_MANAGER', 'workflow:run'),
    ('OPS', 'workflow:read'), ('VIEWER', 'workflow:read')
ON DUPLICATE KEY UPDATE role_code = VALUES(role_code);

-- ============================================================
-- V3.2_1 增量（远程 Agent 运行时：REMOTE_MCP + Nacos 注册发现）
-- Agent 执行体双形态：SANDBOX=平台沙箱跑 Skill 包；REMOTE_MCP=业务服务自持，
-- 经 Nacos 注册发现、MCP Streamable HTTP 协议调用，平台只做目录/治理/路由/观测
-- ============================================================

-- agent_version 补运行时类型（判存 PREPARE 幂等加列）
SET @ddl_av_runtime = (SELECT IF(COUNT(*) = 0,
    'ALTER TABLE agent_version ADD COLUMN runtime_type VARCHAR(16) NOT NULL DEFAULT ''SANDBOX'' COMMENT ''运行时：SANDBOX=平台沙箱执行绑定 Skill REMOTE_MCP=远程 MCP 服务（业务自持，Nacos 发现）'' AFTER bind_skill_version',
    'SELECT 1')
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'agent_version' AND COLUMN_NAME = 'runtime_type');
PREPARE stmt_v321 FROM @ddl_av_runtime;
EXECUTE stmt_v321;
DEALLOCATE PREPARE stmt_v321;

-- 放宽绑定列：REMOTE_MCP 版本无 Skill 运行体（MODIFY 幂等，重复执行安全）
ALTER TABLE agent_version MODIFY COLUMN bind_skill_tenant VARCHAR(64) NULL COMMENT '绑定 Skill 归属租户（SANDBOX 必填；REMOTE_MCP 为 NULL，受理按 runtime_type 分派）';
ALTER TABLE agent_version MODIFY COLUMN bind_skill_code VARCHAR(128) NULL COMMENT '绑定 Skill 编码（SANDBOX 运行体；REMOTE_MCP 为 NULL）';

-- 远程调用配置进 config JSON（不另加列）：{"serviceName":"mcp-agent-xxx","tool":"run","endpointOverride":"http://...","timeoutMs":120000}

-- ============================================================
-- V3.3_1 增量（MCP 注册中心：mcp_server 目录 + mcp_tool 聚合 + agent_tool_grant 授权）
-- Nacos 管实例发现，平台管业务注册（目录/授权/健康/计费口径）；MCP 调用经平台代理可治理
-- ============================================================

-- ① MCP Server 目录（业务级注册：这是谁的、什么能力、谁能调）
CREATE TABLE IF NOT EXISTS `mcp_server` (
    `id`            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `server_code`   VARCHAR(128) NOT NULL COMMENT 'MCP Server 唯一编码（目录检索/编排引用主体）',
    `name`          VARCHAR(256) NOT NULL COMMENT '显示名称',
    `description`   TEXT         NULL    COMMENT '能力描述（目录/检索）',
    `endpoint_override` VARCHAR(512) NULL COMMENT '直连端点（本地/测试；如 http://host:port/mcp）。NULL=走 Nacos 发现',
    `nacos_service_name` VARCHAR(128) NULL COMMENT 'Nacos 服务名（生产推荐；端点=服务地址+/mcp）。与 endpoint_override 二选一',
    `auth_type`     VARCHAR(16)  NOT NULL DEFAULT 'NONE' COMMENT 'NONE/BEARER/HEADER（调用时注入鉴权头）',
    `auth_header`   VARCHAR(64)  NULL    COMMENT '自定义鉴权头名（auth_type=HEADER 时）',
    `auth_credential_cipher` VARCHAR(512) NULL COMMENT '凭据（AES 加密存储，CryptoService 同源）',
    `tags`          JSON         NULL    COMMENT '标签 ["erp","inventory"]（目录检索）',
    `status`        TINYINT      NOT NULL DEFAULT 1 COMMENT '1=启用 0=停用（停用拒绝调用/不参与健康探测）',
    `health_status` VARCHAR(16)  NULL    COMMENT 'UP/DOWN/UNKNOWN（最近一次 ping + tools/list 探测结果）',
    `health_checked_at` DATETIME NULL    COMMENT '最近探测时间',
    `last_error`    VARCHAR(512) NULL    COMMENT '最近探测/调用错误',
    `created_by`    VARCHAR(64)  NOT NULL COMMENT '登记人',
    `created_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最后更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_server_code` (`server_code`),
    KEY `idx_mcp_status` (`status`, `id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='MCP Server 注册目录（业务级注册与治理）';

-- ② 工具聚合（tools/list 拉取缓存：目录检索"找一个能查库存的工具"的数据源）
CREATE TABLE IF NOT EXISTS `mcp_tool` (
    `id`            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `server_id`     BIGINT       NOT NULL COMMENT '关联 mcp_server.id',
    `tool_name`     VARCHAR(128) NOT NULL COMMENT '工具名（tools/list）',
    `description`   VARCHAR(512) NULL    COMMENT '工具描述',
    `input_schema`  TEXT         NULL    COMMENT '入参 JSON Schema（调用侧表单生成依据）',
    `enabled`       TINYINT      NOT NULL DEFAULT 1 COMMENT '1=可调用 0=停用',
    `updated_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最近刷新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_server_tool` (`server_id`, `tool_name`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='MCP 工具聚合（tools/list 缓存）';

-- ③ per-Agent 工具授权（哪些 Agent 能用哪些工具；未授权经网关代理调用 403）
CREATE TABLE IF NOT EXISTS `agent_tool_grant` (
    `id`               BIGINT      NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `agent_version_id` BIGINT      NOT NULL COMMENT '授权主体：agent_version.id',
    `tool_id`          BIGINT      NOT NULL COMMENT '授权对象：mcp_tool.id',
    `scope`            JSON        NULL    COMMENT '约束（参数级/配额，预留）',
    `granted_by`       VARCHAR(64) NOT NULL COMMENT '授权人',
    `created_at`       DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '授权时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_version_tool` (`agent_version_id`, `tool_id`),
    KEY `idx_grant_version` (`agent_version_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='per-Agent MCP 工具授权';

-- ④ 权限点种子
INSERT INTO admin_permission (perm_code, perm_name, group_name, sort_no) VALUES
    ('mcp:read',   'MCP 查看',   'MCP', 1),
    ('mcp:manage', 'MCP 管理',   'MCP', 2)
ON DUPLICATE KEY UPDATE perm_name = VALUES(perm_name), group_name = VALUES(group_name), sort_no = VALUES(sort_no);

INSERT INTO admin_role_permission (role_code, perm_code) VALUES
    ('SUPER_ADMIN', 'mcp:read'), ('SUPER_ADMIN', 'mcp:manage'),
    ('SKILL_MANAGER', 'mcp:read'), ('SKILL_MANAGER', 'mcp:manage'),
    ('OPS', 'mcp:read'), ('VIEWER', 'mcp:read')
ON DUPLICATE KEY UPDATE role_code = VALUES(role_code);

-- ============================================================
-- V3.4_1 增量（对话会话：agent_session + agent_session_message）
-- 对话型 Agent（REMOTE_MCP 运行时）的多轮会话存储与历史窗口；
-- 调用方凭 AppKey 收发，平台管会话状态/上下文注入/审计留存
-- ============================================================

CREATE TABLE IF NOT EXISTS `agent_session` (
    `id`              BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `session_id`      VARCHAR(64)  NOT NULL COMMENT '全局唯一会话ID（sess_ 前缀）',
    `agent_id`        BIGINT       NOT NULL COMMENT '关联 agent.id',
    `agent_code`      VARCHAR(128) NOT NULL COMMENT 'Agent 编码（冗余，检索用）',
    `agent_version`   VARCHAR(32)  NOT NULL COMMENT '会话时的 Agent 版本（快照）',
    `tenant_id`       VARCHAR(64)  NOT NULL COMMENT '租户标识',
    `app_key_id`      VARCHAR(64)  NOT NULL COMMENT '发起会话的 AppKey（隔离边界）',
    `title`           VARCHAR(256) NULL    COMMENT '会话标题（首条用户消息截断）',
    `status`          VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/ARCHIVED',
    `message_count`   INT          NOT NULL DEFAULT 0 COMMENT '消息数（含双方）',
    `last_message_at` DATETIME     NULL    COMMENT '最近消息时间',
    `created_at`      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最后更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_session_id` (`session_id`),
    KEY `idx_sess_agent_time` (`agent_code`, `id`),
    KEY `idx_sess_tenant` (`tenant_id`, `id`),
    KEY `idx_sess_key` (`app_key_id`, `id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='Agent 对话会话（REMOTE_MCP 运行时）';

CREATE TABLE IF NOT EXISTS `agent_session_message` (
    `id`         BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `session_id` VARCHAR(64)  NOT NULL COMMENT '关联会话',
    `seq`        INT          NOT NULL COMMENT '会话内序号（从 1 递增，含双方）',
    `role`       VARCHAR(16)  NOT NULL COMMENT 'USER/ASSISTANT',
    `content`    TEXT         NOT NULL COMMENT '消息内容',
    `meta`       JSON         NULL    COMMENT '扩展（延迟/工具轨迹等）',
    `created_at` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_session_seq` (`session_id`, `seq`),
    KEY `idx_msg_session` (`session_id`, `id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='会话消息（多轮上下文与审计留存）';

-- ============================================================
-- V3.5_1 增量（评测体系：评测集/用例/运行/用例结果 + 发布门禁 + 权限）
-- 质量回归：数据集批量跑 Agent → 规则/LLM-as-judge 评分 → 通过率报告；
-- 评测集可绑发布门禁（Agent 发布前必须最新评测达标）
-- ============================================================

-- ① 评测集（绑定默认被测 Agent；judge_alias 为 LLM_JUDGE 用例的判分模型）
CREATE TABLE IF NOT EXISTS `eval_dataset` (
    `id`              BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `dataset_code`    VARCHAR(128) NOT NULL COMMENT '评测集唯一编码',
    `name`            VARCHAR(256) NOT NULL COMMENT '名称',
    `description`     TEXT         NULL    COMMENT '描述',
    `target_agent_code` VARCHAR(128) NOT NULL COMMENT '默认被测 Agent 编码',
    `judge_alias`     VARCHAR(64)  NULL    COMMENT 'LLM_JUDGE 判分模型 alias（NULL=默认 llm-text；走模型网关）',
    `pass_threshold`  INT          NOT NULL DEFAULT 60 COMMENT 'LLM_JUDGE 通过分阈值（0-100）',
    `gate_enabled`    TINYINT      NOT NULL DEFAULT 0 COMMENT '1=发布门禁（Agent 发布该数据集目标版本前须最新评测达标）',
    `min_pass_rate`   INT          NOT NULL DEFAULT 80 COMMENT '门禁最低通过率（0-100）',
    `status`          TINYINT      NOT NULL DEFAULT 1 COMMENT '1=启用 0=停用',
    `created_by`      VARCHAR(64)  NOT NULL COMMENT '创建人',
    `created_at`      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最后更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_dataset_code` (`dataset_code`),
    KEY `idx_eval_target` (`target_agent_code`, `id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='评测集（质量回归）';

-- ② 评测用例
CREATE TABLE IF NOT EXISTS `eval_case` (
    `id`           BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `dataset_id`   BIGINT       NOT NULL COMMENT '关联 eval_dataset.id',
    `name`         VARCHAR(128) NOT NULL COMMENT '用例名',
    `sort_no`      INT          NOT NULL DEFAULT 0 COMMENT '排序',
    `input`        TEXT         NOT NULL COMMENT '输入（用户消息/指令）',
    `expected`     JSON         NULL    COMMENT '期望：{"keywords":["a","b"],"pattern":"正则","reference":"参考答案"}（按 scoring_type 解释）',
    `scoring_type` VARCHAR(16)  NOT NULL DEFAULT 'CONTAINS_ALL' COMMENT 'CONTAINS_ALL/CONTAINS_ANY/REGEX/LLM_JUDGE',
    `enabled`      TINYINT      NOT NULL DEFAULT 1 COMMENT '1=参与评测 0=跳过',
    `created_at`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最后更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_dataset_case_name` (`dataset_id`, `name`),
    KEY `idx_case_dataset` (`dataset_id`, `sort_no`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='评测用例';

-- ③ 评测运行（一次批量执行）
CREATE TABLE IF NOT EXISTS `eval_run` (
    `id`            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `run_id`        VARCHAR(64)  NOT NULL COMMENT '全局唯一（evalr_ 前缀）',
    `dataset_id`    BIGINT       NOT NULL COMMENT '关联评测集',
    `dataset_code`  VARCHAR(128) NOT NULL COMMENT '评测集编码（冗余）',
    `target_agent_code` VARCHAR(128) NOT NULL COMMENT '被测 Agent',
    `target_version` VARCHAR(32) NOT NULL COMMENT '被测版本（受理时快照）',
    `runtime_type`  VARCHAR(16)  NOT NULL DEFAULT 'SANDBOX' COMMENT '被测运行时（SANDBOX/REMOTE_MCP）',
    `concurrency`   INT          NOT NULL DEFAULT 3 COMMENT '并发度',
    `timeout_ms`    BIGINT       NOT NULL DEFAULT 60000 COMMENT '单用例超时',
    `judge_alias`   VARCHAR(64)  NULL    COMMENT '本次判分模型（快照）',
    `wf_context`    JSON         NULL    COMMENT '工作流共享上下文（节点输出合并到此处流转）',
    `status`        VARCHAR(16)  NOT NULL DEFAULT 'RUNNING' COMMENT 'RUNNING/SUCCEEDED/FAILED/PARTIAL/CANCELLED',
    `total`         INT          NOT NULL DEFAULT 0 COMMENT '用例总数（enabled）',
    `passed`        INT          NOT NULL DEFAULT 0,
    `failed`        INT          NOT NULL DEFAULT 0,
    `error_count`   INT          NOT NULL DEFAULT 0 COMMENT '执行错误（超时/异常，单独统计不入通过率分母）',
    `pass_rate`     INT          NULL    COMMENT '通过率 = passed/(total-error)*100 取整（error=total 时 NULL）',
    `avg_score`     DECIMAL(5,1) NULL    COMMENT '平均分（有分数用例）',
    `p95_latency_ms` BIGINT      NULL    COMMENT '用例延迟 P95',
    `error_message` TEXT         NULL    COMMENT '失败原因',
    `triggered_by`  VARCHAR(64)  NOT NULL COMMENT '触发人',
    `created_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `finished_at`   DATETIME     NULL    COMMENT '结束时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_eval_run_id` (`run_id`),
    KEY `idx_eval_run_ds` (`dataset_id`, `id`),
    KEY `idx_eval_run_target` (`target_agent_code`, `id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='评测运行';

-- ④ 用例结果
CREATE TABLE IF NOT EXISTS `eval_case_result` (
    `id`            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `run_id`        VARCHAR(64)  NOT NULL COMMENT '关联运行',
    `case_id`       BIGINT       NOT NULL COMMENT '关联用例',
    `case_name`     VARCHAR(128) NOT NULL COMMENT '用例名（冗余）',
    `seq`           INT          NOT NULL DEFAULT 0 COMMENT '序号',
    `status`        VARCHAR(16)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/RUNNING/PASSED/FAILED/ERROR/SKIPPED',
    `score`         DECIMAL(5,1) NULL    COMMENT '得分（0-100；规则类 0 或命中比*100）',
    `input`         TEXT         NULL    COMMENT '输入快照',
    `actual_output` TEXT         NULL    COMMENT '实际输出（截断留存）',
    `expected`      JSON         NULL    COMMENT '期望快照',
    `judge_detail`  JSON         NULL    COMMENT '评分明细 {"mode":...,"hit":[],"miss":[],"score":...,"reason":...}',
    `latency_ms`    BIGINT       NULL    COMMENT '执行耗时',
    `error_message` TEXT         NULL    COMMENT '错误信息',
    `started_at`    DATETIME     NULL,
    `finished_at`   DATETIME     NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_run_case` (`run_id`, `case_id`),
    KEY `idx_result_run` (`run_id`, `status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='评测用例结果';

-- ⑤ 权限点
INSERT INTO admin_permission (perm_code, perm_name, group_name, sort_no) VALUES
    ('eval:read',   '评测查看',   '评测', 1),
    ('eval:manage', '评测管理',   '评测', 2)
ON DUPLICATE KEY UPDATE perm_name = VALUES(perm_name), group_name = VALUES(group_name), sort_no = VALUES(sort_no);

INSERT INTO admin_role_permission (role_code, perm_code) VALUES
    ('SUPER_ADMIN', 'eval:read'), ('SUPER_ADMIN', 'eval:manage'),
    ('SKILL_MANAGER', 'eval:read'), ('SKILL_MANAGER', 'eval:manage'),
    ('REVIEWER', 'eval:read'), ('OPS', 'eval:read'), ('VIEWER', 'eval:read')
ON DUPLICATE KEY UPDATE role_code = VALUES(role_code);

-- ============================================================
-- V3.6_1 增量（治理纵深：管理面审计日志 + per-Agent 配额）
-- 审计：拦截器统一捕获管理面变更，异步批量落库，仅提供查询（防篡改语义）
-- 配额：配额链第三层（Key→租户→Agent），引擎/评测系统 Key 自动豁免
-- ============================================================

CREATE TABLE IF NOT EXISTS `audit_log` (
    `id`          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `occurred_at` DATETIME(3)  NOT NULL COMMENT '发生时间（毫秒精度）',
    `actor_type`  VARCHAR(16)  NOT NULL COMMENT 'ADMIN/SYSTEM/ANONYMOUS',
    `actor`       VARCHAR(64)  NOT NULL COMMENT '操作人（admin username / anonymous）',
    `method`      VARCHAR(8)   NOT NULL COMMENT 'HTTP 方法',
    `path`        VARCHAR(256) NOT NULL COMMENT '请求路径',
    `resource_type` VARCHAR(32) NULL    COMMENT '资源类型（AGENT/SKILL/KEY/MCP/WORKFLOW/EVAL...）',
    `resource_id` VARCHAR(128) NULL    COMMENT '资源标识（路径主标识）',
    `status_code` INT          NOT NULL COMMENT '响应码',
    `result`      VARCHAR(16)  NOT NULL COMMENT 'OK/DENIED/ERROR',
    `detail`      JSON         NULL    COMMENT '参数摘要（机密字段脱敏，截断 4KB）',
    `ip`          VARCHAR(45)  NULL    COMMENT '来源 IP',
    `user_agent`  VARCHAR(256) NULL    COMMENT 'UA',
    `latency_ms`  BIGINT       NULL    COMMENT '耗时',
    PRIMARY KEY (`id`),
    KEY `idx_audit_time` (`occurred_at`),
    KEY `idx_audit_actor` (`actor`, `occurred_at`),
    KEY `idx_audit_path` (`path`, `occurred_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='管理面审计日志（仅查询，无更新/删除端点）';

CREATE TABLE IF NOT EXISTS `agent_quota` (
    `id`          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `agent_code`  VARCHAR(128) NOT NULL COMMENT 'Agent 编码（uk）',
    `qps`         INT          NULL    COMMENT 'Agent 维度 QPS（NULL=不限）',
    `daily_limit` INT          NULL    COMMENT 'Agent 维度日调用量（NULL=不限）',
    `enabled`     TINYINT      NOT NULL DEFAULT 1 COMMENT '1=启用 0=停用',
    `remark`      VARCHAR(256) NULL    COMMENT '备注',
    `created_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最后更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_agent_quota_code` (`agent_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='per-Agent 配额（配额链第三层）';

-- ⑦ 权限点种子（审计）
INSERT INTO admin_permission (perm_code, perm_name, group_name, sort_no) VALUES
    ('audit:read', '审计查看', '审计', 1)
ON DUPLICATE KEY UPDATE perm_name = VALUES(perm_name), group_name = VALUES(group_name), sort_no = VALUES(sort_no);

INSERT INTO admin_role_permission (role_code, perm_code) VALUES
    ('SUPER_ADMIN', 'audit:read'),
    ('OPS', 'audit:read')
ON DUPLICATE KEY UPDATE role_code = VALUES(role_code);

-- ============================================================
-- V3.8_1 增量（Harness SDK 运行侧遥测：Agent 内部工具级调用留痕）
-- 平台只观测远程调用的输入输出（execution_event / workflow_node_run），
-- Agent 内部的子调用 / 耗时 / 失败是盲区——由 SDK（agentgate-sdk
-- TelemetryReporter）批量回传本表，补全执行侧审计（仅查询，无更新/删除）
-- ============================================================

CREATE TABLE IF NOT EXISTS `agent_io_log` (
    `id`            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `agent_code`    VARCHAR(128) NOT NULL COMMENT 'Agent 编码（上报方声明）',
    `agent_version` VARCHAR(32)  NULL    COMMENT 'Agent 版本（上报方声明）',
    `tool`          VARCHAR(128) NULL    COMMENT 'MCP 工具名',
    `status`        VARCHAR(16)  NOT NULL COMMENT 'SUCCEEDED / FAILED',
    `duration_ms`   BIGINT       NULL    COMMENT '工具执行耗时（毫秒）',
    `error_message` VARCHAR(512) NULL    COMMENT '失败原因（截断）',
    `caller_hint`   VARCHAR(128) NULL    COMMENT '调用来源（remote-mcp / chat / eval）',
    `event_ts`      DATETIME(3)  NULL    COMMENT '事件发生时间（Agent 侧时钟，毫秒精度）',
    `created_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '入库时间',
    PRIMARY KEY (`id`),
    KEY `idx_agent_io_created` (`agent_code`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='远程 Agent 运行侧遥测（Harness SDK 上报，仅查询）';
