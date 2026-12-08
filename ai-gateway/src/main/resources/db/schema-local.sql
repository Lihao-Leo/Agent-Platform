-- =====================================================================
-- 本地/测试 schema（H2, MODE=MySQL）——JSON 列以 TEXT 承载（实体均按 String 映射）
-- =====================================================================

CREATE TABLE IF NOT EXISTS app_key (
    id               BIGINT AUTO_INCREMENT PRIMARY KEY,
    app_key_id       VARCHAR(64) NOT NULL,
    tenant_id        VARCHAR(64) NOT NULL,
    secret_cipher    VARCHAR(512) NOT NULL,
    quota            TEXT,
    callback_domains TEXT,
    status           TINYINT NOT NULL DEFAULT 1,
    created_at       DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at       DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_app_key UNIQUE (app_key_id)
);

CREATE INDEX IF NOT EXISTS idx_ak_tenant ON app_key (tenant_id);

CREATE TABLE IF NOT EXISTS skill (
    id                 BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id          VARCHAR(64) NOT NULL,
    skill_code         VARCHAR(128) NOT NULL,
    name               VARCHAR(256) NOT NULL,
    description        TEXT,
    visibility         VARCHAR(16) NOT NULL DEFAULT 'PRIVATE',
    kind               VARCHAR(16) NOT NULL DEFAULT 'CODE',
    required_abilities TEXT,
    output_config      TEXT,
    pricing_config     TEXT,
    invocation_spec    TEXT,
    kb_bindings        TEXT,
    telemetry_token    VARCHAR(64),
    default_version    VARCHAR(32),
    status             TINYINT NOT NULL DEFAULT 1,
    created_by         VARCHAR(64) NOT NULL,
    created_at         DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at         DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_tenant_skill UNIQUE (tenant_id, skill_code)
);

CREATE TABLE IF NOT EXISTS skill_version (
    id             BIGINT AUTO_INCREMENT PRIMARY KEY,
    skill_id       BIGINT NOT NULL,
    version        VARCHAR(32) NOT NULL,
    oss_key        VARCHAR(512) NOT NULL,
    oss_url        VARCHAR(1024),
    package_sha256 CHAR(64) NOT NULL,
    package_size   BIGINT NOT NULL,
    changelog      TEXT,
    status         TINYINT NOT NULL DEFAULT 0,
    uploaded_by    VARCHAR(64) NOT NULL,
    reviewer       VARCHAR(64),
    reviewed_at    DATETIME,
    reject_reason  VARCHAR(512),
    created_at     DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_skill_version UNIQUE (skill_id, version)
);

CREATE TABLE IF NOT EXISTS execution (
    id                     BIGINT AUTO_INCREMENT PRIMARY KEY,
    task_id                VARCHAR(64) NOT NULL,
    client_request_id      VARCHAR(128),
    app_key_id             VARCHAR(64) NOT NULL,
    tenant_id              VARCHAR(64) NOT NULL,
    skill_code             VARCHAR(128) NOT NULL,
    skill_version          VARCHAR(32) NOT NULL,
    agent_code             VARCHAR(128),
    agent_version          VARCHAR(32),
    agent_id               BIGINT,
    package_sha256         CHAR(64) NOT NULL,
    sandbox_digest         VARCHAR(64),
    input_ref              VARCHAR(1024),
    context                TEXT,
    expected_count         INT,
    count_overridden       TINYINT NOT NULL DEFAULT 0,
    output_config_snapshot TEXT,
    pricing_snapshot       TEXT,
    hold_id                VARCHAR(64),
    status                 VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    progress               TINYINT,
    error_code             VARCHAR(32),
    error_message          TEXT,
    callback_url           VARCHAR(512),
    callback_status        VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    model_calls            INT NOT NULL DEFAULT 0,
    tokens_used            INT NOT NULL DEFAULT 0,
    duration_ms            BIGINT,
    created_by             VARCHAR(64) NOT NULL,
    created_at             DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    started_at             DATETIME,
    finished_at            DATETIME,
    CONSTRAINT uk_task_id UNIQUE (task_id),
    CONSTRAINT uk_key_client_req UNIQUE (app_key_id, client_request_id)
);

CREATE INDEX IF NOT EXISTS idx_exec_tenant_status ON execution (tenant_id, status);
CREATE INDEX IF NOT EXISTS idx_exec_status ON execution (status);

-- 执行事件链：观测数据，写入失败不阻塞主链路（detail JSON 以 TEXT 承载）
CREATE TABLE IF NOT EXISTS execution_event (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    task_id     VARCHAR(64) NOT NULL,
    tenant_id   VARCHAR(64) NOT NULL,
    seq         INT NOT NULL,
    stage       VARCHAR(32) NOT NULL,
    status      VARCHAR(16) NOT NULL,
    service     VARCHAR(16) NOT NULL,
    duration_ms BIGINT,
    detail      TEXT,
    trace_id    VARCHAR(64),
    occurred_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_event_task_seq ON execution_event (task_id, seq);
CREATE INDEX IF NOT EXISTS idx_event_tenant_time ON execution_event (tenant_id, occurred_at);

CREATE TABLE IF NOT EXISTS artifact (
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    artifact_id  VARCHAR(64) NOT NULL,
    task_id      VARCHAR(64) NOT NULL,
    tenant_id    VARCHAR(64) NOT NULL,
    type         VARCHAR(32) NOT NULL,
    oss_key      VARCHAR(512) NOT NULL,
    file_size    BIGINT NOT NULL DEFAULT 0,
    content_type VARCHAR(128),
    meta         TEXT,
    created_at   DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at   DATETIME,
    CONSTRAINT uk_artifact_id UNIQUE (artifact_id)
);

CREATE INDEX IF NOT EXISTS idx_artifact_task ON artifact (task_id);

CREATE TABLE IF NOT EXISTS material (
    id                  BIGINT AUTO_INCREMENT PRIMARY KEY,
    material_id         VARCHAR(64) NOT NULL,
    tenant_id           VARCHAR(64) NOT NULL,
    material_type       VARCHAR(32) NOT NULL,
    oss_key             VARCHAR(512) NOT NULL,
    upload_channel      VARCHAR(16) NOT NULL DEFAULT 'multipart',
    status              TINYINT NOT NULL DEFAULT 0,
    filename            VARCHAR(256),
    content_type        VARCHAR(128),
    file_size           BIGINT NOT NULL DEFAULT 0,
    sha256              CHAR(64),
    created_by          VARCHAR(64),
    created_at          DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_referenced_at  DATETIME,
    expires_at          DATETIME,
    CONSTRAINT uk_material_id UNIQUE (material_id)
);

CREATE TABLE IF NOT EXISTS model_provider (
    id             BIGINT AUTO_INCREMENT PRIMARY KEY,
    alias          VARCHAR(64) NOT NULL,
    provider       VARCHAR(64) NOT NULL,
    model_name     VARCHAR(128) NOT NULL,
    endpoint       VARCHAR(512) NOT NULL,
    api_key_cipher VARCHAR(512) NOT NULL,
    fallback_alias VARCHAR(64),
    max_qps        INT NOT NULL DEFAULT 10,
    cost_per_1k_input_tokens  DECIMAL(10,4),
    cost_per_1k_output_tokens DECIMAL(10,4),
    cost_per_call   DECIMAL(10,4),
    status         TINYINT NOT NULL DEFAULT 1,
    created_at     DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at     DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_alias UNIQUE (alias)
);

CREATE TABLE IF NOT EXISTS kb (
    id                BIGINT AUTO_INCREMENT PRIMARY KEY,
    kb_id             VARCHAR(64) NOT NULL,
    tenant_id         VARCHAR(64) NOT NULL,
    name              VARCHAR(128) NOT NULL,
    embedding_alias   VARCHAR(64) NOT NULL,
    milvus_collection VARCHAR(128) NOT NULL,
    status            TINYINT NOT NULL DEFAULT 1,
    created_at        DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_kb UNIQUE (kb_id)
);

CREATE TABLE IF NOT EXISTS kb_document (
    id            BIGINT AUTO_INCREMENT PRIMARY KEY,
    doc_id        VARCHAR(64) NOT NULL,
    kb_id         VARCHAR(64) NOT NULL,
    tenant_id     VARCHAR(64) NOT NULL,
    oss_key       VARCHAR(512) NOT NULL,
    chunk_count   INT NOT NULL DEFAULT 0,
    status        TINYINT NOT NULL DEFAULT 0,
    error_message VARCHAR(512),
    created_at    DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_doc UNIQUE (doc_id)
);

-- KB 分块表：入库幂等与溯源（text 以 TEXT 承载）
CREATE TABLE IF NOT EXISTS kb_chunk (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    chunk_id    VARCHAR(80) NOT NULL,
    doc_id      VARCHAR(64) NOT NULL,
    kb_id       VARCHAR(64) NOT NULL,
    tenant_id   VARCHAR(64) NOT NULL,
    chunk_idx   INT NOT NULL,
    text        TEXT NOT NULL,
    text_hash   CHAR(64) NOT NULL,
    embed_model VARCHAR(128) NOT NULL,
    created_at  DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_chunk UNIQUE (chunk_id)
);

CREATE INDEX IF NOT EXISTS idx_chunk_doc ON kb_chunk (doc_id);

CREATE TABLE IF NOT EXISTS skill_io_log (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    skill_code  VARCHAR(128) NOT NULL,
    version     VARCHAR(32),
    input       TEXT,
    output      TEXT,
    status      VARCHAR(16) NOT NULL,
    duration_ms BIGINT,
    caller_hint VARCHAR(128),
    created_at  DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS sys_config (
    id            BIGINT AUTO_INCREMENT PRIMARY KEY,
    config_key    VARCHAR(128) NOT NULL,
    config_value  VARCHAR(512) NOT NULL,
    remark        VARCHAR(256),
    updated_at    DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_config_key UNIQUE (config_key)
);

-- =====================================================================
-- V2.1_1 增量（管理后台账号/权限、告警规则中心、模型调用明细）
-- H2：JSON 以 TEXT 承载；种子用 MERGE INTO 幂等
-- =====================================================================

CREATE TABLE IF NOT EXISTS admin_user (
    id            BIGINT AUTO_INCREMENT PRIMARY KEY,
    username      VARCHAR(64) NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    display_name  VARCHAR(64),
    role_code     VARCHAR(32) NOT NULL DEFAULT 'VIEWER',
    status        TINYINT NOT NULL DEFAULT 1,
    last_login_at DATETIME,
    created_at    DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at    DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_admin_username UNIQUE (username)
);

CREATE TABLE IF NOT EXISTS admin_role (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    role_code  VARCHAR(32) NOT NULL,
    role_name  VARCHAR(64) NOT NULL,
    remark     VARCHAR(256),
    builtin    TINYINT NOT NULL DEFAULT 0,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_role_code UNIQUE (role_code)
);

CREATE TABLE IF NOT EXISTS admin_permission (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    perm_code  VARCHAR(64) NOT NULL,
    perm_name  VARCHAR(64) NOT NULL,
    group_name VARCHAR(32) NOT NULL,
    sort_no    INT NOT NULL DEFAULT 0,
    CONSTRAINT uk_perm_code UNIQUE (perm_code)
);

CREATE TABLE IF NOT EXISTS admin_role_permission (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    role_code VARCHAR(32) NOT NULL,
    perm_code VARCHAR(64) NOT NULL,
    CONSTRAINT uk_role_perm UNIQUE (role_code, perm_code)
);

CREATE TABLE IF NOT EXISTS alert_rule (
    id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
    rule_code             VARCHAR(64) NOT NULL,
    rule_name             VARCHAR(128) NOT NULL,
    rule_type             VARCHAR(32) NOT NULL,
    skill_code            VARCHAR(128),
    threshold_value       BIGINT,
    severity              VARCHAR(16) NOT NULL DEFAULT 'WARN',
    channels              VARCHAR(128) NOT NULL DEFAULT 'feishu,record',
    dedup_window_seconds  INT NOT NULL DEFAULT 86400,
    enabled               TINYINT NOT NULL DEFAULT 1,
    created_at            DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at            DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_rule_code UNIQUE (rule_code)
);

CREATE INDEX IF NOT EXISTS idx_rule_type_enabled ON alert_rule (rule_type, enabled);

CREATE TABLE IF NOT EXISTS alert_record (
    id            BIGINT AUTO_INCREMENT PRIMARY KEY,
    rule_id       BIGINT,
    rule_code     VARCHAR(64) NOT NULL,
    rule_type     VARCHAR(32) NOT NULL,
    severity      VARCHAR(16) NOT NULL DEFAULT 'WARN',
    status        VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    task_id       VARCHAR(64),
    skill_code    VARCHAR(128),
    tenant_id     VARCHAR(64),
    title         VARCHAR(256) NOT NULL,
    content       TEXT,
    detail        TEXT,
    notified      TINYINT NOT NULL DEFAULT 0,
    first_seen_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_seen_at  DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    ack_by        VARCHAR(64),
    ack_at        DATETIME,
    ack_note      VARCHAR(512),
    CONSTRAINT uk_task_rule UNIQUE (task_id, rule_code)
);

CREATE INDEX IF NOT EXISTS idx_alert_status_time ON alert_record (status, first_seen_at);
CREATE INDEX IF NOT EXISTS idx_alert_task ON alert_record (task_id);

CREATE TABLE IF NOT EXISTS model_call (
    id                BIGINT AUTO_INCREMENT PRIMARY KEY,
    task_id           VARCHAR(64) NOT NULL,
    tenant_id         VARCHAR(64),
    skill_code        VARCHAR(128),
    seq               INT NOT NULL DEFAULT 0,
    kind              VARCHAR(16) NOT NULL DEFAULT 'chat',
    alias             VARCHAR(64),
    model_name        VARCHAR(128),
    provider          VARCHAR(64),
    prompt_tokens     INT,
    completion_tokens INT,
    total_tokens      INT,
    cost_points       DECIMAL(12,4),
    duration_ms       BIGINT,
    status            VARCHAR(16) NOT NULL DEFAULT 'OK',
    error_code        VARCHAR(64),
    created_at        DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_task_seq UNIQUE (task_id, seq)
);

CREATE INDEX IF NOT EXISTS idx_mc_task ON model_call (task_id);
CREATE INDEX IF NOT EXISTS idx_mc_skill_created ON model_call (skill_code, created_at);

-- 权限点字典（MERGE 幂等）
MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('metrics:read', '监控查看', '监控', 1);
MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('skill:read', '技能查看', '技能', 1);
MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('skill:upload', '上传技能', '技能', 2);
MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('skill:review', '审核版本', '技能', 3);
MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('skill:publish', '上架/下架', '技能', 4);
MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('skill:rollback', '版本回滚', '技能', 5);
MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('skill:delete', '删除技能', '技能', 6);
MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('execution:read', '执行查看', '执行', 1);
MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('execution:manage', '停止/重试', '执行', 2);
MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('alert:read', '告警查看', '告警', 1);
MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('alert:manage', '告警管理', '告警', 2);
MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('model:read', '模型查看', '模型', 1);
MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('model:manage', '模型管理', '模型', 2);
MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('kb:manage', '知识库管理', '知识库', 1);
MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('key:read', 'Key查看', '接入', 1);
MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('key:manage', 'Key管理', '接入', 2);
MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('user:manage', '用户管理', '系统', 1);
MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('sysconfig:read', '配置查看', '系统', 2);
MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('sysconfig:manage', '配置管理', '系统', 3);

MERGE INTO admin_role (role_code, role_name, remark, builtin) KEY(role_code) VALUES ('SUPER_ADMIN', '超级管理员', '全部权限', 1);
MERGE INTO admin_role (role_code, role_name, remark, builtin) KEY(role_code) VALUES ('SKILL_MANAGER', '技能管理', '技能全生命周期', 1);
MERGE INTO admin_role (role_code, role_name, remark, builtin) KEY(role_code) VALUES ('REVIEWER', '审核员', '版本审核', 1);
MERGE INTO admin_role (role_code, role_name, remark, builtin) KEY(role_code) VALUES ('OPS', '运维', '执行/告警/模型运维', 1);
MERGE INTO admin_role (role_code, role_name, remark, builtin) KEY(role_code) VALUES ('VIEWER', '只读', '只读观察', 1);

MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'metrics:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'skill:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'skill:upload');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'skill:review');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'skill:publish');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'skill:rollback');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'skill:delete');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'execution:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'execution:manage');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'alert:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'alert:manage');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'model:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'model:manage');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'kb:manage');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'key:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'key:manage');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'user:manage');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'sysconfig:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'sysconfig:manage');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SKILL_MANAGER', 'metrics:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SKILL_MANAGER', 'skill:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SKILL_MANAGER', 'skill:upload');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SKILL_MANAGER', 'skill:review');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SKILL_MANAGER', 'skill:publish');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SKILL_MANAGER', 'skill:rollback');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SKILL_MANAGER', 'skill:delete');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SKILL_MANAGER', 'execution:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('REVIEWER', 'metrics:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('REVIEWER', 'skill:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('REVIEWER', 'skill:review');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('OPS', 'metrics:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('OPS', 'execution:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('OPS', 'execution:manage');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('OPS', 'alert:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('OPS', 'alert:manage');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('OPS', 'model:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('OPS', 'key:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('VIEWER', 'metrics:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('VIEWER', 'skill:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('VIEWER', 'execution:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('VIEWER', 'alert:read');

-- V2.2_1 增量（消耗看板：预算表 + 消耗权限点）
CREATE TABLE IF NOT EXISTS budget (
    id            BIGINT AUTO_INCREMENT PRIMARY KEY,
    scope_type    VARCHAR(16) NOT NULL,
    scope_value   VARCHAR(128) NOT NULL DEFAULT '',
    period_type   VARCHAR(16) NOT NULL DEFAULT 'MONTHLY',
    amount_points BIGINT NOT NULL,
    alert_threshold_pct INT NOT NULL DEFAULT 80,
    enabled       TINYINT NOT NULL DEFAULT 1,
    created_at    DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at    DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_budget_scope UNIQUE (scope_type, scope_value, period_type)
);

MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('consumption:read', '消耗查看', '消耗', 1);
MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('consumption:manage', '预算管理', '消耗', 2);
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'consumption:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'consumption:manage');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('OPS', 'consumption:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('OPS', 'consumption:manage');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('VIEWER', 'consumption:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SKILL_MANAGER', 'consumption:read');

-- V2.3_1 增量（租户双层限流配额、问题工单）
CREATE TABLE IF NOT EXISTS tenant_quota (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id   VARCHAR(64) NOT NULL,
    qps         INT,
    max_running INT,
    daily_limit INT,
    remark      VARCHAR(256),
    created_at  DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at  DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_tenant_quota UNIQUE (tenant_id)
);

CREATE TABLE IF NOT EXISTS issue (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    ticket_no       VARCHAR(40) NOT NULL,
    title           VARCHAR(256) NOT NULL,
    type            VARCHAR(32) NOT NULL,
    severity        VARCHAR(16) NOT NULL DEFAULT 'WARN',
    status          VARCHAR(16) NOT NULL DEFAULT 'OPEN',
    source_id       VARCHAR(64),
    related_task_id VARCHAR(64),
    tenant_id       VARCHAR(64),
    skill_code      VARCHAR(128),
    description     TEXT,
    root_cause      TEXT,
    resolution      TEXT,
    assignee        VARCHAR(64),
    created_by      VARCHAR(64) NOT NULL,
    created_at      DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    closed_at       DATETIME,
    CONSTRAINT uk_ticket_no UNIQUE (ticket_no),
    CONSTRAINT uk_type_source UNIQUE (type, source_id)
);
CREATE INDEX IF NOT EXISTS idx_issue_status_time ON issue (status, created_at);
CREATE INDEX IF NOT EXISTS idx_issue_assignee ON issue (assignee);
CREATE INDEX IF NOT EXISTS idx_issue_task ON issue (related_task_id);
CREATE INDEX IF NOT EXISTS idx_exec_skill_created ON execution (skill_code, created_at);

MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('issue:read', '工单查看', '工单', 1);
MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('issue:manage', '工单管理', '工单', 2);
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'issue:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'issue:manage');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('OPS', 'issue:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('OPS', 'issue:manage');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SKILL_MANAGER', 'issue:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('VIEWER', 'issue:read');

-- =====================================================================
-- V3.0_1 增量（Agent 目录层）
-- =====================================================================

CREATE TABLE IF NOT EXISTS agent (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id       VARCHAR(64) NOT NULL,
    agent_code      VARCHAR(128) NOT NULL,
    name            VARCHAR(256) NOT NULL,
    description     TEXT,
    icon_url        VARCHAR(512),
    visibility      VARCHAR(16) NOT NULL DEFAULT 'PRIVATE',
    default_version VARCHAR(32),
    sla_config      TEXT,
    cost_tag        TEXT,
    status          TINYINT NOT NULL DEFAULT 1,
    created_by      VARCHAR(64) NOT NULL,
    created_at      DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_tenant_agent UNIQUE (tenant_id, agent_code)
);
CREATE INDEX IF NOT EXISTS idx_agent_visibility ON agent (visibility, status);

CREATE TABLE IF NOT EXISTS agent_version (
    id                 BIGINT AUTO_INCREMENT PRIMARY KEY,
    agent_id           BIGINT NOT NULL,
    version            VARCHAR(32) NOT NULL,
    bind_skill_tenant  VARCHAR(64),
    bind_skill_code    VARCHAR(128),
    bind_skill_version VARCHAR(32),
    runtime_type       VARCHAR(16) NOT NULL DEFAULT 'SANDBOX',
    config             TEXT,
    changelog          TEXT,
    status             TINYINT NOT NULL DEFAULT 0,
    created_by         VARCHAR(64) NOT NULL,
    reviewer           VARCHAR(64),
    reviewed_at        DATETIME,
    reject_reason      VARCHAR(512),
    created_at         DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_agent_version UNIQUE (agent_id, version)
);
CREATE INDEX IF NOT EXISTS idx_av_bind_skill ON agent_version (bind_skill_tenant, bind_skill_code);

CREATE TABLE IF NOT EXISTS agent_capability (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    capability_code VARCHAR(64) NOT NULL,
    capability_name VARCHAR(128) NOT NULL,
    group_name      VARCHAR(32),
    description     VARCHAR(512),
    enabled         TINYINT NOT NULL DEFAULT 1,
    sort_no         INT NOT NULL DEFAULT 0,
    created_at      DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_capability_code UNIQUE (capability_code)
);

CREATE TABLE IF NOT EXISTS agent_capability_rel (
    id               BIGINT AUTO_INCREMENT PRIMARY KEY,
    agent_version_id BIGINT NOT NULL,
    capability_code  VARCHAR(64) NOT NULL,
    weight           INT NOT NULL DEFAULT 1,
    created_at       DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_av_capability UNIQUE (agent_version_id, capability_code)
);
CREATE INDEX IF NOT EXISTS idx_cap_rel_code ON agent_capability_rel (capability_code);
CREATE INDEX IF NOT EXISTS idx_exec_agent_created ON execution (agent_code, created_at);

MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('agent:read', 'Agent 查看', 'Agent', 1);
MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('agent:register', 'Agent 登记', 'Agent', 2);
MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('agent:review', 'Agent 审核', 'Agent', 3);
MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('agent:publish', 'Agent 上下架', 'Agent', 4);
MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('agent:delete', 'Agent 删除', 'Agent', 5);
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'agent:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'agent:register');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'agent:review');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'agent:publish');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'agent:delete');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SKILL_MANAGER', 'agent:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SKILL_MANAGER', 'agent:register');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SKILL_MANAGER', 'agent:publish');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('REVIEWER', 'agent:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('REVIEWER', 'agent:review');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('OPS', 'agent:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('VIEWER', 'agent:read');

-- =====================================================================
-- V3.1_1 增量（画布编排引擎）
-- =====================================================================

CREATE TABLE IF NOT EXISTS workflow_definition (
    id            BIGINT AUTO_INCREMENT PRIMARY KEY,
    workflow_code VARCHAR(128) NOT NULL,
    name          VARCHAR(256) NOT NULL,
    description   TEXT,
    graph         TEXT NOT NULL,
    status        TINYINT NOT NULL DEFAULT 0,
    revision      INT NOT NULL DEFAULT 1,
    created_by    VARCHAR(64) NOT NULL,
    created_at    DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at    DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_workflow_code UNIQUE (workflow_code)
);

CREATE TABLE IF NOT EXISTS workflow_run (
    id             BIGINT AUTO_INCREMENT PRIMARY KEY,
    run_id         VARCHAR(64) NOT NULL,
    workflow_id    BIGINT NOT NULL,
    workflow_code  VARCHAR(128) NOT NULL,
    graph_snapshot TEXT,
    instructions   TEXT,
    context        TEXT,
    wf_context     TEXT,
    status         VARCHAR(16) NOT NULL DEFAULT 'RUNNING',
    error_message  TEXT,
    triggered_by   VARCHAR(64) NOT NULL,
    created_at     DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    finished_at    DATETIME,
    CONSTRAINT uk_run_id UNIQUE (run_id)
);
CREATE INDEX IF NOT EXISTS idx_run_wf_time ON workflow_run (workflow_code, id);
CREATE INDEX IF NOT EXISTS idx_run_status ON workflow_run (status, id);

CREATE TABLE IF NOT EXISTS workflow_node_run (
    id            BIGINT AUTO_INCREMENT PRIMARY KEY,
    run_id        VARCHAR(64) NOT NULL,
    node_key      VARCHAR(64) NOT NULL,
    node_type     VARCHAR(16) NOT NULL,
    node_name     VARCHAR(128),
    agent_code    VARCHAR(128),
    status        VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    seq           INT NOT NULL DEFAULT 0,
    task_id       VARCHAR(64),
    output        TEXT,
    error_message TEXT,
    attempts      INT NOT NULL DEFAULT 0,
    created_at    DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    started_at    DATETIME,
    finished_at   DATETIME,
    CONSTRAINT uk_run_node UNIQUE (run_id, node_key)
);
CREATE INDEX IF NOT EXISTS idx_node_task ON workflow_node_run (task_id);

MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('workflow:read', '编排查看', '编排', 1);
MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('workflow:manage', '编排管理', '编排', 2);
MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('workflow:run', '编排运行', '编排', 3);
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'workflow:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'workflow:manage');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'workflow:run');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SKILL_MANAGER', 'workflow:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SKILL_MANAGER', 'workflow:manage');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SKILL_MANAGER', 'workflow:run');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('OPS', 'workflow:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('VIEWER', 'workflow:read');

-- =====================================================================
-- V3.3_1 增量（MCP 注册中心）
-- =====================================================================

CREATE TABLE IF NOT EXISTS mcp_server (
    id            BIGINT AUTO_INCREMENT PRIMARY KEY,
    server_code   VARCHAR(128) NOT NULL,
    name          VARCHAR(256) NOT NULL,
    description   TEXT,
    endpoint_override VARCHAR(512),
    nacos_service_name VARCHAR(128),
    auth_type     VARCHAR(16) NOT NULL DEFAULT 'NONE',
    auth_header   VARCHAR(64),
    auth_credential_cipher VARCHAR(512),
    tags          TEXT,
    status        TINYINT NOT NULL DEFAULT 1,
    health_status VARCHAR(16),
    health_checked_at DATETIME,
    last_error    VARCHAR(512),
    created_by    VARCHAR(64) NOT NULL,
    created_at    DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at    DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_server_code UNIQUE (server_code)
);
CREATE INDEX IF NOT EXISTS idx_mcp_status ON mcp_server (status, id);

CREATE TABLE IF NOT EXISTS mcp_tool (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    server_id   BIGINT NOT NULL,
    tool_name   VARCHAR(128) NOT NULL,
    description VARCHAR(512),
    input_schema TEXT,
    enabled     TINYINT NOT NULL DEFAULT 1,
    updated_at  DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_server_tool UNIQUE (server_id, tool_name)
);

CREATE TABLE IF NOT EXISTS agent_tool_grant (
    id               BIGINT AUTO_INCREMENT PRIMARY KEY,
    agent_version_id BIGINT NOT NULL,
    tool_id          BIGINT NOT NULL,
    scope            TEXT,
    granted_by       VARCHAR(64) NOT NULL,
    created_at       DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_version_tool UNIQUE (agent_version_id, tool_id)
);
CREATE INDEX IF NOT EXISTS idx_grant_version ON agent_tool_grant (agent_version_id);

MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('mcp:read', 'MCP 查看', 'MCP', 1);
MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('mcp:manage', 'MCP 管理', 'MCP', 2);
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'mcp:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'mcp:manage');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SKILL_MANAGER', 'mcp:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SKILL_MANAGER', 'mcp:manage');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('OPS', 'mcp:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('VIEWER', 'mcp:read');

-- =====================================================================
-- V3.4_1 增量（对话会话）
-- =====================================================================

CREATE TABLE IF NOT EXISTS agent_session (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    session_id      VARCHAR(64) NOT NULL,
    agent_id        BIGINT NOT NULL,
    agent_code      VARCHAR(128) NOT NULL,
    agent_version   VARCHAR(32) NOT NULL,
    tenant_id       VARCHAR(64) NOT NULL,
    app_key_id      VARCHAR(64) NOT NULL,
    title           VARCHAR(256),
    status          VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    message_count   INT NOT NULL DEFAULT 0,
    last_message_at DATETIME,
    created_at      DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_session_id UNIQUE (session_id)
);
CREATE INDEX IF NOT EXISTS idx_sess_agent_time ON agent_session (agent_code, id);
CREATE INDEX IF NOT EXISTS idx_sess_tenant ON agent_session (tenant_id, id);
CREATE INDEX IF NOT EXISTS idx_sess_key ON agent_session (app_key_id, id);

CREATE TABLE IF NOT EXISTS agent_session_message (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    session_id VARCHAR(64) NOT NULL,
    seq        INT NOT NULL,
    role       VARCHAR(16) NOT NULL,
    content    TEXT NOT NULL,
    meta       TEXT,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_session_seq UNIQUE (session_id, seq)
);
CREATE INDEX IF NOT EXISTS idx_msg_session ON agent_session_message (session_id, id);

-- =====================================================================
-- V3.5_1 增量（评测体系）
-- =====================================================================

CREATE TABLE IF NOT EXISTS eval_dataset (
    id            BIGINT AUTO_INCREMENT PRIMARY KEY,
    dataset_code  VARCHAR(128) NOT NULL,
    name          VARCHAR(256) NOT NULL,
    description   TEXT,
    target_agent_code VARCHAR(128) NOT NULL,
    judge_alias   VARCHAR(64),
    pass_threshold INT NOT NULL DEFAULT 60,
    gate_enabled  TINYINT NOT NULL DEFAULT 0,
    min_pass_rate INT NOT NULL DEFAULT 80,
    status        TINYINT NOT NULL DEFAULT 1,
    created_by    VARCHAR(64) NOT NULL,
    created_at    DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at    DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_dataset_code UNIQUE (dataset_code)
);
CREATE INDEX IF NOT EXISTS idx_eval_target ON eval_dataset (target_agent_code, id);

CREATE TABLE IF NOT EXISTS eval_case (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    dataset_id  BIGINT NOT NULL,
    name        VARCHAR(128) NOT NULL,
    sort_no     INT NOT NULL DEFAULT 0,
    input       TEXT NOT NULL,
    expected    TEXT,
    scoring_type VARCHAR(16) NOT NULL DEFAULT 'CONTAINS_ALL',
    enabled     TINYINT NOT NULL DEFAULT 1,
    created_at  DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at  DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_dataset_case_name UNIQUE (dataset_id, name)
);
CREATE INDEX IF NOT EXISTS idx_case_dataset ON eval_case (dataset_id, sort_no);

CREATE TABLE IF NOT EXISTS eval_run (
    id            BIGINT AUTO_INCREMENT PRIMARY KEY,
    run_id        VARCHAR(64) NOT NULL,
    dataset_id    BIGINT NOT NULL,
    dataset_code  VARCHAR(128) NOT NULL,
    target_agent_code VARCHAR(128) NOT NULL,
    target_version VARCHAR(32) NOT NULL,
    runtime_type  VARCHAR(16) NOT NULL DEFAULT 'SANDBOX',
    concurrency   INT NOT NULL DEFAULT 3,
    timeout_ms    BIGINT NOT NULL DEFAULT 60000,
    judge_alias   VARCHAR(64),
    status        VARCHAR(16) NOT NULL DEFAULT 'RUNNING',
    total         INT NOT NULL DEFAULT 0,
    passed        INT NOT NULL DEFAULT 0,
    failed        INT NOT NULL DEFAULT 0,
    error_count   INT NOT NULL DEFAULT 0,
    pass_rate     INT,
    avg_score     DECIMAL(5,1),
    p95_latency_ms BIGINT,
    error_message TEXT,
    triggered_by  VARCHAR(64) NOT NULL,
    created_at    DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    finished_at   DATETIME,
    CONSTRAINT uk_eval_run_id UNIQUE (run_id)
);
CREATE INDEX IF NOT EXISTS idx_eval_run_ds ON eval_run (dataset_id, id);
CREATE INDEX IF NOT EXISTS idx_eval_run_target ON eval_run (target_agent_code, id);

CREATE TABLE IF NOT EXISTS eval_case_result (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    run_id      VARCHAR(64) NOT NULL,
    case_id     BIGINT NOT NULL,
    case_name   VARCHAR(128) NOT NULL,
    seq         INT NOT NULL DEFAULT 0,
    status      VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    score       DECIMAL(5,1),
    input       TEXT,
    actual_output TEXT,
    expected    TEXT,
    judge_detail TEXT,
    latency_ms  BIGINT,
    error_message TEXT,
    started_at  DATETIME,
    finished_at DATETIME,
    CONSTRAINT uk_run_case UNIQUE (run_id, case_id)
);
CREATE INDEX IF NOT EXISTS idx_result_run ON eval_case_result (run_id, status);

MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('eval:read', '评测查看', '评测', 1);
MERGE INTO admin_permission (perm_code, perm_name, group_name, sort_no) KEY(perm_code) VALUES ('eval:manage', '评测管理', '评测', 2);
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'eval:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SUPER_ADMIN', 'eval:manage');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SKILL_MANAGER', 'eval:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('SKILL_MANAGER', 'eval:manage');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('REVIEWER', 'eval:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('OPS', 'eval:read');
MERGE INTO admin_role_permission (role_code, perm_code) KEY(role_code, perm_code) VALUES ('VIEWER', 'eval:read');

-- =====================================================================
-- V3.6_1 增量（治理纵深：审计 + per-Agent 配额）
-- =====================================================================

CREATE TABLE IF NOT EXISTS audit_log (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    occurred_at DATETIME(3) NOT NULL,
    actor_type  VARCHAR(16) NOT NULL,
    actor       VARCHAR(64) NOT NULL,
    method      VARCHAR(8) NOT NULL,
    path        VARCHAR(256) NOT NULL,
    resource_type VARCHAR(32),
    resource_id VARCHAR(128),
    status_code INT NOT NULL,
    result      VARCHAR(16) NOT NULL,
    detail      TEXT,
    ip          VARCHAR(45),
    user_agent  VARCHAR(256),
    latency_ms  BIGINT
);
CREATE INDEX IF NOT EXISTS idx_audit_time ON audit_log (occurred_at);
CREATE INDEX IF NOT EXISTS idx_audit_actor ON audit_log (actor, occurred_at);
CREATE INDEX IF NOT EXISTS idx_audit_path ON audit_log (path, occurred_at);

CREATE TABLE IF NOT EXISTS agent_quota (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    agent_code VARCHAR(128) NOT NULL,
    qps        INT,
    daily_limit INT,
    enabled    TINYINT NOT NULL DEFAULT 1,
    remark     VARCHAR(256),
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_agent_quota_code UNIQUE (agent_code)
);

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
-- ============================================================

CREATE TABLE IF NOT EXISTS agent_io_log (
    id            BIGINT AUTO_INCREMENT PRIMARY KEY,
    agent_code    VARCHAR(128) NOT NULL,
    agent_version VARCHAR(32),
    tool          VARCHAR(128),
    status        VARCHAR(16) NOT NULL,
    duration_ms   BIGINT,
    error_message VARCHAR(512),
    caller_hint   VARCHAR(128),
    event_ts      DATETIME,
    created_at    DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_agent_io_created ON agent_io_log (agent_code, created_at);
