> **Agent Platform 企业级智能体管理平台——技术方案**（v8.0 · 基于 v7.0 Skill 执行平台增量演进 · 与代码实现逐节对齐）
>
> **V3.2 更名注记**：平台品牌已由 SkillGate 更名为 **Agent Platform**（企业级智能体管理平台）；代码坐标（`com.skill.platform` 包名、`skill_*` 表名、Maven artifactId）保持不变，逐步迁移。
>
> **阅读指南**：本文档为 **V3.0~V3.7 增量技术方案**，覆盖智能体管理平台全部新增能力；原 Skill 执行平台的基础能力（沙箱执行 / 计费闭环 / 多租户限流 / 模型网关回退链 / 双通道结果获取）见 [`ARCHITECTURE.md`](ARCHITECTURE.md)（v7.0，不变）。两份文档互补，不互相替代。

# Agent Platform 企业级智能体管理平台\-技术方案

|项|内容|
|---|---|
|版本|v8\.0（V3\.0~V3\.7 全能力合版 · 190 后端测试 + 28 前端测试 + 5 套 E2E · 生产级）|
|日期|2026\-12\-07|
|核心模型|**Agent = 一等公民**（目录与治理实体，双运行时）；Skill = 执行资产（SANDBOX 绑定包 / REMOTE\_MCP 业务自持）；画布 = Agent Pipeline Composer（编 Agent 间的胶水，不是低代码 IDE）|
|平台定位|**AI Runtime & Governance**——Nacos 管资产注册发现，Agent Platform 管执行 / 治理 / 编排 / 观测 / 计费|
|品牌|Agent Platform（原 SkillGate；代码坐标 `com.skill.platform` / `skill_*` 表名逐步迁移）|

## 1\. 项目背景

平台从「Skill 统一接入与执行平台」演进为「企业级智能体管理平台」。核心变化：

1. **Agent 成为一等公民**——双运行时（SANDBOX / REMOTE\_MCP）覆盖轻量 AI 技能与复杂业务 Agent
2. **画布编排**——多 Agent 流水线（意图路由 / LLM 胶水 / 代码变换 / MCP 工具直调），不是 Dify 复刻
3. **MCP 注册中心**——业务级 MCP 工具目录 / per\-Agent 授权 / 网关代理
4. **对话会话**——会话态 Agent API（多轮上下文 + SSE 流式）
5. **评测体系**——数据集 / 回归 / LLM\-as\-judge / 发布门禁
6. **治理纵深**——审计日志 / 熔断器 / 三层配额链
7. **Nacos AI Registry 集成**——Nacos 管资产注册发现，Agent Platform 管执行治理

## 2\. 设计原则

原有八条原则（§2，ARCHITECTURE.md）全部保留，新增以下七条：

9. **Agent = 目录实体，Skill = 执行资产**：Agent 是治理一等公民（能力标签 / SLA / 配额 / 授权），执行体绑定 Skill 包（SANDBOX）或远程 MCP 服务（REMOTE\_MCP）

10. **双运行时**：SANDBOX 适合无状态 AI 技能；REMOTE\_MCP 适合复杂业务 Agent（需要调 ERP / 内部 API / 多轮会话）；画布上混排无差别

11. **画布 = Agent Pipeline Composer**：编排的是 Agent 和工具之间的胶水（意图路由 / LLM 调用 / 代码变换），不是 Dify 的全能 Workflow Builder——复杂 AI 逻辑封装在 Agent 内部

12. **MCP 统一代理**：Agent 不直连 MCP Server，经平台代理（授权拦截 / 审计 / 凭据不下发）；Nacos 管实例发现，平台管业务注册与治理

13. **会话态与任务态并存**：execute（异步任务）与 chat（同步流式对话）并存，覆盖不同场景；会话存储 / 多轮上下文 / SSE 管道平台统一提供

14. **评测驱动发布**：Agent 版本发布前须通过绑定评测集的回归测试（gate\_enabled），未达标拒绝发布

15. **Nacos 管注册，Agent Platform 管运行**：Nacos AI Registry 存资产元数据（Skill / Agent / Prompt / MCP），Agent Platform 消费这些资产并执行 / 治理 / 观测——互补不竞争

## 3\. 系统分层架构

> 服务与基础设施沿用 v7\.0（§3，ARCHITECTURE.md）：skill\-gateway（Java 17 / Spring Boot 3\.2）· billing\-service（独立库）· skill\-worker（Python 3\.12）· recharge\-service · MySQL / Redis / RocketMQ / MinIO / Milvus。新增 Nacos（AI Registry，可选部署）。

```
[整体架构图](images/architecture-v3.svg)

┌─────────────────── Agent Platform 管理后台（React 18 + AntD 5）───────────────────┐
│  总览 · 执行监控 · Agent 管理 · 画布编排 · 会话记录 · 评测中心                │
│  MCP 注册中心 · Skill 管理 · 模型网关 · 消耗看板 · 审计日志 · 系统配置         │
└──────────────────────────────┬─────────────────────────────────────────────┘
                               │ JWT (管理面) / HMAC (业务面)
┌──────────────────────────────▼─────────────────────────────────────────────┐
│                    Agent Platform Gateway（Java 17 · Spring Boot 3.2）            │
│                                                                            │
│  ┌─ Agent 目录层 ──────────────────────────────────────────────────────┐   │
│  │  双运行时（SANDBOX / REMOTE_MCP）· 能力标签 · SLA · 成本标签          │   │
│  │  意图路由（能力匹配打分）· per-Agent 配额（QPS/日量）                  │   │
│  └─────────────────────────────────────────────────────────────────────┘   │
│  ┌─ 画布编排引擎 ──────────────────────────────────────────────────────┐   │
│  │  DAG 状态机 · 意图路由 · LLM/代码/工具/Agent 节点 · 共享上下文流转     │   │
│  │  条件边自动路由（* 兜底）· 引擎 tick 推进（条件更新防双消费）           │   │
│  └─────────────────────────────────────────────────────────────────────┘   │
│  ┌─ MCP 注册中心 ──────────────────────────────────────────────────────┐   │
│  │  Server 目录 · tools/list 聚合 · per-Agent 授权 · 网关代理（凭据不下发）│   │
│  └─────────────────────────────────────────────────────────────────────┘   │
│  ┌─ 对话服务 ──────────────────────────────────────────────────────────┐   │
│  │  会话存储 · 多轮上下文窗口 · SSE 流式（meta/delta/done）· 心跳        │   │
│  └─────────────────────────────────────────────────────────────────────┘   │
│  ┌─ 评测体系 ──────────────────────────────────────────────────────────┐   │
│  │  数据集/用例 · 四种评分（CONTAINS/REGEX/LLM-judge）· 批量并发运行     │   │
│  │  发布门禁（gate_enabled）· 通过率/平均分/P95 报告                     │   │
│  └─────────────────────────────────────────────────────────────────────┘   │
│  ┌─ 治理面 ────────────────────────────────────────────────────────────┐   │
│  │  审计日志（拦截器全量捕获/脱敏/异步批量落库）· 熔断器（滑动窗口）      │   │
│  │  per-Agent 配额（QPS/日量，引擎系统 Key 豁免）                        │   │
│  └─────────────────────────────────────────────────────────────────────┘   │
│  ┌─ 模型网关（原有）────────────────────────────────────────────────────┐   │
│  │  alias 路由 + 回退链 · OpenAI 兼容 · 流式透传                        │   │
│  └─────────────────────────────────────────────────────────────────────┘   │
│  ┌─ Nacos AI Registry 同步 ────────────────────────────────────────────┐   │
│  │  Agent/Skill/MCP 元数据 → Nacos Config Center（fire-and-forget）     │   │
│  └─────────────────────────────────────────────────────────────────────┘   │
│                                                                            │
│  受理五关（原有）：HMAC 鉴权 → 限流 → 冻结 → MQ → taskId                    │
│  配额链三层：Key → 租户 → Agent（引擎系统 Key 豁免）                         │
└──────────────────────────────┬─────────────────────────────────────────────┘
                               │
         ┌─────────────────────┼─────────────────────┐
         ▼                     ▼                     ▼
┌──────────────┐  ┌──────────────────┐  ┌──────────────────────────┐
│ billing      │  │ skill-worker     │  │ Nacos AI Registry        │
│ (计费闭环)   │  │ (沙箱执行编排)    │  │ (AI 资产注册发现)          │
└──────────────┘  └──────────────────┘  └──────────────────────────┘
```

## 4\. 核心模块设计

### 4\.1 Agent 目录层（V3\.0，双运行时）

#### 4\.1\.1 数据模型

| 表 | 说明 | 关键字段 |
|---|---|---|
| `agent` | 目录实体（治理一等公民） | tenant\_id + agent\_code (uk)，visibility，sla\_config JSON，cost\_tag JSON，status，default\_version |
| `agent\_version` | 版本（运行体绑定） | agent\_id + version (uk)，runtime\_type (SANDBOX / REMOTE\_MCP)，bind\_skill\_tenant / code / version，config JSON |
| `agent\_capability` | 能力标签字典 | capability\_code (uk)，capability\_name，group\_name，enabled |
| `agent\_capability\_rel` | 版本\-能力关联 | agent\_version\_id + capability\_code (uk)，weight（路由打分权重） |
| `agent\_quota` | per\-Agent 配额 | agent\_code (uk)，qps，daily\_limit，enabled |

#### 4\.1\.2 双运行时分派

```
Agent 版本发布 → runtime_type 决定执行路径：

SANDBOX：受理五关（HMAC→限流→冻结→MQ→taskId）→ K8s Job 沙箱执行
         绑定 Skill 包（skill_code + version），执行产物落 OSS

REMOTE_MCP：受理（同步创建 RUNNING execution）→ Nacos 发现实例
            → MCP Streamable HTTP（initialize → tools/call）
            → 异步回调回填 execution 终态 → 产物落 OSS
```

**运行时分派点**：`AgentExecuteService.execute()` 按 `ctx.runtimeType()` 路由；画布引擎 `submitAgent()` 同样按 runtimeType 分派。

**业务侧接入：Harness SDK（`agentgate-sdk`，随业务仓库交付）**——业务 Agent 只写工具函数，SDK 统一承载 MCP 协议层、Nacos 注册与信任边界：
- `McpServer`：JSON-RPC 2.0 / Streamable HTTP（协议 2025-06-18，无状态模式）的 initialize / tools/list / tools/call / ping 全协议处理，`@server.tool` 声明工具（入参 `{instructions, context}`，出参 text）；同步 handler 走线程池不阻塞事件循环
- `NacosRegistrar`：自注册 `mcp-agent-{agentCode}`（group DEFAULT_GROUP）+ 心跳保活——Nacos 3.x 走 v3 admin API（serverIdentity 身份头，心跳=周期重注册幂等刷新存活），1.x/2.x 回退 v1 OpenAPI + beat；注册失败仅告警不阻断业务启动
- `PlatformAuth`（V3.8 信任边界）：校验平台调用身份头 `X-Platform-Token`（共享密钥，常量时间比较）——防绕过平台治理（授权/配额/审计）直连 Agent；未配置密钥 = 本地开发模式放行
- `TelemetryReporter`（V3.8 运行侧遥测）：工具级调用记录（工具/耗时/成败/错误）内存有界队列批量回传 `/api/v1/telemetry/agent-io` → `agent_io_log`；有界队列满丢最旧，上报失败仅计数——遥测永不阻塞业务
- 平台侧对应配置：`skill-platform.remote-agent.nacos.server-addr`（默认空=仅 endpointOverride 直连）；`skill-platform.remote-agent.internal-token`（默认空=开放模式；配置后平台调用自动带身份头 + 遥测接收启用）；REMOTE\_MCP 版本 config 只填 serviceName 即可按服务名发现

**边界原则**：治理的**执行权**留在平台（授权 403 / 三层配额 / 发布门禁 / 沙箱隔离——被治理者不能自证清白，收进 SDK 只会变成"建议"）；SDK 收的是治理的**信任边界与证据链**（是不是平台来的调用、Agent 内部发生了什么）。SANDBOX 运行时属平台执行基建，SDK 服务的是 REMOTE\_MCP 运行时。

**托管部署（V3.8）——REMOTE_MCP 升级为 K8s 沙箱级隔离**：业务自持 Agent 由平台「运营代管」进 K8s——代码归属业务方，隔离与治理标准归平台：
- 登记：`agent_version.config.deployment.managed=true` + `image`（必填）；强制走 Nacos serviceName 发现（endpointOverride 被登记校验拒绝）；服务名缺省按 `mcp-agent-{agentCode}` 约定自动补全
- 清单：`GET /api/v1/admin/agents/{tenant}/{code}/versions/{v}/deployment-manifest`（agent:read，查看动作自动入审计）生成完整 K8s 清单——专用命名空间（PodSecurity enforce=restricted）+ Deployment（runAsNonRoot / readOnlyRootFilesystem / 禁提权 / drop ALL / seccomp RuntimeDefault / limits=requests / /health 探针）+ NetworkPolicy（入站仅平台网关命名空间，出站 DNS/Nacos/声明式 egressCidrs 白名单）+ ResourceQuota 资源硬顶
- 密钥安全：共享密钥永不出现在清单明文——Secret 占位符由运维注入，平台密钥只存 K8s Secret
- 与 SANDBOX 的加固标准完全一致（see skill-worker adapters/k8s.py）——两条运行时，一套隔离标准

**关键语义**：
- **绑定精确解析**：按 `(bind_skill_tenant, bind_skill_code)` 直查，不走 caller 两级回退——防 caller 租户同名 Skill 劫持
- **配置契约**：`agent_version.config` JSON 按运行时解释——SANDBOX 存模型偏好 / 工具授权 / historyWindow；REMOTE\_MCP 存 serviceName / tool / endpointOverride / timeoutMs
- **版本删除**：仅待审核 / 废弃版本可删，已发布 / 默认版本拒绝

#### 4\.1\.3 能力路由（按技能匹配打分）

`selectMatchCandidates` JOIN 查询：候选集 = 租户可见（PUBLIC + 本租户）∧ status=1 ∧ 默认版本已发布；score = Σ(命中能力 × weight)；keyword 对 name / code / description LIKE 加权；同分按 id 倒序。

#### 4\.1\.4 Prompt 注入防御

`PromptSanitizer` 组件：LLM / INTENT / chat 三条链路的用户输入统一消毒——检测 9 种注入模式（指令覆盖 / 角色劫持 / 分隔符注入 / 编码绕过），命中替换为 `[已过滤]` 标记（降低误杀率，不整体拒绝）。

### 4\.2 画布编排引擎（V3\.1 / V3\.7）

#### 4\.2\.1 数据模型

| 表 | 说明 | 关键字段 |
|---|---|---|
| `workflow_definition` | DAG 定义 | workflow\_code (uk)，graph JSON DSL，status，revision |
| `workflow_run` | 运行记录 | run\_id (uk)，graph\_snapshot，wf\_context（共享上下文流转），status |
| `workflow_node_run` | 节点运行 | run\_id + node\_key (uk)，node\_type，task\_id，output，status |

#### 4\.2\.2 图 DSL

```json
{
  "nodes": [
    {"key":"start","type":"START","name":"开始"},
    {"key":"route","type":"INTENT","name":"意图识别",
     "config":{"alias":"llm-text","intents":[
       {"label":"订单查询","description":"查订单/物流"},
       {"label":"退款处理","description":"退款/售后"}]}},
    {"key":"order","type":"AGENT","name":"订单助手",
     "config":{"agentCode":"order-agent",
               "instructionsTemplate":"查询：{{classify.intent}}"}},
    {"key":"tool","type":"TOOL","name":"查库存",
     "config":{"serverCode":"erp-mcp","toolName":"query_inventory"}},
    {"key":"fmt","type":"CODE","name":"格式化",
     "config":{"expression":"agent_1.text"}},
    {"key":"llm","type":"LLM","name":"摘要",
     "config":{"systemPrompt":"你是摘要助手","userPrompt":"总结: {{order}}"}},
    {"key":"end","type":"END","name":"结束"}
  ],
  "edges": [
    {"from":"start","to":"route"},
    {"from":"route","to":"order","condition":{"intent":"订单查询"}},
    {"from":"route","to":"tool"},
    {"from":"tool","to":"fmt"},
    {"from":"fmt","to":"llm"},
    {"from":"llm","to":"end"}
  ]
}
```

#### 4\.2\.3 节点类型

| 类型 | 执行位置 | 延迟 | 说明 |
|---|---|---|---|
| START / END | 引擎内（直接落终态） | 0 | 流程起止标记 |
| AGENT | SANDBOX=K8s Job / REMOTE\_MCP=远程 MCP 调用 | 秒~分钟 | 复杂 AI 逻辑，产物落 OSS |
| INTENT | 引擎内直调模型网关 | 毫秒 | 内置意图分类（9 种注入模式消毒），输出 `{"intent":"label"}` |
| TOOL | 引擎内直调 MCP 网关代理 | 毫秒~秒 | 直调注册中心 MCP 工具，输出透传 |
| CODE | 引擎内 Aviator 表达式求值 | 毫秒 | 安全表达式（非任意代码），上游输出聚合变换 |

#### 4\.2\.4 状态机与并发不变量

```
节点状态迁移：PENDING → RUNNING → SUCCEEDED / FAILED / SKIPPED
全条件更新（WHERE status = 期望值），tick 与同步推进可并发，先到者胜

就绪判定：
  FAILED 上游 → BLOCKED（失败传播）
  SKIPPED 上游 → 不参与（跳过级联）
  条件边命中 → ACTIVE；未命中 → INACTIVE（可增设 * 兜底）
  全部就绪 + 至少一条 ACTIVE → READY（执行）
  全部就绪 + 零 ACTIVE → BLOCKED（提示 * 兜底）

* 通配语义：intent == "unknown"（未命中任何候选）时激活
```

#### 4\.2\.5 共享上下文

每次节点终态后，`syncContext()` 将全部节点输出合并写入 `workflow_run.wf_context` JSON。下游节点模板 `{{nodeKey}}` 引用上游输出摘要；CODE 节点 expression 可引用 `nodeKey.field` 精确取值。

#### 4\.2\.6 多实例安全

引擎 tick 可多实例并发运行——节点状态迁移全为条件更新（WHERE status=期望值），先到者胜后到者返回 false，天然互斥。无需分布式锁。

#### 4\.2\.7 发布门禁

`gate_enabled` 评测集绑定目标 Agent——`setDefaultVersion` / 上架 PUBLIC 前校验「该版本最新 run 通过率 ≥ min\_pass\_rate」，未达标拒绝发布并返回违规评测集列表。`EvalGateChecker`（仅依赖 mappers，无 AgentService 依赖——避免循环）。

### 4\.3 MCP 注册中心（V3\.3）

#### 4\.3\.1 两层模型

```
Nacos（技术注册中心）: 管实例发现（ip:port、心跳、健康检查）
平台（业务注册中心）:  管业务语义（谁 / 什么能力 / 授权 / 审计 / 计费）
```

#### 4\.3\.2 数据模型

| 表 | 说明 |
|---|---|
| `mcp_server` | Server 目录：server\_code (uk)，endpoint\_override / nacos\_service\_name（二选一），auth\_type + auth\_credential\_cipher（AES），tags，status，health\_status |
| `mcp_tool` | 工具聚合缓存：server\_id + tool\_name (uk)，description，input\_schema，enabled |
| `agent\_tool\_grant` | per\-Agent 授权：agent\_version\_id + tool\_id (uk)，scope（预留） |

#### 4\.3\.3 调用链路

```
Agent/画布 TOOL 节点 → 平台代理（McpGatewayService）
  → 授权校验（agent_tool_grant，未授权 403）
  → 熔断检查（ServiceCircuitBreakers，OPEN fail-fast 503）
  → 端点解析（endpointOverride 直连 或 Nacos 发现）
  → 凭据注入（AES 解密 auth_type 对应头）
  → MCP Streamable HTTP（initialize → tools/call）
  → 熔断记录（成功/失败）
  → 结果透传
```

#### 4\.3\.4 凭据安全

凭据 AES 加密存 `auth_credential_cipher`；调用时解密注入请求头；**凭据永不下发沙箱包或前端**。

### 4\.4 对话会话与流式（V3\.4）

#### 4\.4\.1 数据模型

| 表 | 说明 |
|---|---|
| `agent_session` | 会话：session\_id (uk)，agent\_code，app\_key\_id（隔离边界），title，status，message\_count |
| `agent_session_message` | 消息：session\_id + seq (uk)，role（USER / ASSISTANT），content，meta |

#### 4\.4\.2 调用链路

```
POST /api/v1/agents/{code}/chat  (HMAC + JSON 或 SSE)
  → Agent 解析（REMOTE_MCP 强制，SANDBOX 明确拒绝）
  → 会话解析/创建（AppKey 隔离，跨 Key 40401）
  → 历史窗口注入（最近 N 条，config.historyWindow 可调 1~50）
  → Prompt 消毒（9 种注入模式）
  → MCP tools/call（入参 {"message", "history", "context"}）
  → 消息落库（USER + ASSISTANT 对）
  → SSE 事件推送（meta → delta* → done / error）
```

#### 4\.4\.3 流式协议

```
event: meta   data: {"sessionId":"sess_...","agentCode":"...","messageSeq":1}
event: delta  data: {"text":"查询完成：..."}
event: delta  data: {"text":"库存 42 件"}
event: done   data: {"sessionId":"sess_...","latencyMs":1200}

心跳：每 15s 发 comment 行（:ping）防 Nginx/ALB 空闲超时
```

#### 4\.4\.4 会话限额与隔离

- 每 AppKey 最多 50 个 ACTIVE 会话（超出报 40001）
- 跨 AppKey 查询 → 40401（不泄露存在性）
- 归档会话不可续聊

### 4\.5 评测体系（V3\.5）

#### 4\.5\.1 数据模型

| 表 | 说明 |
|---|---|
| `eval_dataset` | 评测集：target\_agent\_code，judge\_alias，pass\_threshold，gate\_enabled，min\_pass\_rate |
| `eval_case` | 用例：input，expected JSON，scoring\_type，enabled |
| `eval_run` | 运行：concurrency，timeout\_ms，total / passed / failed / error\_count，pass\_rate，avg\_score，p95\_latency |
| `eval_case_result` | 用例结果：score，actual\_output，judge\_detail JSON，latency\_ms，error\_message |

#### 4\.5\.2 评分器

| 类型 | 逻辑 | 得分 |
|---|---|---|
| CONTAINS\_ALL | 全部关键词命中 | 命中比 × 100 |
| CONTAINS\_ANY | 任一关键词命中 | 命中 → 100 / 否则 0 |
| REGEX | 正则匹配 | 匹配 → 100 / 否则 0 |
| LLM\_JUDGE | 模型网关判分（rubric + reference + input + output → JSON {"score","reason"}） | 判分模型返回 0\-100 |

#### 4\.5\.3 运行语义

- 并发受控（Semaphore，1~8 可配）
- 单用例超时 + 总预算超时兜底
- ERROR 不入通过率分母（超时 / 异常单独统计）
- 同数据集互斥（RUNNING 拒绝触发）
- PARTIAL 终态（部分通过）

#### 4\.5\.4 发布门禁

`gate_enabled` 评测集绑目标 Agent——`setDefaultVersion` / 上架 PUBLIC 前校验。`EvalGateChecker`（仅依赖 mappers，无循环依赖）。

### 4\.6 治理纵深（V3\.6）

#### 4\.6\.1 审计日志

| 设计决策 | 实现 |
|---|---|
| 捕获范围 | `/api/v1/admin/**` 的 POST/PUT/DELETE/PATCH + 全部失败请求（DENIED / ERROR） |
| 注册顺序 | 审计拦截器注册在认证**之前**（DENIED 请求不漏审计） |
| 参数脱敏 | password / secret / credential / token / apikey 字段名（忽略大小写）→ `***` |
| 落库方式 | **异步批量**：有界队列 10000 + 单消费线程 ≤100 条/批 + 队列满丢弃最旧（丢弃计数可观测） |
| 防篡改 | 无更新 / 删除端点，仅查询 |
| 资源类型提取 | 路径 `/api/v1/admin/{domain}/{resourceId}...` → domain 大写为 resource\_type |

#### 4\.6\.2 熔断器

| 参数 | 默认 | 说明 |
|---|---|---|
| window\-size | 10 | 滑动窗口大小 |
| min\-calls | 5 | 最少调用数（窗口不满不熔断） |
| failure\-rate | 50% | 失败率阈值 |
| open\-ms | 15000 | 打开持续时间 |
| half\-open\-probes | 3 | 半开探测成功数（达到后合闸） |

接入点：RemoteAgentInvoker（远程 Agent）+ McpGatewayService（MCP 工具）。连接类异常（超时 / 拒连）计失败；业务 4xx 语义异常不计失败。

#### 4\.6\.3 per\-Agent 配额

配额链三层：Key → 租户 → **Agent**。计数经 KvStore 原子 incr（Redis INCR / InMemory AtomicLong），固定窗口（QPS 2s TTL / 日量 25h TTL）。引擎系统 Key（sys\_config `workflow.system-appkey`）自动豁免。

## 5\. 数据库表设计（V3\.0~V3\.7 新增）

| 表 | 用途 | 关键约束 |
|---|---|---|
| `agent` | Agent 目录实体 | uk(tenant\_id, agent\_code) |
| `agent\_version` | Agent 版本（绑定运行体） | uk(agent\_id, version)；runtime\_type SANDBOX / REMOTE\_MCP |
| `agent\_capability` | 能力标签字典 | uk(capability\_code) |
| `agent\_capability\_rel` | 版本\-能力关联 | uk(agent\_version\_id, capability\_code) |
| `agent\_quota` | per\-Agent 配额 | uk(agent\_code) |
| `workflow\_definition` | 编排 DAG 定义 | uk(workflow\_code) |
| `workflow\_run` | 编排运行 | uk(run\_id)；wf\_context 共享上下文 |
| `workflow\_node\_run` | 编排节点运行 | uk(run\_id, node\_key) |
| `mcp\_server` | MCP Server 注册目录 | uk(server\_code) |
| `mcp\_tool` | MCP 工具聚合缓存 | uk(server\_id, tool\_name) |
| `agent\_tool\_grant` | per\-Agent 工具授权 | uk(agent\_version\_id, tool\_id) |
| `agent\_session` | 对话会话 | uk(session\_id) |
| `agent\_session\_message` | 会话消息 | uk(session\_id, seq) |
| `eval\_dataset` | 评测集 | uk(dataset\_code) |
| `eval\_case` | 评测用例 | uk(dataset\_id, name) |
| `eval\_run` | 评测运行 | uk(run\_id) |
| `eval\_case\_result` | 用例结果 | uk(run\_id, case\_id) |
| `audit\_log` | 审计日志 | 仅查询，无删除端点 |
| `execution` 加列 | agent\_code / agent\_version / agent\_id（归因快照） | nullable，不影响 worker |

## 6\. API 规格（V3\.0~V3\.7 新增端点）

### 管理面（Admin JWT + @RequirePermission）

| 端点 | 权限 | 说明 |
|---|---|---|
| `GET/POST/PUT/DELETE /api/v1/admin/agents/**` | agent:\* | Agent 目录 CRUD + 审核 + 上下架 + SLA / 成本标签 + 配额 + 能力字典 |
| `GET/POST/PUT/DELETE /api/v1/admin/workflows/**` | workflow:\* | 编排定义 CRUD + 发布 + 触发运行 + 取消 + 运行历史 |
| `GET/POST/PUT/DELETE /api/v1/admin/mcp-servers/**` | mcp:\* | MCP Server CRUD + 健康探测 + 工具聚合 + per\-Agent 授权 |
| `GET/POST/PUT/DELETE /api/v1/admin/evals/**` | eval:\* | 评测集/用例 CRUD + 运行触发/取消 + 报告查询 |
| `GET /api/v1/admin/audit-logs` | audit:read | 审计日志查询（只读） |
| `GET /api/v1/admin/circuit-breakers` | metrics:read | 熔断器快照 |
| `GET /api/v1/admin/agents/sessions` | agent:read | 会话观测 |
| `PUT /api/v1/admin/agents/quotas/{code}` | agent:publish | per\-Agent 配额 upsert |

### 开放面（AppKey HMAC）

| 端点 | 说明 |
|---|---|
| `GET /api/v1/agents` | 目录检索（capability / keyword 过滤） |
| `GET /api/v1/agents/{code}` | 目录详情 |
| `POST /api/v1/agents/match` | 能力路由打分 |
| `POST /api/v1/agents/{code}/execute` | Agent 受理执行（五关全复用） |
| `POST /api/v1/agents/{code}/chat` | 对话（同步 JSON 或 SSE 流式） |
| `GET /api/v1/agents/{code}/chat/sessions` | 调用方会话列表 |
| `GET /api/v1/agents/{code}/invocation-spec` | 调用说明导出 |

### 内部端点（X\-Internal\-Token）

| 端点 | 说明 |
|---|---|
| `POST /api/internal/mcp/tools/call` | MCP 工具代理调用（凭据不下发沙箱） |
| `POST /internal/execution-events` | 执行事件上报（原有） |

## 7\. 生产部署

### 7\.1 中间件依赖

| 中间件 | 版本 | 用途 | 必需 |
|---|---|---|---|
| MySQL 8 | 8\.0+ | 全部业务表 | ✅ |
| Redis 7 | 7\.0+ | 限流 / 配额 / 熔断计数 / 缓存 | ✅（prod） |
| RocketMQ 5\.3 | 5\.x | SANDBOX 执行消息 | ✅（prod） |
| MinIO / S3 | — | Skill 包 / 产物存储 | ✅ |
| Nacos 3\.x | 3\.0+ | AI Registry（Skill / Agent / MCP 元数据 + 实例发现） | 可选 |
| Milvus 2\.4 | 2\.4+ | KB 向量检索 | 可选 |

### 7\.2 配置项（新增）

| 配置 | 默认 | 说明 |
|---|---|---|
| `skill-platform.nacos-ai.enabled` | false | Nacos AI Registry 同步开关 |
| `skill-platform.nacos-ai.server-addr` | — | Nacos 地址 |
| `skill-platform.circuit-breaker.window-size` | 10 | 熔断滑动窗口 |
| `skill-platform.circuit-breaker.failure-rate` | 50 | 失败率阈值 % |
| `skill-platform.workflow.tick-ms` | 3000 | 引擎推进间隔 |
| `skill-platform.workflow.system-appkey` | sk\-workflow\-system | 引擎系统 AppKey |
| `skill-platform.chat.history-window` | 10 | 对话历史窗口 |
| `skill-platform.chat.timeout-ms` | 120000 | 对话 MCP 超时 |

### 7\.3 测试覆盖

| 层 | 测试数 | 覆盖 |
|---|---|---|
| gateway 单测 | **190** | 全部 12 个模块（Agent / 画布 / 远程 / MCP / 对话 / 评测 / 治理 / 配额 / 熔断 / 审计 / 计费 / 模型网关） |
| 前端 vitest | **28** | 全部 7 个页面组件冒烟 |
| E2E | **5 套 / 74 步** | 画布(24) + 远程(11) + MCP(15) + 对话(11) + 治理(13) |

## 8\. 已知限制与演进项

| 项 | 现状 | 演进 |
|---|---|---|
| Prompt 注入 | PromptSanitizer 消毒（9 种模式） | 可升级为模型侧检测 |
| 远程 Agent 成本 | 不计费（FREE 语义） | config.pricingOverride + freeze 链改造 |
| 节点大输出 | 截断 4000 字符 | 完整输出落 OSS |
| 画布撤销/重做 | 未实现 | React Flow useHistory |
| 会话长期记忆 | 会话内多轮（agent\_session\_message） | 向量记忆 + KB 检索节点 |
| 引擎 HA | 进程内 tick（条件更新互斥） | 多实例部署已安全（条件更新天然互斥），无需额外锁 |
| SANDBOX 评测 | 本地 Noop MQ 下超时 → ERROR | 生产 MQ 下正常 |
| H2 兼容 | DATE() / day 保留字 / 大写键 | 全部修复并加回归测试 |
| Java 27 mock | Mockito 只能 mock 接口 | 抽薄接口（IntentModelClient 先例） |
| Nacos AI Registry | Config API 同步（fire-and-forget） | nacos-client 3.x AI API 原生对接 |
