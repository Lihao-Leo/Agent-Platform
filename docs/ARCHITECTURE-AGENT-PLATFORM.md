> **⚠️ 本文档已合入 ARCHITECTURE-AGENTGATE.md（v8.0）**。以下内容保留作为路线图决策记录，最新技术方案见 ARCHITECTURE-AGENTGATE.md。

# Agent Platform Agent 平台总体改造方案（V3.0 起）

> **定位**：本文档是「企业级智能体管理平台」改造的总体设计与阶段路线图，与
> [`ARCHITECTURE.md`](ARCHITECTURE.md)（Skill 执行平台技术方案）**并存互引、增量演进**——
> 执行/计费/沙箱/观测等底座设计不在此复制，按需引用原文档章节号。
> v3.0 已实现第 1 层（Agent 注册与目录层），其余各层为本轮评审通过的演进设计。

| 项 | 内容 |
|---|---|
| 版本 | v3.0（Phase 1 已实施；Phase 2~5 为设计基线） |
| 日期 | 2026-12-03 |
| 核心模型 | **Agent = 目录与治理实体（一等公民），Skill = 执行资产**；agent_version 绑定 skill_code+version 作运行体；执行复用受理五关（`ARCHITECTURE.md` §4.2），worker 零改动 |
| 提供方形态 | 运营代管（管理后台登记上架，无开发者自助门户） |
| 编排引擎选型 | 自研轻量引擎：DAG 状态机落 MySQL、事件走 RocketMQ、记忆用 Redis+MySQL——**零新增部署组件** |

## 0. 术语与边界

- **Agent**：目录与治理实体。能力标签、版本、SLA、成本标签、（后续阶段的）工具授权、编排引用都挂在 Agent/agent_version 上。
- **Skill**：执行资产（`ARCHITECTURE.md` §4.1），包类型 CODE/AGENT。Agent 的**运行体**是绑定的 Skill；计费（pricing_config）与产出契约（output_config）**唯一真相在 Skill**——Agent 层不做计费（有意为之的简化，见 §12 风险 5）。
- **双层「能力」概念**（必须区分，运营易混淆）：
  - `skill.required_abilities`：**平台资源能力**（llm-text / video-gen / kb…），决定沙箱镜像选择（§4.6）；
  - `agent_capability`：**业务能力标签**（copywriting / data-analysis…），决定目录检索与按能力路由。
- **目录「公开」边界**：`/api/v1/agents/**` 与 marketplace 同语义，位于 AppKey HMAC 拦截之下（`WebConfig`），仅对持 key 业务方可见可调——非匿名门户。

## 1. 总体架构：8 层与现有组件映射

```
L8 交付层        API(已有) · 定时触发器(P5) · IM机器人交付(P5) · SSE流式(P5) · 嵌入SDK(P5)
L7 观测评估      execution_event/model_call/告警(已有) · agent维度聚合(P2起) · 评估集/LLM-as-judge(P5)
L6 治理安全      RBAC/HMAC/审核(已有) · per-Agent工具授权策略(P2) · 操作审计(P2) · 脱敏/输出审核(P5)
L5 记忆状态      execution.context(已有,调用方维护) · 会话/记忆存储(P4) · checkpoint断点续跑(P4)
L4 资源调度      RateLimitService四级限流/watchdog(已有) · 优先级/agent配额/熔断/反压(P4)
L3 编排引擎      单Skill状态机(已有) · DAG工作流+动态规划器+事件总线(P3,自研零新增组件)
L2 模型工具网关  ModelGatewayService alias路由+回退链(已有) · LB/响应缓存/工具注册(MCP)/授权拦截(P2)
L1 Agent目录     agent/agent_version/能力标签/路由(P1 ✅) + 执行打通(execution.agent_*归因)
底座(不动)       受理五关 · RocketMQ · K8s Job 沙箱 · billing 冻结结算闭环 · execution_event 观测
```

## 2. 第 1 层 Agent 注册与目录层（✅ Phase 1 已实现）

### 2.1 目标

所有 Agent 登记（能力、版本、权限、成本标签、SLA 可检索）；业务方按能力标签路由发现 Agent；Agent 执行与既有受理管线打通。

### 2.2 现状复用点

| 复用 | 位置 |
|---|---|
| 版本审核状态机（0 待审/1 发布/2 废弃终态）+ 审计列写法 | `SkillService.reviewVersion`（AgentService 对齐同款） |
| 解析语义（本租户优先 → PUBLIC 回退） | `ExecuteService.resolveSkill`（AgentService.resolveForCaller 同款） |
| 调用说明导出 | `InvocationSpecExporter`（Agent 导出复用，标题/入口替换） |
| RBAC 权限点 + `@RequirePermission` | `security/Permissions`（新增 agent:* 五点） |
| 受理五关与幂等/冻结/退款不变量 | `ExecuteService`（新增 submitForAgent 最小侵入） |

### 2.3 数据模型

```
agent（目录实体）        agent_version（版本=绑定运行体）      agent_capability（标签字典）
  tenant_id+agent_code     agent_id+version (uk)                capability_code (uk)
  visibility               bind_skill_tenant/code/version       group_name/sort_no
  default_version          config JSON(向前兼容,P1不消费)        
  sla_config JSON          status 0/1/2 + reviewer 审计列      agent_capability_rel
  cost_tag JSON                                                 agent_version_id+capability_code(uk)
  status 1/0                                                    weight（路由权重）

execution 加列：agent_code / agent_version / agent_id（归因快照；nullable 对 worker 显式列清单零影响）
```

关键语义：
- **绑定精确解析**：受理按 `(bind_skill_tenant, bind_skill_code)` 直查，**不走 caller 两级回退**——caller 租户下同名 Skill 不得劫持绑定；跨租户绑定要求 Skill 为 PUBLIC（登记时校验 + 受理时防御性校验）。
- `bind_skill_version=NULL` = 受理时固化该 Skill 当前默认版本（运营便利；复现锚点仍为 execution.skill_version+package_sha256；后续收紧见 §12 风险 2）。
- **幂等一致性**：幂等域为 AppKey 全局（`uk_key_client_req` 不分入口）——Agent 入口命中幂等时校验命中行 agent_code 一致，不一致（含直连入口占用）显式 40001。
- **retry 归因恢复**：input.json 契约不变（不含 agentCode）；失败任务重试从 execution 行读 `agent_id+agent_version` 找回绑定走精确解析；绑定记录已随 Agent 删除时退化为直连重试（版本已钉死仍可复现）。

### 2.4 接口清单（已实现）

**管理面**（JWT + 权限点，`/api/v1/admin/agents`）：

| 端点 | 权限 |
|---|---|
| `GET /` 列表（tenantId/agentCode/visibility/status 过滤）· `GET /{tenantId}/{agentCode}` 详情（版本含审计列与能力标签） | agent:read |
| `POST /{tenantId}` 登记 · `PUT /{tenantId}/{agentCode}` 更新元数据 · `POST .../versions` 登记版本（绑定+能力+config） | agent:register |
| `PUT .../versions/{version}/status` 审核（1/2+reason）· `PUT .../default-version`（秒级回滚） | agent:review |
| `PUT .../visibility` 上下架 · `PUT .../config` SLA/成本标签 · 能力字典 `POST /capabilities`、`PUT /capabilities/{code}/status` | agent:publish |
| `DELETE /{tenantId}/{agentCode}`（硬删，历史执行保留审计） | agent:delete |

**开放面**（AppKey HMAC，`/api/v1/agents`）：

| 端点 | 说明 |
|---|---|
| `GET /` 目录列表（PUBLIC+本租户，capability/keyword 过滤分页） | 目录检索 |
| `GET /{agentCode}` 详情（SLA/成本标签/能力/绑定 Skill 定价与调用契约摘要） | 目录详情 |
| `POST /match` 能力路由打分（requireCapabilities 命中数 × weight 降序 topK；无能力入参时退化为 keyword 检索） | 按技能路由 |
| `POST /{agentCode}/execute` 受理执行（请求体=ExecuteRequest 去掉 skillCode/version；五关全复用） | 执行入口 |
| `GET /{agentCode}/invocation-spec?format=markdown` 调用说明导出（标题/入口换为 Agent） | 对接物料 |

任务查询/取消/重试复用既有 `/api/v1/executions/**`（ExecutionView 已带 agent 维度）。

### 2.6 双运行时：SANDBOX / REMOTE_MCP（✅ V3.2 远程 Agent，混合模式）

**核心模型扩展**：`Agent = 目录与治理实体` 不变，`执行体` 从单一 Skill 沙箱扩展为双形态——

| | SANDBOX（V3.0 现状） | REMOTE_MCP（V3.2 新增） |
|---|---|---|
| 部署位置 | 平台 K8s 沙箱（每任务一 Job） | **业务服务自持**，启动时注册 Nacos |
| 目录登记 | agent_version 绑定 skill_code+version | agent_version.runtimeType=REMOTE_MCP + config: {serviceName, tool, endpointOverride?, timeoutMs} |
| 调用链路 | MQ → worker 沙箱 | 引擎/开放面 → Nacos 按服务名发现健康实例（LB 随机）→ **MCP Streamable HTTP**（initialize → tools/call，入参 {instructions, context}，出参 content[].text） |
| 计费 | Skill pricing（冻结-结算） | 不计费（FREE 语义；差异化计费留后续 config.pricingOverride） |
| 观测 | execution + model_call | 同一 execution 记录（哨兵 package_sha256="REMOTE-MCP"、skill_code=agentCode）+ 输出落 artifacts（text 预览自动带出） |

- 约定：Nacos 服务名缺省 `mcp-agent-{agentCode}`；MCP 端点 = 服务地址 + `/mcp`；`*` 未配 Nacos 时 endpointOverride 直连（本地/测试）
- 引擎画布节点无差别混排：INTENT → Agent(SANDBOX) → Agent(REMOTE) 同图编排
- 超时：config.timeoutMs（默认 120s），引擎 tick 清扫 RUNNING 超时任务强制失败
- 远程治理配额（per-Agent QPS/预算）为后续阶段项（P4 agent_quota 天然覆盖）

### 2.5 打分路由（P1 口径）

`selectMatchCandidates` JOIN 查询：候选集 = 租户可见（PUBLIC + 本租户）∧ status=1 ∧ 默认版本已发布；score = Σ(命中能力 × weight)；keyword 对 name/code/description LIKE 加权；同分按 id 倒序。内存排序不引 ES/向量检索——语义化路由（embedding 相似度）留后续阶段。

## 2.7 MCP 注册中心（✅ V3.3 落地，原第 2 层 tool_registry 具体化为 MCP 语义）

**定位**：Nacos 管实例发现（技术注册），平台管业务注册（这是谁的/什么能力/谁能调/健康/计费口径）——互补不重复。

- `mcp_server` 目录（endpoint_override 直连 或 nacos_service_name 发现；auth NONE/BEARER/HEADER 凭据 AES 加密；tags/健康状态/上下架）
- `mcp_tool` 聚合（initialize → tools/list 定期刷新缓存：工具名/描述/入参 Schema；健康探测 sweep 60s）
- `agent_tool_grant` per-Agent 授权（未授权经网关代理 403）；`/api/internal/mcp/tools/call` 内部代理端点（X-Internal-Token，沙箱 toolset 消费，凭据永不下发包）
- 画布新增 **TOOL 节点**（图校验引用启用态工具；引擎同步执行；节点输出透传工具文本）
- 管理页 `/mcp`（JWT mcp:read/manage）：目录/健康徽标/登记/刷新/工具聚合/授权管理
- 测试：McpRegistryTest（进程内 MCP server：注册→聚合→授权→代理调用）+ 引擎 TOOL 节点端到端

### 2.8 评测体系（✅ V3.5 落地，原第 7 层评测具体化）

- 四表：`eval_dataset`（评测集：目标 Agent + judge_alias + LLM 阈值 + 发布门禁）/ `eval_case`（用例：输入 + 期望 JSON + 评分方式）/ `eval_run`（运行：并发/超时/通过率/平均分/P95）/ `eval_case_result`（用例结果：评分明细/实际输出/错误隔离）
- **评分器**：CONTAINS_ALL / CONTAINS_ANY / REGEX（规则，命中比计分）+ **LLM-as-judge**（经模型网关，rubric + 参考答案 + JSON 分数解析 + 正则兜底；判分调用落 model_call kind=judge 可观测成本）
- **执行**：REMOTE_MCP = MCP 同步直调（message 契约）；SANDBOX = 引擎系统 Key 受理 + 轮询终态 + 首个文本产物为输出（计费语义同常规）
- **生产语义**：并发受控（Semaphore）· 单用例超时 + 总预算超时兜底 · ERROR 不入通过率分母 · 同数据集互斥 · 用例级错误隔离 · PARTIAL 终态（部分通过）
- **发布门禁**：gate_enabled 评测集绑目标 Agent——`setDefaultVersion` / 上架 PUBLIC 前校验「该版本最新 run 通过率 ≥ min_pass_rate」，未达标拒绝发布
- 管理页 `/evals`（eval:read/manage）：评测集/用例管理、发起运行、运行历史、用例结果明细（评分理由展开）

## 3. 第 2 层 模型/工具网关层（Phase 2）

**现状复用**：`ModelGatewayService`（alias 路由 + fallback_alias 回退链 + max_qps + token 费率折算）、model_provider 表、`/v1/chat/completions` OpenAI 兼容面、沙箱 internal-token 鉴权（§4.5）。

**缺口**：无租户/Agent 维度路由策略、无响应缓存、无工具（MCP）注册与授权、无限流粒度到模型调用侧。

**演进设计**（表 + 组件职责）：
- `model_route_policy`：scope_type(GLOBAL/TENANT/AGENT) + scope_value → alias 链、缓存 TTL。ModelGatewayService 路由前查策略（AGENT 优先于 TENANT 优先于 GLOBAL）。
- `tool_registry`：tool_code、transport(MCP|HTTP)、endpoint、auth_cipher（AES）、sandbox_required、timeout_ms。
- `agent_tool_grant`：agent_version_id × tool_code + scope JSON——**策略引擎雏形**：网关侧工具代理调用前校验授权，未授权 403。
- `tool_call` 表：task_id/seq/tool_code/duration/status/cost_points（复用 model_call 结构扩展或独立表）。
- 响应缓存：Redis，key = alias + hash(body)，仅幂等只读类调用（temperature=0 且标记 cacheable）。
- Agent 配置下发通道：agent_version.config 经 gateway 写入沙箱 env / input.json.context（§4.5 注入点已存在）。

**集成点**：worker toolset 的 llm/kb_query/video_gen 保持不变；新工具统一走网关代理面。

### 3.1 画布增强（✅ V3.7 落地：LLM 节点 + 代码节点 + UI 2.0）

**定位："Agent Pipeline Composer"**——编排的是 Agent 和工具之间的胶水逻辑，不是 Dify 的全能 Workflow Builder。复杂 AI 逻辑封装在 Agent 内部（SANDBOX 包或业务服务），画布只做 Agent/工具间编排。

新增节点类型：
- **LLM 节点**（TYPE_LLM）：单次模型调用（system prompt + user prompt 模板 + 模型 alias），支持 `{{上游节点key}}` 插值引用上游输出。gateway 内直调模型网关（毫秒级），复用 IntentModelClient 通道。执行结果 `{"text": "..."}` 供下游引用
- **代码节点**（TYPE_CODE）：内嵌 Aviator 表达式引擎（400KB jar，安全表达式非任意代码执行）。输入自动聚合上游输出 Map（`agent_1.text` 取上游文本，`input` 取运行指令），`return` 值作为节点输出。毫秒级，无沙箱开销

UI 2.0：自定义节点卡片（图标芯片+副标题+状态徽标+hover删除）替代默认方块 · **拖拽组件面板**（5 类块）· 右侧 Drawer 节点配置（双击或面板新增自动弹出）· 节点悬停 × 删除 · 连线时意图路由标签 · dagre 自动布局

## 4. 第 3 层 编排引擎（Phase 3 → ✅ V3.1 提前落地画布编排核心）

**选型结论**：不引入 Temporal/Argo。DAG 状态机落 MySQL、引擎 tick 周期推进、节点执行复用现有受理管线——与「零新增部署组件」哲学一致（用户已拍板）。

**已实现（V3.1 画布编排）**：
- `workflow_definition`（graph JSON DSL）/ `workflow_run`（图快照防定义变更影响在途 run）/ `workflow_node_run` 三表
- `WorkflowEngineService`：DAG 状态机（节点迁移全条件更新防双提交，tick 与同步推进可并发）；每个 AGENT 节点 = 一次既有受理（五关/计费/观测自然继承，引擎系统 AppKey 经 sys_config「workflow.system-appkey」运行时配置）
- **INTENT 节点 = 内置意图识别**：引擎直调模型网关（IntentModelClient → alias 路由 + 回退链），候选意图 + JSON 解析 + unknown 兜底；调用落 model_call（kind=intent, task_id=runId）
- **条件边 = 自动路由**：INTENT 出边 `condition.intent`（支持 `*` 兜底）；JOIN 语义——SKIPPED 分支不参与汇聚不阻塞，FAILED 传播阻塞；无激活边时跳过级联
- 管理面 `/api/v1/admin/workflows/**`：定义 CRUD（Kahn 环检测 + START/END 唯一 + 绑定 Agent 校验）/ 发布 / 触发运行 / 运行详情（画布实时点亮）/ 终止（AGENT 节点走管理台强制终止链路）
- **AI 生成编排**（`WorkflowComposer`）：自然语言需求 + 已发布 Agent 目录 → LLM 生成 DAG 草稿（不落库，画布应用后人工保存），复用全量图校验
- admin-console `/flows` 画布页：React Flow + dagre 自动布局；节点面板（开始/意图识别/Agent）；意图节点连线时选择路由标签；试运行实时点亮节点状态

**后续演进（P3 剩余）**：PARALLEL/HUMAN（HITL）节点、节点重试策略、子编排嵌套、事件总线 topic 化（当前 execution_event 扩展 stage 即可观测）。

## 5. 第 4 层 资源调度层（Phase 4）

**现状复用**：RateLimitService（Key QPS/日调 + 租户 QPS/日调/并发 RUNNING）、tenant_quota、budget、watchdog（PENDING 重投/RUNNING 收殓/Job missing 防抖）。

**演进设计**：
- `execution.priority` 列 + MQ 队列/tag 分级（HIGH/NORMAL/BATCH 三 topic 或 tag），agent 元数据声明优先级；受理时写入。
- `agent_quota`：agent_code × qps/max_running/daily_limit——受理第②关扩展为 **Key → 租户 → Agent 三层配额链**。
- `agent_circuit_breaker`：失败率滑动窗口（复用 alert_rule 采集口径）→ 自动禁用受理（半开探测恢复）。
- 长任务排队：优先级队列 + 预算感知准入（budget 冻结前校验周期余量）；反压 = 租户在途超阈值时受理降速而非拒绝。

## 6. 第 5 层 记忆与状态管理（Phase 4 后半）

**现状复用**：execution.context（≤4KB，调用方维护续跑）；KB+Milvus（跨任务知识）。

**演进设计**：
- `agent_session`：session_id、agent_code、tenant_id、status、last_active_at。
- `agent_memory`：session_id、scope(SESSION|AGENT|TENANT)、memory_key、value_ref（大值落 OSS）、expires_at；Redis 存热会话窗口。
- `agent_checkpoint`：task_id、node_key、state_ref、created_at——**断点续跑**：编排节点失败从 checkpoint 恢复（P4 依赖 P3 编排）。
- 跨 Agent 上下文传递协议：`context.contextRef`（引用 OSS/记忆键，规避 4KB 上限）；编排引擎节点间默认经 context_snapshot 传递。

## 7. 第 6 层 治理与安全（P2 策略引擎+审计；P5 脱敏审核）

**现状复用**：RBAC 四表 + `@RequirePermission`、HMAC、CryptoService AES、素材归属校验、回调 SSRF 防护+域名白名单、版本人工审核。

**演进设计**：
- `audit_log`（P2）：统一操作审计（管理面写操作 + Agent 受理/审核/上下架），actor/action/target/detail/trace_id。
- 策略引擎（P2，随 agent_tool_grant 落地）：per-Agent 工具授权即最小策略集；泛化为 `policy_rule`（scope/condition/action，受理管线插入执行）——「哪些 Agent 能写 ERP、哪些只能读」= 工具级 + 参数级 scope。
- `desensitization_rule`（P5）：正则/字段级脱敏，作用于回调体与产物预览。
- 输出审核（P5）：moderation pipeline（受理第 2.5 关或回调前拦截）。
- 成本追踪：execution.agent_code + cost_tag JSON → ConsumptionService 增加 by-agent 聚合维度。

## 8. 第 7 层 观测与评估（P2 维度聚合；P5 评估）

**现状复用**：execution_event 全链路、model_call 明细、alert_rule/record + 飞书、OTel（默认关）、MetricsService 看板、issue 工单。

**演进设计**：
- 告警规则加 agent_code 维度（alert_rule.agent_code）；Trace 事件补 agent 属性。
- 质量看板：Token/延迟/失败率按 agent 聚合（复用 MetricsService 模式）。
- 评测三表（P5）：`eval_dataset` / `eval_run` / `eval_case_result` + 评测执行器（批量受理 + 判分模型 LLM-as-judge）；回归评测挂版本发布流程（agent_version 发布前可选跑评估集）。

## 9. 第 8 层 交付层（P5）

**现状复用**：统一 async API + HMAC 回调（1/5/15min 退避）+ 轮询双通道 + 死信台。

**演进设计**：
- 定时触发器：`trigger_rule`（cron、agent_code、payload 模板、clientRequestId 策略 = `trigger-{id}-{时间槽}` 防重）；gateway 内置调度线程扫描（零新增组件）。
- IM 机器人交付：`im_channel`（channel_type: feishu|dingtalk、webhook_cipher、bind_agent_code）+ 回复适配器——复用飞书告警通道的加签实现。
- SSE 流式：模型网关已支持流式透传，编排节点输出增量外推（依赖 P3）。
- 业务嵌入：开放 API 已够；补 SDK 文档生成（复用 InvocationSpecExporter 的 tool-schema 通道）。

### 治理纵深（✅ V3.6 落地）

- **审计日志**：管理面拦截器全量捕获（POST/PUT/DELETE + 失败请求），参数脱敏（password/secret/credential/token/apikey → ***），异步批量落库（有界队列 10000 + 单消费线程批量写入 + 队列满丢弃计数），查询 API + 管理页 `/audit`（audit:read），只读无删除（防篡改语义）；拦截器注册在认证之前（DENIED 请求不漏审计）
- **依赖熔断器**：滑动窗口失败率状态机（CLOSED→OPEN→HALF_OPEN），进程内独立实例（可配置窗口/阈值/打开时长/探测数），接入远程 Agent 与 MCP 工具调用（fail-fast 返回 503），管理端点 `/circuit-breakers`（快照+手动合闸）
- **per-Agent 配额**：`agent_quota` 表 + QPS 固定窗口 + 日量计数（KvStore 原子 incr），挂载 execute/chat 受理链（配额链：Key→租户→Agent），引擎系统 Key 自动豁免

### Nacos AI Registry 集成（✅ V3.7 落地，注册发现层交给 Nacos）

**架构定位**：Agent Platform = AI Runtime（执行治理），Nacos = AI Asset Registry（注册发现）。

- Nacos 3.x AI Registry 管"有什么 AI 资产、什么版本、谁建的"（Skill/Agent/Prompt/MCP 元数据存储与发现）
- Agent Platform 管"怎么运行、怎么治理、怎么观测"（沙箱执行/计费/编排/评测/审计/熔断/配额）

**集成实现**：`NacosAiSyncService`（fire-and-forget，异步不阻塞主链路）
- Agent/Skill/MCP 数据变更时自动同步元数据到 Nacos Config Center（namespace AGENTGATE_AI）
- 通过 `skill-platform.nacos-ai.enabled` 开关控制（默认关闭，本地无 Nacos 不影响）
- 使用 Nacos Config API（nacos-client 2.4.3 已有），DataId 命名 `agent:{tenant}:{code}` / `skill:{tenant}:{code}` / `mcp:{code}`
- 同步计数与错误计数可观测（`syncCount()` / `syncErrors()`）

**不重复的部分**：Agent Platform 的执行运行时（沙箱/计费/熔断/配额）、编排画布、对话评测、审计——这些是 Nacos 永远不会做的事。

## 10. 阶段路线图

| 阶段 | 目标 | 范围 | 依赖 | 验收标准 |
|---|---|---|---|---|
| **P1 ✅（本轮）** | Agent 注册与目录层 + 执行链路打通 | 四表、管理面 CRUD+审核、开放面目录/路由/执行、execution 归因列、admin-console Agent 管理页 | 无（纯增量） | 管理台发布一个绑定 AGENT Skill 的 Agent 后，业务方持 AppKey 经 `/api/v1/agents/{code}/execute` 完成执行，目录可按能力检索路由到该 Agent |
| P2 | 模型/工具网关增强 + 策略引擎雏形 + 操作审计 | model_route_policy、tool_registry(MCP)+agent_tool_grant、响应缓存、agent_version.config 下发生效、audit_log | P1 | Agent 配置模型偏好后 model_call.alias 命中偏好链；未授权工具被网关 403 |
| P3 | 自研编排引擎 | workflow 三表、WorkflowEngineService、skill-orchestrator topic、LLM_PLANNER、HITL 节点 | P2 | 含 SKILL→CONDITION→AGENT 分支的 DAG 发布为 Agent 版本并端到端跑通，节点事件在执行详情可见 |
| P4 | 资源调度 + 记忆状态 | execution.priority、agent_quota、熔断器、agent_session/memory/checkpoint、contextRef 协议 | P3 | 杀掉编排任务后可从 checkpoint 断点续跑，会话记忆跨任务保留 |
| P5 | 治理安全补全 + 观测评估 + 交付层 | 脱敏/审核/策略泛化、评测三表+LLM-as-judge、agent 维度告警与看板、cron 触发、IM 交付、SSE、嵌入 SDK | P1~4 | 一次 Agent 调用从触发到产物交付全程可审计、可评测、可经飞书机器人与 cron 触发 |

## 11. Phase 1 实现清单（已交付）

- **DDL**：`schema-skill-platform.sql` V3.0_1 段（4 新表 + execution 加列 + agent:* 权限种子），`schema-local.sql`（H2 同步），`billing-service/schema-skill-platform-dev.sql`（execution 列镜像）
- **实体/Mapper**：Agent / AgentVersion / AgentCapability / AgentCapabilityRel + 4 Mapper（打分 JOIN 在 AgentCapabilityRelMapper）
- **服务**：AgentService（生命周期+能力字典）/ AgentDirectoryService（目录+路由）/ AgentExecuteService（受理前置）
- **ExecuteService**：submitForAgent + 绑定精确解析 + buildExecution 归因 + 幂等一致性校验 + retry 归因恢复
- **控制器**：AdminAgentController / AgentController
- **前端**：admin-console `/agents` 页（列表/登记/版本审核流转/SLA与成本标签/能力字典/路由测试/试运行）
- **测试**：AgentServiceTest / AgentExecuteServiceTest / AgentDirectoryServiceTest / ApiAuthIntegrationTest 增补

## 12. 风险与已定取舍

1. **双层「能力」概念易漂移**：`required_abilities`（资源能力）vs `agent_capability`（业务能力）——文档与 UI 已区分；required_abilities 更名留后续（涉及存量）。
2. **bind_skill_version=NULL 跟随默认版本是复现性漏洞**：默认版本切换会静默改变已发布 Agent 行为。P1 保留（运营便利）+ 登记表单强提示；**P2 收紧**：发布时固化或默认版本变更影响面检查（列出引用该 Skill 的已发布 Agent）。
3. **目录「公开」边界**：目录在 HMAC 之下仅对持 AppKey 业务方可见；真正的匿名市场门户留 P5（需匿名限流 + 字段裁剪脱敏）。
4. **幂等域跨入口共享**：`uk_key_client_req` 不分入口——已在受理侧做 agent_code 一致性校验（40001），业务方文档需说明幂等键建议带入口前缀。
5. **Agent 层无独立定价**：有意简化（计费真相在 Skill，冻结-结算链路无双真相）；差异化定价留 `config.pricingOverride` + freeze 链改造（P3+ 视需求）。
