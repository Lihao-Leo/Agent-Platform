# Agent Platform — 企业级智能体管理平台

**AI Runtime & Governance**：Agent 目录（双运行时）· 画布编排 · MCP 注册中心 · 对话会话 · 评测体系 · 治理纵深 · 模型网关 · 计费闭环 · 可观测

> **Agent = 治理一等公民（双运行时）**，Skill = 执行资产（SANDBOX 绑定包 / REMOTE_MCP 业务自持）——目录层与执行管线解耦，复杂 Agent 留在业务服务自持，平台只管目录 / 路由 / 治理 / 观测。与 Nacos AI Registry 互补不竞争（Nacos 管资产注册发现，Agent Platform 管执行治理）。
>
> 技术方案：[`docs/ARCHITECTURE-AGENTGATE.md`](docs/ARCHITECTURE-AGENTGATE.md)（v8.0）· 架构图：[`docs/images/diagrams.md`](docs/images/diagrams.md)（Mermaid）

![Agent Platform 整体架构（V3.0–V3.7）](docs/images/architecture-v3.svg)

## 核心特性

- **Agent 目录层（双运行时）**：SANDBOX（平台沙箱跑 Skill 包）/ REMOTE_MCP（业务服务自持 + Nacos 注册发现 + MCP 协议调用）；能力标签路由（打分匹配）；SLA / 成本标签 / 发布门禁
- **画布编排引擎**：React Flow 可视化 DAG + dagre 自动布局；7 种节点（Agent / 意图识别 / MCP 工具 / LLM 调用 / 代码 / START / END）；条件边自动路由（* 兜底）；共享上下文 wf_context 流转；试运行实时点亮节点状态；AI 生成编排
- **MCP 注册中心**：MCP Server 业务级目录（健康探测 / tools/list 聚合 / 凭据 AES 加密）；per-Agent 工具授权（未授权 403）；网关代理（凭据永不下发沙箱）
- **对话会话**：会话态 Agent API（REMOTE_MCP 运行时）；多轮上下文窗口注入；SSE 流式（meta/delta/done + 心跳）；Prompt 注入防御（9 种模式消毒）
- **评测体系**：评测集 / 用例 / 批量并发运行（错误隔离 / 超时兜底）；四种评分器（CONTAINS / REGEX / LLM-as-judge）；**发布门禁**（版本发布前回归达标，未达标拒绝上架）
- **治理纵深**：管理面**审计日志**（全量变更捕获 / 机密脱敏 / 异步批量落库 / 只读防篡改）；**依赖熔断器**（滑动窗口 → OPEN → HALF_OPEN，fail-fast 503）；**三层配额链**（Key → 租户 → Agent）
- **计费前置**：预校验 → 冻结 → 按实际结算 → 失败即退，点数账户对账兜底闭环
- **全链路可观测**：任务节点事件 100% 落库，时间线 / CI-CD 式流程图 / 监控大屏纯 MySQL 渲染，零部署组件（OTel 内置默认关）
- **模型能力平台管**：内置 OpenAI 兼容模型网关（alias 路由 + 回退链），密钥永不下发到 Skill 包
- **双运行时沙箱隔离**：每任务独立 K8s Job（非 root / 只读根文件系统 / 出口受控），支持 CODE（`main.py`）与 AGENT（`SKILL.md`）两种包类型

## 页面预览

| **总览（运行健康 + 消耗总览）** | **执行监控（Skill / Agent 双列）** |
|---|---|
| ![总览](docs/images/screenshots/admin-overview.png) | ![执行监控](docs/images/screenshots/admin-executions.png) |
| **Agent 管理（双运行时 + 能力标签 + 配额）** | **画布编排（DAG + 意图路由 + 试运行点亮）** |
| ![Agent 管理](docs/images/screenshots/admin-agents.png) | ![画布编排](docs/images/screenshots/admin-flows.png) |
| **会话记录（多轮对话气泡）** | **评测中心（统计卡 + 用例 + 门禁）** |
| ![会话记录](docs/images/screenshots/admin-chat-sessions.png) | ![评测中心](docs/images/screenshots/admin-evals.png) |
| **MCP 注册中心（健康 / 工具聚合 / 授权）** | **消耗看板（预算 / 对账）** |
| ![MCP 注册中心](docs/images/screenshots/admin-mcp.png) | ![消耗看板](docs/images/screenshots/admin-consumption.png) |
| **审计日志（全量变更 / 脱敏）** | **Skill 管理（版本审核 / 回滚 / 监控）** |
| ![审计日志](docs/images/screenshots/admin-audit.png) | ![Skill 管理](docs/images/screenshots/admin-skills.png) |
| **AppKey 与账户（三层配额链）** | **监控大屏（/wall 恒深色）** |
| ![AppKey](docs/images/screenshots/admin-appkeys.png) | ![监控大屏](docs/images/screenshots/admin-wall.png) |

## 功能矩阵

| 模块 | 能力 |
|---|---|
| **总览（首页）** | 运行健康 KPI（队列 / 成功率 / P99 / 告警）+ 消耗总览 KPI（30 天点数 / tokens / 调用 / 失败成本）+ 日消耗趋势 + Skill 排行 + 快捷入口 |
| **Agent 管理（V3.0/V3.2/V3.8）** | Agent 登记 / 版本登记（双运行时：**沙箱 Skill 包** 或 **远程 MCP 服务**——业务自持 + Nacos 注册发现，平台管目录/路由/观测）/ **托管部署**（V3.8：业务自持 Agent 平台代管进 K8s——沙箱级加固清单一键生成：专用命名空间 + PodSecurity restricted + NetworkPolicy 默认拒绝 + ResourceQuota）/ 审核发布流转 / 秒级回滚 / 上下架 / SLA 与成本标签 / 能力字典 / 路由打分测试 / 试运行 |
| **画布编排（V3.1/V3.7）** | React Flow 可视化 DAG 画布（dagre 自动布局/自定义节点卡片/拖拽面板）· 7 种节点：START/END/**Agent**/**意图识别**/MCP 工具/**LLM 调用**/**代码**(Aviator) · 条件边自动路由（* 兜底）· 试运行实时点亮节点状态 · AI 生成编排 |
| **MCP 注册中心（V3.3）** | MCP Server 业务级注册目录（端点/Nacos/凭据 AES/标签/健康探测）· tools/list 工具聚合缓存 · 画布 TOOL 节点直调 MCP 工具 · per-Agent 工具授权（未授权 403）· 内部代理端点（凭据永不下发包）|
| **对话会话（V3.4）** | 对话型 Agent API（REMOTE_MCP 运行时）· 多轮上下文窗口注入 · SSE 流式（meta/delta/done）· 会话存储与审计留存（AppKey 隔离）· 管理台会话观测与试聊 |
| **评测中心（V3.5）** | 评测集/用例管理（CONTAINS/REGEX/LLM-as-judge 四种评分）· 批量并发运行（错误隔离/超时兜底）· 通过率/平均分/P95 报告 · **发布门禁**（版本发布前回归达标，未达标拒绝上架）|
| **治理纵深（V3.6）** | 管理面**审计日志**（全量变更捕获/机密脱敏/异步批量落库/查询页面）· **依赖熔断器**（滑动窗口失败率→OPEN→HALF_OPEN，fail-fast 503）· **per-Agent 配额**（QPS/日量，配额链第三层，引擎豁免）|
| **执行监控** | 任务筛选定位（状态 / Skill / Agent / 租户 / 仅看失败 / 排序）· 详情抽屉（时间线 / CI-CD 流程图 / 模型调用明细 / 产物预览）· 强制终止 / 重试 / 回调死信台 |
| **Skill 管理** | 上传校验（CODE/AGENT 自动识别）· 版本审核（通过 / 驳回留痕）· 秒级回滚 · 上/下架二次确认 · 单 Skill 监控 Tab · 试运行 |
| **消耗看板** | Token 与费用聚合（按 Skill / 模型 / 租户 / 按日）· 失败成本 · 任务对照（成本 vs 定价收入）· 月度预算与阈值告警 |
| **告警中心 + 问题工单** | 阈值规则热生效 · 告警认领 · 一键转工单（归因 → 修复 → 验证 → 关单） |
| **日志查询** | FREE 分发埋点（skill_io_log）+ 任务事件链（execution_event）跨运行检索 |
| **AppKey 与账户** | 签发 / 轮换 / 入账 · **Key 级 + 租户汇总双层限流配额**（QPS / 并发 / 日量，实时生效） |
| **模型与能力** | alias 路由 + 回退链 · 供应商目录下拉 · 连通性测试 · 费率（驱动消耗看板成本折算） |
| **知识库 / 系统配置** | KB 文档入库 · 全局配额 · 飞书告警通道 · Nacos AI 同步配置 |

## 架构总览

![Agent Platform 整体架构（V3.0–V3.7）](docs/images/architecture-v3.svg)

> 详细 Mermaid 架构图（执行链路 / 画布流程 / MCP 代理 / SSE 协议 / 评测门禁 / Nacos 集成）见 [`docs/images/diagrams.md`](docs/images/diagrams.md)。
>
> 完整技术方案见 [`docs/ARCHITECTURE-AGENTGATE.md`](docs/ARCHITECTURE-AGENTGATE.md)（v8.0）· 原 Skill 执行平台技术方案见 [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md)（v7.0，基础能力不变）。

### 核心机制速览

| 机制 | 说明 |
|---|---|
| 受理五关 | ① AppKey HMAC 鉴权 → ② Redis 限流/配额（Key→租户→Agent 三层）→ ③ 计费预校验+冻结 → ④ 调度入 MQ → ⑤ 返回 taskId |
| 幂等 | `clientRequestId` 幂等命中先于冻结；并发同键败者立即释放 hold；MQ 发送失败当场回滚 |
| 顺序不变量 | 先落产物 → 再结算（同步 RPC，失败 MQ 兜底）→ 最后置终态——无「完成但无结果」竞态 |
| 看门狗 | PENDING 超 5min 重投 / 超 30min 置失败退款；RUNNING 超时收殓；Job missing 连续 2 周期防抖后条件回滚重投 |
| 取消 | PENDING 直接 CANCELLED + 退款；RUNNING 置 CANCELLING 由 worker 杀 Job 收殓 |
| 双运行时 | SANDBOX=沙箱执行 Skill 包；REMOTE_MCP=Nacos 发现业务服务 + MCP 协议调用，异步回调回填终态 |
| 画布编排 | DAG 状态机条件更新互斥（多实例安全）；意图分类自动路由（* 兜底）；共享上下文 wf_context 流转 |
| MCP 统一代理 | Agent 不直连 MCP Server，经平台代理（授权 403 / 熔断 503 / 审计 / 凭据不下发） |
| 多租户 | OSS 前缀逻辑隔离 + 预签名（凭据不出平台）；MySQL 行级 tenant_id；Milvus collection 物理隔离 |
| 执行链路观测 | 全任务节点事件落库 `execution_event`（受理五关→沙箱→结算→回调），后管时间线 / CI-CD 式流程图 / 监控大屏纯 MySQL 渲染；OTel 内置默认关，零部署组件 |
| 运行中治理 | 管理台强制终止（Redis 加速标志立即杀沙箱，按已发生用量结算 / 余款退还）；飞书群告警（长跑 / 失败 / token 超限），配置在后管热生效 |
| 审计 | 管理面拦截器全量捕获（POST/PUT/DELETE + 失败），机密脱敏，异步批量落库，只读防篡改 |
| 熔断器 | 滑动窗口失败率 → OPEN → HALF_OPEN；接入远程 Agent + MCP 工具调用，fail-fast 503 |
| 配额链三层 | Key（HMAC 绑定）→ 租户（Redis 计数）→ Agent（agent_quota 表 + KvStore 原子 incr）；引擎系统 Key 自动豁免 |

## 模块

| 模块 | 技术栈 | 职责 |
|---|---|---|
| [ai-gateway](ai-gateway/) | Java 17 / Spring Boot 3.2 | 统一接入网关：HMAC 鉴权、三层限流（Key/租户/Agent）、计费预校验与冻结、调度入 MQ、Agent 目录（双运行时）、画布编排引擎、MCP 注册中心与代理、对话会话（SSE）、评测体系、审计日志、熔断器、模型网关 |
| [billing-service](billing-service/) | Java / Spring Boot | 点数账户（key 即账户）、冻结 / 结算 / 退款、不可变流水、FROZEN 超 24h 对账兜底；独立部署独立库 |
| [skill-worker](skill-worker/) | Python 3.12 | 消费 `skill-execute`，每任务编排为一个加固 K8s Job 沙箱；先落产物 → 再结算 → 最后置终态；看门狗故障自愈；回调 HMAC 签名 + 1/5/15min 退避重试 |
| [recharge-service](recharge-service/) | Java / Spring Boot | 充值平台：订单状态机、支付渠道抽象（微信 Native / 支付宝骨架 / Mock）、C 端用户体系；独立部署独立库 |
| [frontend/admin-console](frontend/admin-console/) | React 18 + AntD 5 + React Flow + Playwright | 管理后台：总览 / 执行监控 / Agent 管理 / 画布编排 / 会话记录 / 评测中心 / MCP 注册中心 / Skill 管理 / 消耗看板 / 告警+工单 / 日志 / 审计 / 模型 / KB / 系统配置 / 用户 |
| [frontend/user-portal](frontend/user-portal/) | React 18 + AntD 5 | 用户中心：充值、APIKey 管理、流水、任务查询 |

## 快速开始

```bash
# 0) 准备基础设施（MySQL 8 / Redis / RocketMQ / MinIO，或用 docker-compose 自建）
#    可选：Nacos 3.x（AI Registry 同步）· Milvus（KB 向量检索）
# 1) 配置环境变量：各服务的密钥一律经环境变量注入，仓库不保留真实凭证
# 2) 初始化数据库：各服务 src/main/resources/db/ 下 schema-*.sql
# 3) 启动后端（dev profile，默认端口 gateway 8888 / billing 8081）
cd ai-gateway       && mvn spring-boot:run -Dspring-boot.run.profiles=dev
cd billing-service  && mvn spring-boot:run -Dspring-boot.run.profiles=dev
cd recharge-service && mvn spring-boot:run -Dspring-boot.run.profiles=dev
cd skill-worker     && python -m skill_worker.scheduler.main
# 4) 前端
cd frontend/admin-console && npm i && npm run dev
cd frontend/user-portal   && npm i && npm run dev
```

> **可观测性（默认零额外组件）**：管理后台的执行链路时间线与任务流程图数据落 MySQL（`execution_event`），开箱即用。OpenTelemetry 埋点内置但默认关闭。KB 向量检索同理：`--profile kb` 启动 Milvus。Nacos AI 同理：`NACOS_AI_ENABLED=true` 启用同步。

## 目录结构

```
Agent Platform/
├── ai-gateway/           # 统一接入网关（Java 17 · Spring Boot 3.2）
├── billing-service/      # 计费服务（Java，独立部署独立库）
├── skill-worker/         # 沙箱执行编排（Python 3.12）
├── recharge-service/     # 充值平台（Java，独立库）
├── frontend/
│   ├── admin-console/    # 管理后台（React 18 + AntD 5 + React Flow）
│   └── user-portal/      # 用户中心（React 18 + AntD 5）
├── docs/
│   ├── ARCHITECTURE.md                    # v7.0 Skill 执行平台技术方案
│   ├── ARCHITECTURE-AGENTGATE.md          # v8.0 智能体管理平台技术方案（增量）
│   ├── ARCHITECTURE-AGENT-PLATFORM.md     # 路线图决策记录
│   └── images/
│       ├── architecture-v3.svg            # V3.0-V3.7 整体架构图
│       ├── diagrams.md                    # 8 张 Mermaid 架构图
│       └── screenshots/                   # 管理后台截图
└── templates/
    └── agent-skill-bridge/  # SKILL.md 型技能零改造接入的标准桥
```

## 安全说明

- 所有密钥（对象存储、数据库、支付渠道、签名密钥）一律经环境变量注入，仓库仅保留 `change-me` 占位符与 `.env.example` 模板
- 请勿将真实凭证提交进仓库；建议启用 secret scanning（GitHub 自带 push protection / gitleaks）
- 如果历史版本曾泄露过密钥，请**立即在云厂商控制台轮换**，仅从代码中删除是不够的
- **本地 pre-commit 安全网**（推荐开启）：拦截疑似云凭证明文（腾讯云 SecretId / 内部桶名）入库

  ```bash
  git config core.hooksPath .githooks   # 激活仓库钩子（已知泄露密钥黑名单 .githooks/deny-local.txt 本地维护，不入库）
  ```

## License

本项目基于 [Apache License 2.0](LICENSE) 开源。
