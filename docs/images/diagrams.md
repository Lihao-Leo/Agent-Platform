# AgentGate 架构图（Mermaid 源文件）

> 渲染方式：GitHub / GitLab / VS Code（装 Mermaid 插件）直接渲染；
> 导出图片：`mmdc -i input.mmd -o output.png`（`npm i -g @mermaid-js/mermaid-cli`）。
>
> 旧版 JPG（architecture-overview.jpg / seq-*.jpg）为 v7.0 Skill 执行平台视角，
> **不包含 V3.0~V3.7 新增模块**，逐步用以下 Mermaid 图替代。

---

## 1. 整体架构总览

```mermaid
graph TB
    subgraph 管理后台["AgentGate 管理后台（React 18 + AntD 5）"]
        UI_HOME["总览"]
        UI_EXEC["执行监控"]
        UI_AGENT["Agent 管理"]
        UI_FLOW["画布编排"]
        UI_CHAT["会话记录"]
        UI_EVAL["评测中心"]
        UI_MCP["MCP 注册中心"]
        UI_SKILL["Skill 管理"]
        UI_QUOTA["配额管理"]
        UI_AUDIT["审计日志"]
        UI_MODEL["模型网关"]
        UI_CONSUM["消耗看板"]
    end

    subgraph GATEWAY["AgentGate Gateway（Java 17 · Spring Boot 3.2）"]
        subgraph AGENT_DIR["Agent 目录层"]
            AG_DIR["Agent 目录<br/>双运行时 · 能力标签 · SLA"]
            AG_ROUTE["能力路由<br/>打分 · 意图匹配"]
            AG_QUOTA["per-Agent 配额<br/>QPS · 日量"]
        end
        subgraph CANVAS["画布编排引擎"]
            WF_DAG["DAG 状态机<br/>意图路由 · 条件边 · * 兜底"]
            WF_LLM["LLM 节点<br/>system+user prompt"]
            WF_CODE["代码节点<br/>Aviator 表达式"]
            WF_TOOL["工具节点<br/>MCP 网关代理"]
            WF_CTX["共享上下文<br/>wf_context 流转"]
        end
        subgraph MCP_REG["MCP 注册中心"]
            MCP_DIR["Server 目录<br/>健康探测 · 工具聚合"]
            MCP_GRANT["per-Agent 授权<br/>agent_tool_grant"]
            MCP_PROXY["网关代理<br/>凭据不下发 · 审计"]
        end
        subgraph CHAT["对话服务"]
            CHAT_SESS["会话存储<br/>多轮上下文窗口"]
            CHAT_SSE["SSE 流式<br/>meta/delta/done + 心跳"]
        end
        subgraph EVAL["评测体系"]
            EVAL_DS["数据集/用例<br/>CONTAINS/REGEX/LLM-judge"]
            EVAL_RUN["批量并发运行<br/>错误隔离 · 超时兜底"]
            EVAL_GATE["发布门禁<br/>pass_rate >= min"]
        end
        subgraph GOV["治理面"]
            GOV_AUDIT["审计日志<br/>全量捕获 · 脱敏 · 异步批量"]
            GOV_CB["熔断器<br/>滑动窗口 → OPEN → HALF_OPEN"]
        end
        subgraph MODEL_GW["模型网关"]
            MG_ALIAS["alias 路由<br/>+ 回退链"]
        end
        subgraph NACOS_SYNC["Nacos AI Registry 同步"]
            NAS_SYNC["fire-and-forget<br/>Agent/Skill/MCP → Nacos"]
        end
    end

    subgraph BASE["受理五关（原有）"]
        B1["① HMAC 鉴权"]
        B2["② 限流（Key→租户→Agent 三层）"]
        B3["③ 计费冻结"]
        B4["④ MQ 调度"]
        B5["⑤ taskId"]
    end

    subgraph INFRA["基础设施"]
        MYSQL[("MySQL 8<br/>skill_platform")]
        REDIS[("Redis 7<br/>限流/配额/缓存")]
        MQ[("RocketMQ 5.3<br/>skill-execute/settle/callback")]
        OSS[("MinIO / S3<br/>Skill包/产物")]
        NACOS[("Nacos 3.x<br/>AI Registry + 实例发现")]
        MILVUS[("Milvus 2.4<br/>KB 向量（可选）")]
    end

    subgraph BILLING["billing-service（独立库）"]
        BILL["点数账户<br/>冻结→结算→退款→对账"]
    end

    subgraph WORKER["skill-worker（Python 3.12）"]
        WORK["K8s Job 沙箱执行<br/>SANDBOX 运行时"]
    end

    UI_HOME & UI_EXEC & UI_AGENT & UI_FLOW & UI_CHAT & UI_EVAL & UI_MCP & UI_AUDIT --> GATEWAY
    AGENT_DIR --> WF_DAG
    WF_DAG --> WF_LLM & WF_CODE & WF_TOOL
    WF_LLM --> MODEL_GW
    WF_TOOL --> MCP_PROXY
    EVAL_RUN --> AGENT_DIR
    GOV_CB --> WF_TOOL
    NACOS_SYNC --> NACOS
    GATEWAY --> MYSQL & REDIS & MQ & OSS
    GATEWAY --> BILLING
    GATEWAY --> NACOS
    WORKER --> MYSQL & MQ & OSS
```

---

## 2. Agent 双运行时执行链路

```mermaid
sequenceDiagram
    participant Caller as 调用方
    participant GW as AgentGate Gateway
    participant Chat as AgentChatService
    participant Exec as AgentExecuteService
    participant MCPC as McpHttpClient
    participant Nacos as Nacos
    participant MCP as MCP Server（业务）
    participant DB as MySQL

    Note over Caller,DB: === 对话路径（REMOTE_MCP · 同步/SSE） ===

    Caller->>GW: POST /agents/{code}/chat {message}
    GW->>GW: Agent 解析（REMOTE_MCP 检查）
    GW->>GW: 会话解析/创建（AppKey 隔离）
    GW->>DB: 历史窗口（最近 N 条）
    GW->>GW: Prompt 消毒（9 种注入模式）
    GW->>Nacos: selectInstances(serviceName)
    Nacos-->>GW: 健康实例（ip:port）
    GW->>MCP: initialize + tools/call {message, history, context}
    MCP-->>GW: {"content":[{"text":"回复"}]}
    GW->>DB: INSERT agent_session_message (USER + ASSISTANT)
    GW-->>Caller: {"sessionId","reply","messageCount"} 或 SSE delta*

    Note over Caller,DB: === 任务路径（SANDBOX · 异步五关） ===

    Caller->>GW: POST /agents/{code}/execute {instructions}
    GW->>GW: ① HMAC → ② 限流（Key→租户→Agent）→ ③ 冻结 → ④ MQ
    GW-->>Caller: {taskId, status: PENDING}
    GW->>GW: MQ → skill-worker → K8s Job 沙箱执行
    GW->>GW: 产物落 OSS → 结算 → 置终态 → 回调
```

---

## 3. 画布编排引擎执行流程

```mermaid
flowchart TD
    subgraph 触发
        A[POST /workflows/{code}/runs] --> B[创建 workflow_run RUNNING]
        B --> C[创建全部 node_run PENDING]
        C --> D[START 直接 SUCCEEDED]
    end

    subgraph 状态机推进["引擎 tick（每 3s）+ 同步推进"]
        D --> E{遍历 PENDING 节点}
        E -->|全部上游 SUCCEEDED<br/>且条件边命中| F[执行节点]
        E -->|上游 FAILED| G[SKIPPED<br/>失败传播]
        E -->|条件未命中| H[SKIPPED<br/>可增设 * 兜底]
        E -->|上游在途| I[等待]

        F --> J{节点类型}
        J -->|START/END| K[直接落终态]
        J -->|INTENT| L[模型网关分类<br/>输出 intent 标签]
        J -->|AGENT| M[受理 → K8s 沙箱<br/>或 REMOTE_MCP 直调]
        J -->|CODE| N[Aviator 表达式<br/>上游输出聚合变换]
        J -->|TOOL| O[MCP 网关代理<br/>注册中心工具调用]
    end

    subgraph 共享上下文
        K & L & M & N & O --> P[wf_context JSON<br/>节点输出合并流转]
    end

    subgraph 终态判定
        P --> Q{全部节点终态？}
        Q -->|END SUCCEEDED<br/>且无 FAILED| R[run SUCCEEDED]
        Q -->|END SUCCEEDED<br/>但有 FAILED| S[run PARTIAL]
        Q -->|END SKIPPED/FAILED| T[run FAILED]
    end
```

---

## 4. MCP 网关代理链路（授权 + 熔断 + 审计）

```mermaid
sequenceDiagram
    participant Agent as Agent/TOOL 节点
    participant GW as McpGatewayService
    participant Grant as agent_tool_grant
    participant CB as CircuitBreaker
    participant Reg as mcp_server/mcp_tool
    participant Nacos as Nacos
    participant MCP as MCP Server

    Agent->>GW: invoke(serverCode, toolName, args)
    GW->>Reg: mustGetEnabledTool(serverCode, toolName)
    Reg-->>GW: tool（校验启用态）

    alt requireAgentVersionId 非空
        GW->>Grant: assertAgentAllowed(agentVersionId, toolId)
        Grant-->>GW: 授权记录 / 403 未授权
    end

    GW->>CB: tryAcquire("mcp:" + serverCode)

    alt 熔断 OPEN
        CB-->>GW: false
        GW-->>Agent: 503 SERVICE_UNAVAILABLE
    else CLOSED/HALF_OPEN
        CB-->>GW: true
        GW->>Reg: resolveEndpoint(server)
        Reg-->>GW: endpoint（直连 或 Nacos 发现）
        GW->>GW: 凭据解密（AES）→ 注入请求头
        GW->>MCP: initialize → tools/call
        MCP-->>GW: {"result":{"content":[{"text":"..."}]}}
        GW->>CB: record(success=true)
        GW-->>Agent: McpResult(text, isError=false)
    end
```

---

## 5. 对话 SSE 流式协议

```mermaid
sequenceDiagram
    participant Client as 调用方
    participant GW as AgentGate Gateway
    participant San as PromptSanitizer
    participant DB as MySQL
    participant Nacos as Nacos
    participant MCP as MCP Server

    Client->>GW: POST /agents/{code}/chat?stream=true<br/>{message, sessionId?}
    GW-->>Client: Content-Type: text/event-stream

    loop 心跳（每 15s）
        GW-->>Client: : ping
    end

    GW->>GW: Agent 解析（REMOTE_MCP）
    GW->>GW: 会话创建/复用
    GW->>DB: INSERT message (USER, seq=1)
    GW->>San: sanitize(message)
    GW->>Nacos: 发现 MCP 实例
    GW->>MCP: tools/call {message, history, context}
    MCP-->>GW: {"content":[{"text":"回复"}]}
    GW->>DB: INSERT message (ASSISTANT, seq=2)
    GW->>DB: UPDATE session (message_count += 2)

    GW-->>Client: event: meta<br/>data: {"sessionId":"sess_..."}
    GW-->>Client: event: delta<br/>data: {"text":"查询完成：..."}
    GW-->>Client: event: done<br/>data: {"sessionId":"sess_...","latencyMs":1200}
```

---

## 6. 评测发布门禁流程

```mermaid
flowchart TD
    A[发起评测<br/>POST /evals/datasets/{code}/runs] --> B[创建 eval_run RUNNING<br/>+ 全部 case_result PENDING]
    B --> C[并发执行用例<br/>Semaphore 控并发]
    C --> D{按 scoring_type 评分}
    D -->|CONTAINS_ALL| E[命中比 × 100]
    D -->|CONTAINS_ANY| F[命中 → 100 / 否则 0]
    D -->|REGEX| G[匹配 → 100 / 否则 0]
    D -->|LLM_JUDGE| H[模型网关判分<br/>rubric + reference]
    E & F & G & H --> I[用例结果落库<br/>PASSED / FAILED / ERROR]
    I --> J[全部终态 → 聚合汇总]
    J --> K[pass_rate = passed / total - error]
    K --> L[run 终态<br/>SUCCEEDED / PARTIAL / FAILED]

    L --> M{Agent 发布<br/>setDefaultVersion 或 上架 PUBLIC}
    M --> N{gate_enabled 评测集？}
    N -->|是| O{最新 run<br/>pass_rate >= min_pass_rate？}
    O -->|是| P[放行发布]
    O -->|否| Q[拒绝发布<br/>返回违规评测集列表]
    N -->|否| P
```

---

## 7. Nacos AI Registry 集成

```mermaid
flowchart LR
    subgraph AgentGate
        AS[AgentService<br/>登记/上下架/删除]
        SS[SkillService<br/>上传]
        MRS[McpRegistryService<br/>登记/刷新/删除]
        NAS["NacosAiSyncService<br/>fire-and-forget"]
    end

    subgraph Nacos["Nacos 3.x Config Center"]
        CFG["namespace: AGENTGATE_AI<br/>group: AGENTGATE"]
        C1["agent:{tenant}:{code}"]
        C2["skill:{tenant}:{code}"]
        C3["mcp:{serverCode}"]
    end

    subgraph 消费方["其他微服务"]
        SUB["Config Listener<br/>订阅 AI 资产变更"]
    end

    AS -->|"syncAgent()"| NAS
    SS -->|"syncSkill()"| NAS
    MRS -->|"syncMcpServer()"| NAS
    NAS --> CFG
    CFG -.-> SUB
```

---

## 8. 需要更新的旧版 JPG 对照表

| 旧图 | 需更新内容 | 新图替代 |
|---|---|---|
| architecture-overview.jpg | 缺少：Agent 目录层 / 画布编排 / MCP 注册中心 / 对话服务 / 评测体系 / 治理面 / Nacos 集成 / 配额链三层 | 本文 §1 整体架构总览 |
| seq-execution.jpg | 缺少：Agent 归因（agent_code/version）/ REMOTE_MCP 远程调用路径 / per-Agent 配额检查 | 本文 §2 双运行时执行链路 |
| seq-skill-upload.jpg | 基本准确（Skill 上传流程未变），可选补 Nacos 同步步骤 | 保留原图 + 注释 |
| seq-billing.jpg | 基本准确（计费闭环未变） | 保留原图 |
| seq-payment.jpg | 基本准确（支付流程未变） | 保留原图 |
