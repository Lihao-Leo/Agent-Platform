/**
 * gateway 接口封装（§5.2 Skill 管理 / §5.4 查询取消 / §5.7 账户与管理 / 市场）。
 * 类型与服务端 DTO 对齐（SkillDtos / ExecuteDtos / BillingViews / AppKeyAdminService）。
 */
import { createGatewayClient, buildQuery } from './client'
import { appKeyReady, clearCredentials, useCredentialsStore } from '../stores/credentials'
import { clearSession, useAuthStore } from '../stores/auth'

// ---- 后台登录与用户管理类型（对齐 AdminAuthDtos）----
export interface LoginResult {
  token: string
  expiresInHours: number
  username: string
  displayName: string | null
  role: string
  roleName: string
  permissions: string[]
}

export interface AdminProfile {
  username: string
  displayName: string | null
  role: string
  roleName: string
  permissions: string[]
}

export interface UserView {
  id: number
  username: string
  displayName: string | null
  role: string
  roleName: string
  status: number
  lastLoginAt: string | null
}

export interface UserPage {
  total: number
  pageNo: number
  pageSize: number
  rows: UserView[]
}

export interface RoleView {
  roleCode: string
  roleName: string
  remark: string | null
  builtin: number
  permissions: string[]
}

export interface PermissionView {
  permCode: string
  permName: string
  groupName: string
  sortNo: number
}

// ---- 告警中心 / 模型明细类型（对齐 AlertRuleService / model_call 表）----
export interface AlertRuleView {
  id: number
  ruleCode: string
  ruleName: string
  ruleType: string
  skillCode: string | null
  thresholdValue: number | null
  severity: string
  channels: string
  dedupWindowSeconds: number
  enabled: number
}

export type AlertRulePayload = {
  ruleCode: string; ruleName: string; ruleType: string; skillCode?: string
  thresholdValue: number; severity?: string; channels?: string
  dedupWindowSeconds?: number; enabled?: number
}

export interface AlertRecordView {
  id: number
  ruleId: number | null
  ruleCode: string
  ruleType: string
  severity: string
  status: string
  taskId: string | null
  skillCode: string | null
  tenantId: string | null
  title: string
  content: string | null
  detail: string | null
  notified: number
  firstSeenAt: string
  lastSeenAt: string
  ackBy: string | null
  ackAt: string | null
  ackNote: string | null
}

export interface AlertRecordPage {
  total: number
  pageNo: number
  pageSize: number
  rows: AlertRecordView[]
}

export interface ModelCatalogEntry {
  provider: string
  label: string
  endpointHint: string
  models: string[]
}

export interface ModelCallView {
  id: number
  taskId: string
  seq: number | null
  kind: string
  alias: string | null
  modelName: string | null
  provider: string | null
  promptTokens: number | null
  completionTokens: number | null
  totalTokens: number | null
  costPoints: number | null
  durationMs: number | null
  status: string
  createdAt: string
}

export interface BudgetPayload {
  scopeType: string
  scopeValue?: string
  amountPoints: number
  alertThresholdPct?: number
  enabled?: number
}

// ---- 双层限流配额（V2.3）----
export interface TenantQuotaView {
  tenantId: string
  qps: number | null
  maxRunning: number | null
  dailyLimit: number | null
  remark: string
}

export interface KeyQuotaPayload {
  qps?: number | null
  maxRunning?: number | null
  dailyLimit?: number | null
}

// ---- 问题工单类型（V2.3，对齐 IssueService）----
export interface IssueView {
  id: number
  ticketNo: string
  title: string
  type: string
  severity: string
  status: string
  sourceId: string | null
  relatedTaskId: string | null
  tenantId: string | null
  skillCode: string | null
  description: string | null
  rootCause: string | null
  resolution: string | null
  assignee: string | null
  createdBy: string
  createdAt: string
  updatedAt: string
  closedAt: string | null
}

export interface IssueCreatePayload {
  title: string
  type: string
  severity?: string
  sourceId?: string
  relatedTaskId?: string
  tenantId?: string
  skillCode?: string
  description?: string
  assignee?: string
}

export interface IssuePage {
  total: number
  pageNo: number
  pageSize: number
  records: IssueView[]
}

// ---- 单 Skill 监控 / 日志查询（V2.3）----
export interface SkillMonitorView {
  summary: {
    total: number
    succeeded: number
    failed: number
    successRate: number | null
    avgDurationMs: number
    avgTokens: number
  }
  daily: { day: string; total: number; succeeded: number; failed: number; avgDurationMs: number }[]
  versions: { skill_version: string; cnt: number; succeeded: number; avgDurationMs: number }[]
  costPoints: number
}

export interface SkillIoLogView {
  id: number
  skillCode: string
  version: string | null
  status: string
  durationMs: number | null
  callerHint: string | null
  createdAt: string
  input?: string | null
  output?: string | null
}

export interface ExecutionEventSearchView {
  id: number
  taskId: string
  stage: string
  status: string
  service: string
  durationMs: number | null
  detail: string | null
  traceId: string | null
  occurredAt: string
}

/** 产物内容预览响应（V2.1）：content 为 UTF-8 文本，truncated=超上限截断。 */
export interface ArtifactContentView {
  artifactId: string
  type: string
  contentType: string | null
  sizeBytes: number | null
  content: string
  truncated: boolean
}

/** MP Page 序列化形状（分页数据通用） */
export interface MPPage<T> {
  records: T[]
  total: number
  size: number
  current: number
}

// ---- 消耗看板类型（V2.2，对齐 ConsumptionService / budget 表）----
export interface ConsumptionQuery extends Record<string, string | number | undefined> {
  hours?: number
  tenantId?: string
  skillCode?: string
  alias?: string
}

export interface ConsumptionSummary {
  tokens: number
  costPoints: number
  calls: number
  failedCalls: number
  failedCost: number
  avgDurationMs: number
  models: number
}

export interface ConsumptionGroupRow {
  /** 按维度不同：skill_code / alias / tenant_id */
  [key: string]: any
}

export interface ConsumptionDailyRow {
  day: string
  tokens: number
  costPoints: number
  calls: number
  failedCalls: number
  failedCost: number
}

export interface ConsumptionTaskPage {
  total: number
  pageNo: number
  pageSize: number
  rows: ConsumptionTaskRow[]
}

export interface ConsumptionTaskRow {
  task_id: string
  tenant_id: string
  skill_code: string
  calls: number
  tokens: number
  costPoints: number
  failedCalls: number
  revenuePoints: number
  marginPoints: number
  pricingNote: string
  executionStatus: string | null
}

export interface BudgetStatusView {
  id: number
  scopeType: string
  scopeValue: string
  periodType: string
  amountPoints: number
  alertThresholdPct: number
  enabled: number
  usedPoints: number
  usedPct: number
}

export interface BudgetPayload {
  scopeType: string
  scopeValue?: string
  amountPoints: number
  alertThresholdPct?: number
  enabled?: number
}

export interface SkillSummary {
  tenantId: string
  skillCode: string
  name: string
  description: string
  visibility: string
  /** 包类型：CODE=main.py 代码技能 / AGENT=SKILL.md 智能体技能 */
  kind: string | null
  defaultVersion: string
  status: number | null
  pricingConfig: string | null
  outputConfig: string | null
}

export interface SkillVersionView {
  version: string
  packageSha256: string
  packageSize: number | null
  status: number | null
  changelog: string | null
  uploadedAt: string | null
  /** 桶内相对路径 */
  ossKey: string | null
  /** 对象绝对访问地址（bucket endpoint + key） */
  packageUrl: string | null
  /** 审核人（V2.1 审计列） */
  reviewer?: string | null
  reviewedAt?: string | null
  rejectReason?: string | null
}

export interface SkillDetail {
  skill: SkillSummary
  versions: SkillVersionView[]
}

export interface SkillPage {
  total: number
  pageNo: number
  pageSize: number
  items: SkillSummary[]
}

export interface PackageDownloadView {
  version: string
  packageSha256: string
  downloadUrl: string
  expiresAt: string
}

export interface MarketplaceItem {
  skillCode: string
  name: string
  description: string
  defaultVersion: string
  pricingConfig: string | null
}

export interface ExecuteResult {
  taskId: string
  resolvedVersion?: string
  count?: number
  status?: string
  idempotentHit?: boolean
}

export interface ExecutionPage {
  total: number
  pageNo: number
  pageSize: number
  records: ExecutionView[]
}

export interface MaterialView {
  materialId: string
  materialType: string
  ossKey?: string
  /** 完整 oss:// 引用（execute materials 直接使用） */
  materialUrl: string
  status: number
  filename: string
  fileSize: number
}

export interface ArtifactView {
  artifactId: string
  type: string
  url: string
  sizeBytes: number | null
  /** MIME（V2.1 worker 落库推断；存量行 octet-stream） */
  contentType?: string | null
  /** 结构化类型（json/text/markdown/html）可在线预览 */
  previewable?: boolean
}

export interface ExecutionView {
  taskId: string
  status: string
  progress?: number
  skillCode?: string
  /** 服务端字段名 resolvedVersion（§5.4 查询响应） */
  resolvedVersion?: string
  callbackStatus?: string
  callbackUrl?: string
  modelCalls?: number
  tokensUsed?: number
  durationMs?: number
  artifacts?: ArtifactView[]
  error?: { code: string; message: string } | null
  billing?: { mode?: string; pointsCharged?: number; refundedPoints?: number;
    holdId?: string; settled?: boolean } | null
  context?: unknown
}

/** 执行事件链单条事件（技术方案 v2.0 §1.6，detail 已解析为对象） */
export interface ExecutionEventView {  taskId: string
  seq: number
  stage: string
  status: string
  service: string
  durationMs?: number | null
  traceId?: string | null
  occurredAt?: string | null
  detail?: Record<string, unknown> | null
}

export interface BalanceView {
  appKeyId: string
  balance: number
  frozen: number
}

export interface TransactionView {
  txId: string
  type: string
  taskId: string | null
  amount: number
  balanceAfter: number
  remark: string | null
  createdAt: string
}

export interface TransactionPage {
  total: number
  pageNo: number
  pageSize: number
  items: TransactionView[]
}

export interface AdminKeyItem {
  appKeyId: string
  tenantId: string
  quota?: Record<string, unknown> | null
  status: number
  balance?: number
  createdAt?: string
}

export interface AdminKeyPage {
  total: number
  pageNo: number
  pageSize: number
  items: AdminKeyItem[]
}

export interface ModelProviderView {
  alias: string
  provider: string
  modelName: string
  endpoint: string
  hasApiKey: boolean
  fallbackAlias: string | null
  maxQps: number
  costPer1kInputTokens: string | null
  costPer1kOutputTokens: string | null
  costPerCall: string | null
  status: number
}

export interface KbView {
  kbId: string
  tenantId: string
  name: string
  embeddingAlias: string
  milvusCollection: string
  status: number
}

export interface KbDocumentView {
  docId: string
  kbId: string
  ossKey: string
  chunkCount: number
  status: number
  createdAt: string | null
}

/** 飞书告警配置（统一维护：sys_config 四键） */
export interface AlertConfigView {
  webhookUrl: string
  secret: string
  runningSeconds: number
  tokensThreshold: number
}

export interface MetricsOverview {
  pending: number
  running: number
  succeededToday: number
  failedToday: number
  successRateToday: number | null
  pendingAgeP95Minutes: number
  insufficientPointsToday: number
  rateLimitedToday: number
}

export interface RechargeResult {
  appKeyId: string
  balance: number
  frozen: number
  alreadyCredited: boolean
}

// ---- Agent 目录层类型（V3.0，对齐 AgentDtos）----
export interface AgentSummary {
  tenantId: string
  agentCode: string
  name: string
  description: string | null
  iconUrl: string | null
  visibility: string
  defaultVersion: string | null
  slaConfig: string | null
  costTag: string | null
  status: number
  createdBy: string
  createdAt: string | null
}

export interface AgentVersionView {
  id: number
  version: string
  bindSkillTenant: string | null
  bindSkillCode: string
  bindSkillVersion: string | null
  runtimeType: string
  config: string | null
  changelog: string | null
  status: number
  createdBy: string
  reviewer: string | null
  reviewedAt: string | null
  rejectReason: string | null
  createdAt: string | null
  capabilities: AgentCapabilityView[]
}

export interface AgentCapabilityView {
  capabilityCode: string
  capabilityName: string
  groupName: string | null
  description: string | null
  enabled: number | null
  sortNo: number | null
}

export interface AgentDetail {
  agent: AgentSummary
  versions: AgentVersionView[]
  defaultVersionCapabilities: AgentCapabilityView[]
}

export interface AgentPage {
  total: number
  pageNo: number
  pageSize: number
  items: AgentSummary[]
}

export interface AgentCapabilityPage {
  total: number
  items: AgentCapabilityView[]
}

export interface AgentDirectoryItem {
  agentCode: string
  name: string
  description: string | null
  iconUrl: string | null
  defaultVersion: string
  slaConfig: Record<string, unknown> | null
  capabilities: string[] | null
  pricingConfig: Record<string, unknown> | null
  updatedAt: string | null
}

export interface AgentDirectoryPage {
  total: number
  pageNo: number
  pageSize: number
  items: AgentDirectoryItem[]
}

export interface AgentDirectoryDetail {
  agent: AgentDirectoryItem
  costTag: Record<string, unknown> | null
  bindSkillCode: string | null
  invocationSpec: Record<string, unknown> | null
  outputConfig: Record<string, unknown> | null
}

export interface AgentMatchPage {
  total: number
  items: {
    agentCode: string
    name: string
    description: string | null
    defaultVersion: string
    score: number
    matchedCapabilities: string[]
    slaConfig: Record<string, unknown> | null
  }[]
}

export interface AgentExecuteResult {
  taskId: string
  agentCode: string
  agentVersion: string
  resolvedSkillCode: string
  resolvedSkillVersion: string | null
  count: number | null
  status: string
  idempotentHit: boolean
}

// ---- 画布编排类型（V3.1，对齐 WorkflowDtos）----
export interface WorkflowGraph {
  nodes: {
    key: string
    type: 'START' | 'END' | 'AGENT' | 'INTENT' | 'TOOL' | 'LLM' | 'CODE'
    name: string
    x?: number | null
    y?: number | null
    config?: {
      agentCode?: string
      instructionsTemplate?: string
      alias?: string
      intents?: { label: string; description?: string }[]
      instructions?: string
      serverCode?: string
      toolName?: string
      systemPrompt?: string
      userPrompt?: string
      expression?: string
    } | null
  }[]
  edges: {
    from: string
    to: string
    condition?: { intent: string } | null
  }[]
}

export interface WorkflowSummary {
  workflowCode: string
  name: string
  description: string | null
  status: number
  revision: number
  createdBy: string
  createdAt: string | null
  updatedAt: string | null
}

export interface WorkflowDetail {
  workflow: WorkflowSummary
  graph: WorkflowGraph
}

export interface WorkflowPage {
  total: number
  pageNo: number
  pageSize: number
  items: WorkflowSummary[]
}

export interface WorkflowRunView {
  runId: string
  workflowCode: string
  status: string
  instructions: string | null
  errorMessage: string | null
  triggeredBy: string
  createdAt: string | null
  finishedAt: string | null
  nodes: {
    nodeKey: string
    nodeType: string
    nodeName: string | null
    agentCode: string | null
    status: string
    seq: number
    taskId: string | null
    output: string | null
    errorMessage: string | null
    attempts: number
    startedAt: string | null
    finishedAt: string | null
  }[]
}

export interface WorkflowRunPage {
  total: number
  pageNo: number
  pageSize: number
  items: WorkflowRunView[]
}

// ---- MCP 注册中心类型（V3.3）----
export interface McpServerRow {
  serverCode: string
  name: string
  description: string | null
  endpointOverride: string | null
  nacosServiceName: string | null
  authType: string
  authHeader: string | null
  hasCredential: boolean
  tags: string | null
  status: number
  healthStatus: string | null
  healthCheckedAt: string | null
  lastError: string | null
  createdBy: string
}

export interface McpToolRow {
  toolName: string
  description: string
  inputSchema: string
  enabled: number
  updatedAt: string | null
}

export interface EvalDatasetRow {
  datasetCode: string
  name: string
  description: string | null
  targetAgentCode: string
  judgeAlias: string | null
  passThreshold: number
  gateEnabled: number
  minPassRate: number
  status: number
  createdBy: string
  createdAt: string | null
}

export interface EvalCaseRow {
  id: number
  name: string
  sortNo: number
  input: string
  expected: string | null
  scoringType: string
  enabled: number
}

export interface EvalRunRow {
  runId: string
  datasetCode: string
  targetAgentCode: string
  targetVersion: string
  runtimeType?: string
  status: string
  total: number
  passed: number
  failed: number
  errorCount: number
  passRate: number | null
  avgScore: number | null
  p95LatencyMs: number | null
  errorMessage: string | null
  triggeredBy: string
  createdAt: string | null
  finishedAt: string | null
}

export interface EvalCaseResultRow {
  caseName: string
  status: string
  score: number | null
  input: string | null
  actualOutput: string | null
  expected: string | null
  judgeDetail: string | null
  latencyMs: number | null
  errorMessage: string | null
}

export interface AgentSessionRow {
  sessionId: string
  agentCode: string
  agentVersion: string
  title: string | null
  status: string
  messageCount: number
  lastMessageAt: string | null
  createdAt: string | null
}

export interface AgentSessionMessageRow {
  seq: number
  role: string
  content: string
  createdAt: string | null
}

export interface AuditLogRow {
  id: number
  occurredAt: string
  actorType: string
  actor: string
  method: string
  path: string
  resourceType: string | null
  resourceId: string | null
  statusCode: number
  result: string
  detail: string | null
  ip: string | null
  latencyMs: number | null
}

export interface AgentQuotaRow {
  agentCode: string
  qps: number | null
  dailyLimit: number | null
  enabled: number
  remark: string | null
  updatedAt: string | null
}

export interface McpToolGrantRow {
  id: number
  agentCode: string
  version: string
  serverCode: string
  toolName: string
  grantedBy: string
  createdAt: string | null
}

export const gatewayApi = (() => {
  const client = createGatewayClient({
    getCredentials: () => {
      const store = useCredentialsStore.getState()
      return appKeyReady(store) ? { appKey: store.appKey, secret: store.secret, adminToken: store.adminToken } : null
    },
    getAdminToken: () => {
      const store = useCredentialsStore.getState()
      return store.adminToken ? store.adminToken : null
    },
    getAuthToken: () => useAuthStore.getState().session?.token || null,
    onUnauthorized: () => {
      clearSession()
      window.location.assign('/login')
    },
  })

  return {
    // ---- 后台登录与用户管理（admin 面 JWT）----
    adminLogin: (username: string, password: string) =>
      client.plainJson<LoginResult>('POST', '/api/v1/admin/auth/login', { username, password }),
    adminMe: () =>
      client.adminJson<AdminProfile>('GET', '/api/v1/admin/auth/me'),
    adminChangePassword: (oldPassword: string, newPassword: string) =>
      client.adminJson<void>('PUT', '/api/v1/admin/auth/password',
        { oldPassword, newPassword }),
    adminListUsers: (keyword: string | undefined, pageNo: number, pageSize: number) =>
      client.adminJson<UserPage>('GET',
        '/api/v1/admin/users' + buildQuery({ keyword, pageNo, pageSize })),
    adminCreateUser: (payload: { username: string; password: string;
      displayName?: string; roleCode: string }) =>
      client.adminJson<UserView>('POST', '/api/v1/admin/users', payload),
    adminChangeUserRole: (username: string, roleCode: string) =>
      client.adminJson<UserView>('PUT',
        `/api/v1/admin/users/${encodeURIComponent(username)}/role`, { roleCode }),
    adminChangeUserStatus: (username: string, status: 0 | 1) =>
      client.adminJson<UserView>('PUT',
        `/api/v1/admin/users/${encodeURIComponent(username)}/status`, { status }),
    adminResetUserPassword: (username: string) =>
      client.adminJson<{ username: string; password: string }>('POST',
        `/api/v1/admin/users/${encodeURIComponent(username)}/reset-password`),
    adminListRoles: () =>
      client.adminJson<RoleView[]>('GET', '/api/v1/admin/roles'),
    adminListPermissions: () =>
      client.adminJson<PermissionView[]>('GET', '/api/v1/admin/permissions'),

    // ---- 告警中心（admin 面 JWT）----
    adminListAlertRules: () =>
      client.adminJson<AlertRuleView[]>('GET', '/api/v1/admin/alert-rules'),
    adminCreateAlertRule: (payload: AlertRulePayload) =>
      client.adminJson<AlertRuleView>('POST', '/api/v1/admin/alert-rules', payload),
    adminUpdateAlertRule: (id: number, payload: Partial<AlertRulePayload>) =>
      client.adminJson<AlertRuleView>('PUT', `/api/v1/admin/alert-rules/${id}`, payload),
    adminDeleteAlertRule: (id: number) =>
      client.adminJson<void>('DELETE', `/api/v1/admin/alert-rules/${id}`),
    adminUpdateAlertRuleStatus: (id: number, enabled: 0 | 1) =>
      client.adminJson<AlertRuleView>('PUT', `/api/v1/admin/alert-rules/${id}/status`,
        { enabled }),
    adminListAlertRecords: (opts: { status?: string; ruleType?: string; taskId?: string;
      skillCode?: string; pageNo: number; pageSize: number }) =>
      client.adminJson<AlertRecordPage>('GET', '/api/v1/admin/alert-records' + buildQuery({
        status: opts.status || undefined,
        ruleType: opts.ruleType || undefined,
        taskId: opts.taskId || undefined,
        skillCode: opts.skillCode || undefined,
        pageNo: opts.pageNo, pageSize: opts.pageSize,
      })),
    adminAckAlertRecord: (id: number, note?: string) =>
      client.adminJson<AlertRecordView>('PUT',
        `/api/v1/admin/alert-records/${id}/ack`, { note }),
    adminAlertPendingCount: () =>
      client.adminJson<{ count: number }>('GET', '/api/v1/admin/alert-records/pending-count'),

    // ---- 消耗看板（V2.2）----
    consumptionSummary: (opts: ConsumptionQuery) =>
      client.adminJson<ConsumptionSummary>('GET', '/api/v1/admin/consumption/summary' + buildQuery(opts)),
    consumptionBySkill: (opts: ConsumptionQuery) =>
      client.adminJson<ConsumptionGroupRow[]>('GET', '/api/v1/admin/consumption/by-skill' + buildQuery(opts)),
    consumptionByModel: (opts: ConsumptionQuery) =>
      client.adminJson<ConsumptionGroupRow[]>('GET', '/api/v1/admin/consumption/by-model' + buildQuery(opts)),
    consumptionByTenant: (opts: ConsumptionQuery) =>
      client.adminJson<ConsumptionGroupRow[]>('GET', '/api/v1/admin/consumption/by-tenant' + buildQuery(opts)),
    consumptionDaily: (opts: ConsumptionQuery) =>
      client.adminJson<ConsumptionDailyRow[]>('GET', '/api/v1/admin/consumption/daily' + buildQuery(opts)),
    consumptionTasks: (opts: ConsumptionQuery & { pageNo: number; pageSize: number }) =>
      client.adminJson<ConsumptionTaskPage>('GET', '/api/v1/admin/consumption/tasks' + buildQuery(opts)),

    budgetList: () =>
      client.adminJson<BudgetStatusView[]>('GET', '/api/v1/admin/budgets'),
    budgetCreate: (payload: BudgetPayload) =>
      client.adminJson<BudgetStatusView>('POST', '/api/v1/admin/budgets', payload),
    budgetUpdate: (id: number, payload: Partial<BudgetPayload>) =>
      client.adminJson<BudgetStatusView>('PUT', `/api/v1/admin/budgets/${id}`, payload),
    budgetDelete: (id: number) =>
      client.adminJson<void>('DELETE', `/api/v1/admin/budgets/${id}`),
    budgetUpdateStatus: (id: number, enabled: 0 | 1) =>
      client.adminJson<BudgetStatusView>('PUT', `/api/v1/admin/budgets/${id}/status`, { enabled }),

    // ---- 双层限流配额（V2.3）----
    adminUpdateKeyQuota: (appKeyId: string, payload: KeyQuotaPayload) =>
      client.adminJson<{ appKeyId: string; quota: string }>('PUT',
        `/api/v1/admin/app-keys/${encodeURIComponent(appKeyId)}/quota`, payload),
    adminListTenantQuotas: () =>
      client.adminJson<TenantQuotaView[]>('GET', '/api/v1/admin/tenant-quotas'),
    adminUpsertTenantQuota: (tenantId: string, payload: {
      qps?: number | null; maxRunning?: number | null; dailyLimit?: number | null; remark?: string
    }) =>
      client.adminJson<TenantQuotaView>('PUT',
        `/api/v1/admin/tenant-quotas/${encodeURIComponent(tenantId)}`, payload),
    adminDeleteTenantQuota: (tenantId: string) =>
      client.adminJson<void>('DELETE', `/api/v1/admin/tenant-quotas/${encodeURIComponent(tenantId)}`),

    // ---- 问题工单（V2.3）----
    adminListIssues: (opts: { status?: string; type?: string; severity?: string;
      assignee?: string; keyword?: string; pageNo: number; pageSize: number }) =>
      client.adminJson<IssuePage>('GET', '/api/v1/admin/issues' + buildQuery({
        status: opts.status || undefined,
        type: opts.type || undefined,
        severity: opts.severity || undefined,
        assignee: opts.assignee || undefined,
        keyword: opts.keyword || undefined,
        pageNo: opts.pageNo, pageSize: opts.pageSize,
      })),
    adminGetIssue: (id: number) =>
      client.adminJson<Record<string, any>>('GET', `/api/v1/admin/issues/${id}`),
    adminCreateIssue: (payload: IssueCreatePayload) =>
      client.adminJson<{ issue: IssueView; alreadyExists: boolean }>(
        'POST', '/api/v1/admin/issues', payload),
    adminUpdateIssue: (id: number, payload: Partial<IssueCreatePayload>) =>
      client.adminJson<IssueView>('PUT', `/api/v1/admin/issues/${id}`, payload),
    adminTransitionIssue: (id: number, targetStatus: string, assignee?: string,
                           resolution?: string) =>
      client.adminJson<IssueView>('POST', `/api/v1/admin/issues/${id}/transition`,
        { targetStatus, assignee, resolution }),
    adminListIssuesBySource: (type: string, sourceId: string) =>
      client.adminJson<IssueView[]>('GET', '/api/v1/admin/issues/by-source' + buildQuery({
        type, sourceId,
      })),

    // ---- 单 Skill 监控 / 日志查询（V2.3）----
    adminSkillMonitor: (tenantId: string, skillCode: string, hours: number) =>
      client.adminJson<SkillMonitorView>('GET',
        `/api/v1/admin/skills/${encodeURIComponent(tenantId)}/${encodeURIComponent(skillCode)}`
        + `/monitor?hours=${hours}`),
    adminListIoLogs: (opts: { skillCode?: string; status?: string; pageNo: number;
      pageSize: number }) =>
      client.adminJson<MPPage<SkillIoLogView>>('GET', '/api/v1/admin/io-logs' + buildQuery({
        skillCode: opts.skillCode || undefined,
        status: opts.status || undefined,
        pageNo: opts.pageNo, pageSize: opts.pageSize,
      })),
    adminSearchExecutionEvents: (opts: { taskId?: string; stage?: string; status?: string;
      pageNo?: number; pageSize?: number }) =>
      client.adminJson<MPPage<ExecutionEventSearchView>>('GET',
        '/api/v1/admin/execution-events/search' + buildQuery({
          taskId: opts.taskId || undefined,
          stage: opts.stage || undefined,
          status: opts.status || undefined,
          pageNo: opts.pageNo ?? 1, pageSize: opts.pageSize ?? 50,
        })),

    // ---- 模型目录与连通性（V2.1）----
    adminModelCatalog: () =>
      client.adminJson<ModelCatalogEntry[]>('GET', '/api/v1/admin/model-catalog'),
    adminTestModelProvider: (payload: { alias?: string; endpoint?: string;
      modelName?: string; apiKey?: string }) =>
      client.adminJson<{ ok: boolean; latencyMs: number; httpStatus: number;
        message: string; sample: string }>('POST', '/api/v1/admin/model-providers/test',
        payload),

    // ---- 执行明细扩展（V2.1）----
    adminModelCalls: (taskId: string) =>
      client.adminJson<ModelCallView[]>('GET',
        `/api/v1/admin/executions/${encodeURIComponent(taskId)}/model-calls`),
    adminArtifactContent: (taskId: string, artifactId: string) =>
      client.adminJson<ArtifactContentView>('GET',
        `/api/v1/admin/executions/${encodeURIComponent(taskId)}/artifacts/`
        + `${encodeURIComponent(artifactId)}/content`),

    // ---- Skill 管理面（admin 面 JWT，按权限点分权）----
    adminListSkills: (opts: { tenantId?: string; skillCode?: string; visibility?: string;
      pageNo: number; pageSize: number }) =>
      client.adminJson<SkillPage>('GET', '/api/v1/admin/skills' + buildQuery({
        tenantId: opts.tenantId || undefined,
        skillCode: opts.skillCode || undefined,
        visibility: opts.visibility || undefined,
        pageNo: opts.pageNo,
        pageSize: opts.pageSize,
      })),
    adminSkillDetail: (tenantId: string, skillCode: string) =>
      client.adminJson<SkillDetail>('GET',
        `/api/v1/admin/skills/${encodeURIComponent(tenantId)}/${encodeURIComponent(skillCode)}`),
    adminUploadSkill: (tenantId: string, skillCode: string, fields: {
      version: string; name?: string; description?: string; visibility?: string
      requiredAbilities?: string; outputConfig?: string; pricingConfig?: string
      invocationSpec?: string; changelog?: string; publish?: string
    }, file: File) =>
      client.adminUpload<SkillVersionView>(
        `/api/v1/admin/skills/${encodeURIComponent(tenantId)}/${encodeURIComponent(skillCode)}/versions`,
        file, fields as Record<string, string>),
    adminReviewVersion: (tenantId: string, skillCode: string, version: string,
                         status: 1 | 2, reason?: string) =>
      client.adminJson<SkillVersionView>('PUT',
        `/api/v1/admin/skills/${encodeURIComponent(tenantId)}/${encodeURIComponent(skillCode)}`
        + `/versions/${encodeURIComponent(version)}/status`, { status, reason }),
    adminSetDefaultVersion: (tenantId: string, skillCode: string, version: string) =>
      client.adminJson<SkillSummary>('PUT',
        `/api/v1/admin/skills/${encodeURIComponent(tenantId)}/${encodeURIComponent(skillCode)}`
        + `/default-version`, { version }),
    adminSetVisibility: (tenantId: string, skillCode: string, visibility: 'PUBLIC' | 'PRIVATE') =>
      client.adminJson<SkillSummary>('PUT',
        `/api/v1/admin/skills/${encodeURIComponent(tenantId)}/${encodeURIComponent(skillCode)}`
        + `/visibility`, { visibility }),
    adminUpdateSkillConfig: (tenantId: string, skillCode: string,
                             outputConfig: string, pricingConfig: string) =>
      client.adminJson<SkillSummary>('PUT',
        `/api/v1/admin/skills/${encodeURIComponent(tenantId)}/${encodeURIComponent(skillCode)}`
        + `/config`, { outputConfig, pricingConfig }),
    adminDeleteSkill: (tenantId: string, skillCode: string) =>
      client.adminJson<void>('DELETE',
        `/api/v1/admin/skills/${encodeURIComponent(tenantId)}/${encodeURIComponent(skillCode)}`),

    // ---- Skill 管理（业务面 HMAC）----
    listSkills: (pageNo: number, pageSize: number) =>
      client.signedJson<SkillPage>('GET', `/api/v1/skills${buildQuery({ pageNo, pageSize })}`),
    uploadSkill: (fields: {
      skillCode: string; version: string; name?: string; description?: string
      visibility?: string; requiredAbilities?: string; outputConfig?: string
      pricingConfig?: string; invocationSpec?: string; changelog?: string; publish?: string
    }, file: File) =>
      client.signedUpload<SkillVersionView>('/api/v1/skills/upload',
        fields as Record<string, string>, file),
    reviewVersion: (skillCode: string, version: string, status: 0 | 1 | 2) =>
      client.signedJson<SkillVersionView>('PUT',
        `/api/v1/skills/${encodeURIComponent(skillCode)}/versions/${encodeURIComponent(version)}/status`,
        { status }),
    setVisibility: (skillCode: string, visibility: 'PUBLIC' | 'PRIVATE') =>
      client.signedJson<SkillSummary>('PUT',
        `/api/v1/skills/${encodeURIComponent(skillCode)}/visibility`, { visibility }),
    uploadMaterial: (file: File, materialType: string) =>
      client.signedUpload<MaterialView>('/api/v1/materials/upload',
        { materialType }, file),
    execute: (payload: {
      skillCode: string; version?: string; count?: number
      clientRequestId: string; instructions?: string; context?: unknown
      materials?: { type: string; url: string; content?: string }[]
    }) => client.signedJson<ExecuteResult>('POST', '/api/v1/execute', payload),
    listExecutions: (status: string | undefined, pageNo: number, pageSize: number) =>
      client.signedJson<ExecutionPage>('GET',
        `/api/v1/executions${buildQuery({ status, pageNo, pageSize })}`),
    deleteSkill: (skillCode: string) =>
      client.signedJson<void>('DELETE', `/api/v1/skills/${encodeURIComponent(skillCode)}`),
    skillDetail: (skillCode: string) =>
      client.signedJson<SkillDetail>('GET', `/api/v1/skills/${encodeURIComponent(skillCode)}`),
    setDefaultVersion: (skillCode: string, version: string) =>
      client.signedJson<SkillSummary>('PUT',
        `/api/v1/skills/${encodeURIComponent(skillCode)}/default-version`, { version }),
    updateSkillConfig: (skillCode: string, outputConfig?: string, pricingConfig?: string) =>
      client.signedJson<SkillSummary>('PUT',
        `/api/v1/skills/${encodeURIComponent(skillCode)}/config`, { outputConfig, pricingConfig }),
    invocationSpec: (skillCode: string, format: 'markdown' | 'openapi' | 'tool-schema') =>
      client.signedJson<string>('GET',
        `/api/v1/skills/${encodeURIComponent(skillCode)}/invocation-spec${buildQuery({ format })}`),
    downloadPackage: (skillCode: string, version?: string) =>
      client.signedJson<PackageDownloadView>('GET',
        `/api/v1/skills/${encodeURIComponent(skillCode)}/package${buildQuery({ version })}`),
    marketplace: (pageNo: number, pageSize: number) =>
      client.signedJson<{ total: number; items: MarketplaceItem[] }>('GET',
        `/api/v1/marketplace/skills${buildQuery({ pageNo, pageSize })}`),

    // ---- 执行查询 / 取消（业务面 HMAC）----
    execution: (taskId: string) =>
      client.signedJson<ExecutionView>('GET', `/api/v1/executions/${encodeURIComponent(taskId)}`),
    cancelExecution: (taskId: string) =>
      client.signedJson<{ taskId: string; status: string; cancelled: boolean }>('POST',
        `/api/v1/executions/${encodeURIComponent(taskId)}/cancel`),

    // ---- 账户（业务面 HMAC）----
    balance: () => client.signedJson<BalanceView>('GET', '/api/v1/account/balance'),
    transactions: (taskId?: string, pageNo = 1, pageSize = 20) =>
      client.signedJson<TransactionPage>('GET',
        `/api/v1/account/transactions${buildQuery({ taskId, pageNo, pageSize })}`),

    // ---- AppKey 管理 / 点数入账（管理面 X-Admin-Token）----
    adminListKeys: (tenantId?: string, pageNo = 1, pageSize = 20) =>
      client.adminJson<AdminKeyPage>('GET',
        `/api/v1/admin/app-keys${buildQuery({ tenantId, pageNo, pageSize })}`),
    adminIssueKey: (tenantId: string, quota?: string, callbackDomains?: string) =>
      client.adminJson<{ appKeyId: string; appSecret: string }>('POST',
        '/api/v1/admin/app-keys', { tenantId, quota, callbackDomains }),
    adminResetSecret: (appKeyId: string) =>
      client.adminJson<{ appKeyId: string; appSecret: string }>('POST',
        `/api/v1/admin/app-keys/${encodeURIComponent(appKeyId)}/reset-secret`),
    adminUpdateKeyStatus: (appKeyId: string, status: 0 | 1) =>
      client.adminJson<Record<string, unknown>>('PUT',
        `/api/v1/admin/app-keys/${encodeURIComponent(appKeyId)}/status`, { status }),
    adminUpsertModelProvider: (payload: {
      alias: string; provider: string; modelName: string; endpoint?: string
      apiKey?: string; fallbackAlias?: string; maxQps?: number
      costPer1kInput?: string; costPer1kOutput?: string; costPerCall?: string; status?: number
    }) => client.adminJson<ModelProviderView>('POST', '/api/v1/admin/model-providers', payload),
    adminListModelProviders: () =>
      client.adminJson<ModelProviderView[]>('GET', '/api/v1/admin/model-providers'),
    adminDeleteModelProvider: (alias: string) =>
      client.adminJson<void>('DELETE', `/api/v1/admin/model-providers/${encodeURIComponent(alias)}`),
    adminModelProviderStatus: (alias: string, status: 0 | 1) =>
      client.adminJson<ModelProviderView>('PUT',
        `/api/v1/admin/model-providers/${encodeURIComponent(alias)}/status`, { status }),

    adminListKbs: () => client.adminJson<KbView[]>('GET', '/api/v1/admin/kbs'),
    adminCreateKb: (tenantId: string, name: string, embeddingAlias?: string) =>
      client.adminJson<KbView>('POST', '/api/v1/admin/kbs',
        { tenantId, name, embeddingAlias }),
    adminDeleteKb: (kbId: string) =>
      client.adminJson<void>('DELETE', `/api/v1/admin/kbs/${encodeURIComponent(kbId)}`),
    adminListKbDocuments: (kbId: string) =>
      client.adminJson<KbDocumentView[]>('GET',
        `/api/v1/admin/kbs/${encodeURIComponent(kbId)}/documents`),
    adminAddKbDocument: (kbId: string, file: File) =>
      client.adminUpload<KbDocumentView>(
        `/api/v1/admin/kbs/${encodeURIComponent(kbId)}/documents`, file),
    adminIngestKbDocument: (kbId: string, docId: string) =>
      client.adminJson<{ docId: string; chunkCount: number; indexed: boolean; message?: string }>(
        'POST', `/api/v1/admin/kbs/${encodeURIComponent(kbId)}/documents/${encodeURIComponent(docId)}/ingest`),
    adminDeleteKbDocument: (kbId: string, docId: string) =>
      client.adminJson<void>('DELETE',
        `/api/v1/admin/kbs/${encodeURIComponent(kbId)}/documents/${encodeURIComponent(docId)}`),

    adminSysConfig: () =>
      client.adminJson<Record<string, string>>('GET', '/api/v1/admin/sys-config'),
    adminUpdateSysConfig: (items: Record<string, string>) =>
      client.adminJson<Record<string, string>>('PUT', '/api/v1/admin/sys-config', items),

    adminAlertConfig: () =>
      client.adminJson<AlertConfigView>('GET', '/api/v1/admin/alert-config'),
    adminSaveAlertConfig: (config: { webhookUrl: string; secret: string;
      runningSeconds: number; tokensThreshold: number }) =>
      client.adminJson<AlertConfigView>('PUT', '/api/v1/admin/alert-config', config),
    adminTestAlertConfig: () =>
      client.adminJson<{ ok: boolean; message: string; response?: string }>(
        'POST', '/api/v1/admin/alert-config/test'),

    adminMetricsDashboard: (hours: number, topN = 5) =>
      client.adminJson<any>('GET', `/api/v1/admin/metrics/dashboard?hours=${hours}&topN=${topN}`),
    adminListExecutions: (hours: number, opts: {
      status?: string; skill?: string; tenant?: string; onlyFailed?: boolean;
      sortBy?: string; pageNo: number; pageSize: number
    }) =>
      client.adminJson<{ total: number; records: any[] }>('GET',
        '/api/v1/admin/executions' + buildQuery({
          hours,
          status: opts.status || undefined,
          skillCode: opts.skill,
          tenantId: opts.tenant,
          onlyFailed: opts.onlyFailed ? 'true' : undefined,
          sortBy: opts.sortBy || undefined,
          pageNo: opts.pageNo,
          pageSize: opts.pageSize,
        })),
    adminForceCancel: (taskId: string) =>
      client.adminJson<{ taskId: string; status: string; cancelled: boolean }>('POST',
        `/api/v1/admin/executions/${encodeURIComponent(taskId)}/force-cancel`),
    adminResendCallback: (taskId: string) =>
      client.adminJson<any>('POST', `/api/v1/admin/executions/${encodeURIComponent(taskId)}/callback-resend`),
    retryExecution: (taskId: string) =>
      client.signedJson<{ taskId: string; status: string }>('POST',
        `/api/v1/executions/${encodeURIComponent(taskId)}/retry`),
    adminGiveUpCallback: (taskId: string) =>
      client.adminJson<any>('POST', `/api/v1/admin/executions/${encodeURIComponent(taskId)}/callback-giveup`),
    adminExecutionDetail: (taskId: string) =>
      client.adminJson<ExecutionView>('GET', `/api/v1/admin/executions/${encodeURIComponent(taskId)}`),
    adminExecutionEvents: (taskId: string) =>
      client.adminJson<ExecutionEventView[]>('GET',
        `/api/v1/admin/executions/${encodeURIComponent(taskId)}/events`),
    adminExecutionInput: (taskId: string) =>
      client.adminJson<unknown>('GET', `/api/v1/admin/executions/${encodeURIComponent(taskId)}/input`),
    adminMetricsOverview: () =>
      client.adminJson<MetricsOverview>('GET', '/api/v1/admin/metrics/overview'),

    adminRecharge: (appKeyId: string, points: number, orderNo: string) =>
      client.adminJson<RechargeResult>('POST',
        '/api/v1/admin/credits/recharge', { appKeyId, points, orderNo }),

    // ---- Agent 目录层（V3.0：管理面 JWT + 开放面 HMAC）----
    adminListAgents: (opts: { tenantId?: string; agentCode?: string; visibility?: string;
      status?: number; pageNo: number; pageSize: number }) =>
      client.adminJson<AgentPage>('GET', '/api/v1/admin/agents' + buildQuery({
        tenantId: opts.tenantId || undefined,
        agentCode: opts.agentCode || undefined,
        visibility: opts.visibility || undefined,
        status: opts.status,
        pageNo: opts.pageNo,
        pageSize: opts.pageSize,
      })),
    adminAgentDetail: (tenantId: string, agentCode: string) =>
      client.adminJson<AgentDetail>('GET',
        `/api/v1/admin/agents/${encodeURIComponent(tenantId)}/${encodeURIComponent(agentCode)}`),
    adminRegisterAgent: (tenantId: string, payload: {
      agentCode: string; name: string; description?: string; iconUrl?: string
      visibility?: string }) =>
      client.adminJson<AgentSummary>('POST',
        `/api/v1/admin/agents/${encodeURIComponent(tenantId)}`, payload),
    adminUpdateAgent: (tenantId: string, agentCode: string, payload: {
      name?: string; description?: string; iconUrl?: string }) =>
      client.adminJson<AgentSummary>('PUT',
        `/api/v1/admin/agents/${encodeURIComponent(tenantId)}/${encodeURIComponent(agentCode)}`,
        payload),
    adminRegisterAgentVersion: (tenantId: string, agentCode: string, payload: {
      version: string; bindSkillTenant?: string; bindSkillCode?: string
      bindSkillVersion?: string; runtimeType?: string
      config?: string; changelog?: string
      capabilities?: { capabilityCode: string; weight?: number }[] }) =>
      client.adminJson<AgentVersionView>('PUT',
        `/api/v1/admin/agents/${encodeURIComponent(tenantId)}/${encodeURIComponent(agentCode)}`
        + `/versions`, payload),
    adminReviewAgentVersion: (tenantId: string, agentCode: string, version: string,
                              status: 1 | 2, reason?: string) =>
      client.adminJson<AgentVersionView>('PUT',
        `/api/v1/admin/agents/${encodeURIComponent(tenantId)}/${encodeURIComponent(agentCode)}`
        + `/versions/${encodeURIComponent(version)}/status`, { status, reason }),
    adminSetAgentDefaultVersion: (tenantId: string, agentCode: string, version: string) =>
      client.adminJson<AgentSummary>('PUT',
        `/api/v1/admin/agents/${encodeURIComponent(tenantId)}/${encodeURIComponent(agentCode)}`
        + `/default-version`, { version }),
    adminSetAgentVisibility: (tenantId: string, agentCode: string,
                              visibility: 'PUBLIC' | 'PRIVATE') =>
      client.adminJson<AgentSummary>('PUT',
        `/api/v1/admin/agents/${encodeURIComponent(tenantId)}/${encodeURIComponent(agentCode)}`
        + `/visibility`, { visibility }),
    adminUpdateAgentConfig: (tenantId: string, agentCode: string, payload: {
      slaConfig?: string; costTag?: string }) =>
      client.adminJson<AgentSummary>('PUT',
        `/api/v1/admin/agents/${encodeURIComponent(tenantId)}/${encodeURIComponent(agentCode)}`
        + `/config`, payload),
    adminDeleteAgent: (tenantId: string, agentCode: string) =>
      client.adminJson<void>('DELETE',
        `/api/v1/admin/agents/${encodeURIComponent(tenantId)}/${encodeURIComponent(agentCode)}`),
    adminListAgentCapabilities: (keyword?: string, enabledOnly?: boolean) =>
      client.adminJson<AgentCapabilityPage>('GET',
        `/api/v1/admin/agents/capabilities` + buildQuery({
          keyword: keyword || undefined, enabledOnly: enabledOnly ? 'true' : undefined })),
    adminUpsertAgentCapability: (payload: {
      capabilityCode: string; capabilityName: string; groupName?: string
      description?: string; enabled?: number; sortNo?: number }) =>
      client.adminJson<AgentCapabilityView>('POST',
        '/api/v1/admin/agents/capabilities', payload),
    adminSetAgentCapabilityStatus: (capabilityCode: string, enabled: boolean) =>
      client.adminJson<AgentCapabilityView>('PUT',
        `/api/v1/admin/agents/capabilities/${encodeURIComponent(capabilityCode)}/status`,
        { enabled }),

    // ---- Agent 开放面（HMAC；目录预览 / 路由测试 / 试运行）----
    listAgents: (opts: { capability?: string; keyword?: string; pageNo: number; pageSize: number }) =>
      client.signedJson<AgentDirectoryPage>('GET', '/api/v1/agents' + buildQuery({
        capability: opts.capability || undefined,
        keyword: opts.keyword || undefined,
        pageNo: opts.pageNo,
        pageSize: opts.pageSize,
      })),
    agentDetail: (agentCode: string) =>
      client.signedJson<AgentDirectoryDetail>('GET',
        `/api/v1/agents/${encodeURIComponent(agentCode)}`),
    agentMatch: (payload: { requireCapabilities?: string[]; keyword?: string; topK?: number }) =>
      client.signedJson<AgentMatchPage>('POST', '/api/v1/agents/match', payload),
    agentExecute: (agentCode: string, payload: {
      count?: number; clientRequestId: string; instructions?: string; context?: unknown
      materials?: { type: string; url: string; content?: string }[] }) =>
      client.signedJson<AgentExecuteResult>('POST',
        `/api/v1/agents/${encodeURIComponent(agentCode)}/execute`, payload),
    agentInvocationSpec: (agentCode: string, format: 'markdown' | 'openapi' | 'tool-schema') =>
      client.signedJson<string>('GET',
        `/api/v1/agents/${encodeURIComponent(agentCode)}/invocation-spec${buildQuery({ format })}`),

    // ---- 画布编排（V3.1：管理面 JWT）----
    listWorkflows: (opts: { keyword?: string; status?: number; pageNo: number; pageSize: number }) =>
      client.adminJson<WorkflowPage>('GET', '/api/v1/admin/workflows' + buildQuery({
        keyword: opts.keyword || undefined,
        status: opts.status,
        pageNo: opts.pageNo,
        pageSize: opts.pageSize,
      })),
    workflowDetail: (workflowCode: string) =>
      client.adminJson<WorkflowDetail>('GET',
        `/api/v1/admin/workflows/${encodeURIComponent(workflowCode)}`),
    createWorkflow: (workflowCode: string, payload: {
      name: string; description?: string; graph?: WorkflowGraph }) =>
      client.adminJson<WorkflowSummary>('POST',
        `/api/v1/admin/workflows/${encodeURIComponent(workflowCode)}`, payload),
    saveWorkflow: (workflowCode: string, payload: {
      name?: string; description?: string; graph?: WorkflowGraph }) =>
      client.adminJson<WorkflowSummary>('PUT',
        `/api/v1/admin/workflows/${encodeURIComponent(workflowCode)}`, payload),
    setWorkflowStatus: (workflowCode: string, status: 1 | 2) =>
      client.adminJson<WorkflowSummary>('PUT',
        `/api/v1/admin/workflows/${encodeURIComponent(workflowCode)}/status`, { status }),
    deleteWorkflow: (workflowCode: string) =>
      client.adminJson<void>('DELETE',
        `/api/v1/admin/workflows/${encodeURIComponent(workflowCode)}`),
    generateWorkflow: (requirement: string, alias?: string) =>
      client.adminJson<{ graph: WorkflowGraph; note: string | null }>(
        'POST', '/api/v1/admin/workflows/generate', { requirement, alias }),
    runWorkflow: (workflowCode: string, payload: { instructions: string }) =>
      client.adminJson<WorkflowRunView>('POST',
        `/api/v1/admin/workflows/${encodeURIComponent(workflowCode)}/runs`, payload),
    listWorkflowRuns: (workflowCode: string | undefined, pageNo: number, pageSize: number) =>
      client.adminJson<WorkflowRunPage>('GET',
        '/api/v1/admin/workflows/runs' + buildQuery({
          workflowCode: workflowCode || undefined, pageNo, pageSize })),
    workflowRun: (runId: string) =>
      client.adminJson<WorkflowRunView>('GET',
        `/api/v1/admin/workflows/runs/${encodeURIComponent(runId)}`),
    cancelWorkflowRun: (runId: string) =>
      client.adminJson<WorkflowRunView>('POST',
        `/api/v1/admin/workflows/runs/${encodeURIComponent(runId)}/cancel`),

    // ---- MCP 注册中心（V3.3）----
    listMcpServers: (opts: { keyword?: string; status?: number; pageNo: number; pageSize: number }) =>
      client.adminJson<McpServerRow[]>('GET', '/api/v1/admin/mcp-servers' + buildQuery({
        keyword: opts.keyword || undefined, status: opts.status,
        pageNo: opts.pageNo, pageSize: opts.pageSize,
      })),
    registerMcpServer: (serverCode: string, payload: {
      name: string; description?: string; endpointOverride?: string
      nacosServiceName?: string; authType?: string; authHeader?: string
      authCredential?: string; tags?: string }) =>
      client.adminJson<Record<string, unknown>>('POST',
        `/api/v1/admin/mcp-servers/${encodeURIComponent(serverCode)}`, payload),
    deleteMcpServer: (serverCode: string) =>
      client.adminJson<void>('DELETE',
        `/api/v1/admin/mcp-servers/${encodeURIComponent(serverCode)}`),
    setMcpServerStatus: (serverCode: string, status: 0 | 1) =>
      client.adminJson<void>('PUT',
        `/api/v1/admin/mcp-servers/${encodeURIComponent(serverCode)}/status`, { status }),
    refreshMcpServer: (serverCode: string) =>
      client.adminJson<{ health: string; tools: number }>('POST',
        `/api/v1/admin/mcp-servers/${encodeURIComponent(serverCode)}/refresh`),
    mcpServerTools: (serverCode: string) =>
      client.adminJson<McpToolRow[]>('GET',
        `/api/v1/admin/mcp-servers/${encodeURIComponent(serverCode)}/tools`),
    listToolGrants: (agentCode?: string) =>
      client.adminJson<McpToolGrantRow[]>('GET',
        '/api/v1/admin/mcp-servers/grants' + buildQuery({ agentCode: agentCode || undefined })),
    grantTool: (payload: { tenantId: string; agentCode: string; version: string
      serverCode: string; toolName: string }) =>
      client.adminJson<McpToolGrantRow>('POST', '/api/v1/admin/mcp-servers/grants', payload),
    revokeToolGrant: (grantId: number) =>
      client.adminJson<void>('DELETE', `/api/v1/admin/mcp-servers/grants/${grantId}`),

    // ---- 对话会话（V3.4）----
    adminListAgentSessions: (opts: { agentCode?: string; tenantId?: string;
      pageNo: number; pageSize: number }) =>
      client.adminJson<AgentSessionRow[]>('GET', '/api/v1/admin/agents/sessions' + buildQuery({
        agentCode: opts.agentCode || undefined,
        tenantId: opts.tenantId || undefined,
        pageNo: opts.pageNo, pageSize: opts.pageSize,
      })),
    adminAgentSessionMessages: (sessionId: string) =>
      client.adminJson<AgentSessionMessageRow[]>('GET',
        `/api/v1/admin/agents/sessions/${encodeURIComponent(sessionId)}/messages`),

    // ---- 评测体系（V3.5）----
    listEvalDatasets: (opts: { keyword?: string; pageNo: number; pageSize: number }) =>
      client.adminJson<{ total: number; rows: EvalDatasetRow[] }>('GET',
        '/api/v1/admin/evals/datasets' + buildQuery({
          keyword: opts.keyword || undefined, pageNo: opts.pageNo, pageSize: opts.pageSize })),
    saveEvalDataset: (datasetCode: string, payload: {
      name: string; description?: string; targetAgentCode: string
      judgeAlias?: string; passThreshold?: number; gateEnabled?: boolean
      minPassRate?: number }) =>
      client.adminJson<Record<string, unknown>>('POST',
        `/api/v1/admin/evals/datasets/${encodeURIComponent(datasetCode)}`, payload),
    deleteEvalDataset: (datasetCode: string) =>
      client.adminJson<void>('DELETE',
        `/api/v1/admin/evals/datasets/${encodeURIComponent(datasetCode)}`),
    evalCases: (datasetCode: string) =>
      client.adminJson<EvalCaseRow[]>('GET',
        `/api/v1/admin/evals/datasets/${encodeURIComponent(datasetCode)}/cases`),
    saveEvalCase: (datasetCode: string, caseId: number | undefined, payload: {
      name: string; sortNo?: number; input: string; expected?: string
      scoringType: string; enabled?: number }) =>
      client.adminJson<Record<string, unknown>>(caseId ? 'PUT' : 'POST',
        `/api/v1/admin/evals/datasets/${encodeURIComponent(datasetCode)}/cases`
        + (caseId ? `/${caseId}` : ''), payload),
    deleteEvalCase: (datasetCode: string, caseId: number) =>
      client.adminJson<void>('DELETE',
        `/api/v1/admin/evals/datasets/${encodeURIComponent(datasetCode)}/cases/${caseId}`),
    startEvalRun: (datasetCode: string, payload: {
      targetVersion?: string; concurrency?: number; timeoutMs?: number; judgeAlias?: string }) =>
      client.adminJson<EvalRunRow>('POST',
        `/api/v1/admin/evals/datasets/${encodeURIComponent(datasetCode)}/runs`, payload),
    listEvalRuns: (datasetCode: string | undefined, targetAgentCode: string | undefined,
                   pageNo: number, pageSize: number) =>
      client.adminJson<{ total: number; rows: EvalRunRow[] }>('GET',
        '/api/v1/admin/evals/runs' + buildQuery({
          datasetCode: datasetCode || undefined,
          targetAgentCode: targetAgentCode || undefined,
          pageNo, pageSize })),
    evalRunDetail: (runId: string) =>
      client.adminJson<EvalRunRow>('GET',
        `/api/v1/admin/evals/runs/${encodeURIComponent(runId)}`),
    evalRunCases: (runId: string) =>
      client.adminJson<EvalCaseResultRow[]>('GET',
        `/api/v1/admin/evals/runs/${encodeURIComponent(runId)}/cases`),

    // ---- 治理（V3.6：审计 + per-Agent 配额 + 熔断）----
    listAuditLogs: (opts: { actor?: string; keyword?: string; result?: string;
      pageNo: number; pageSize: number }) =>
      client.adminJson<{ total: number; rows: AuditLogRow[]; droppedCount: number }>('GET',
        '/api/v1/admin/audit-logs' + buildQuery({
          actor: opts.actor || undefined,
          keyword: opts.keyword || undefined,
          result: opts.result || undefined,
          pageNo: opts.pageNo, pageSize: opts.pageSize,
        })),
    listAgentQuotas: (agentCode?: string) =>
      client.adminJson<AgentQuotaRow[]>('GET',
        '/api/v1/admin/agents/quotas' + buildQuery({ agentCode: agentCode || undefined })),
    upsertAgentQuota: (agentCode: string, payload: {
      qps?: number; dailyLimit?: number; enabled: boolean; remark?: string }) =>
      client.adminJson<AgentQuotaRow>('PUT',
        `/api/v1/admin/agents/quotas/${encodeURIComponent(agentCode)}`, payload),
    deleteAgentQuota: (agentCode: string) =>
      client.adminJson<void>('DELETE',
        `/api/v1/admin/agents/quotas/${encodeURIComponent(agentCode)}`),
    circuitBreakers: () =>
      client.adminJson<{ key: string; state: string; windowCount: number;
        failureCount: number; failureRatePercent: number }[]>('GET',
        '/api/v1/admin/metrics/circuit-breakers'),

    // ---- 对话（开放面 HMAC；管理台试聊用）----
    agentChat: (agentCode: string, payload: { sessionId?: string; message: string }) =>
      client.signedJson<{ sessionId: string; reply: string; messageCount: number;
        latencyMs: number }>('POST',
        `/api/v1/agents/${encodeURIComponent(agentCode)}/chat`, payload),
    agentChatSessions: (agentCode: string, pageNo: number, pageSize: number) =>
      client.signedJson<AgentSessionRow[]>('GET',
        `/api/v1/agents/${encodeURIComponent(agentCode)}/chat/sessions`
        + buildQuery({ pageNo, pageSize })),
  }
})()
