import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import {
  ReactFlow, ReactFlowProvider, Background, Controls, MiniMap, addEdge,
  useNodesState, useEdgesState, useReactFlow, Handle, Position,
} from '@xyflow/react'
import type { Connection, Edge as RFEdge, Node as RFNode, NodeProps } from '@xyflow/react'
import '@xyflow/react/dist/style.css'
import dagre from '@dagrejs/dagre'
import {
  Alert, App as AntdApp, Button, Card, Col, Descriptions, Drawer, Empty, Form, Input,
  InputNumber, Modal, Row, Select, Space, Table, Tag, Tooltip, Typography,
} from 'antd'
import {
  ApiOutlined, BranchesOutlined, CloseOutlined, CopyOutlined, DeleteOutlined,
  HistoryOutlined, LayoutOutlined, LoadingOutlined, PlayCircleOutlined, PlusOutlined,
  RobotOutlined, SaveOutlined, SendOutlined, ThunderboltOutlined,
} from '@ant-design/icons'
import { gatewayApi } from '../api/gateway'
import type {
  WorkflowGraph, WorkflowRunView, WorkflowSummary, AgentSummary,
  McpServerRow, McpToolRow,
} from '../api/gateway'
import { hasPerm, useAuthStore } from '../stores/auth'

type NodeKind = 'START' | 'END' | 'AGENT' | 'INTENT' | 'TOOL' | 'LLM' | 'CODE'

interface GraphNodeData extends Record<string, unknown> {
  kind: NodeKind
  name: string
  config: WorkflowGraph['nodes'][number]['config']
  runStatus?: string
  /** 自定义节点渲染辅助（不参与序列化） */
  onDelete?: (nodeKey: string) => void
  nodeKeyOf?: string
}

type FlowNode = RFNode<GraphNodeData>

// ---- 视觉常量 ----
const KIND_META: Record<NodeKind, { color: string; bg: string; label: string }> = {
  START: { color: '#12b76a', bg: '#ecfdf3', label: '开始' },
  END: { color: '#f04438', bg: '#fef3f2', label: '结束' },
  AGENT: { color: '#2b7fff', bg: '#eff4ff', label: 'Agent' },
  INTENT: { color: '#7a5af8', bg: '#f4f3ff', label: '意图识别' },
  TOOL: { color: '#f79009', bg: '#fffaeb', label: 'MCP 工具' },
  LLM: { color: '#12b76a', bg: '#ecfdf3', label: 'LLM 调用' },
  CODE: { color: '#6941c6', bg: '#f9f5ff', label: '代码' },
}

const RUN_STATUS: Record<string, { color: string; text: string; icon?: React.ReactNode }> = {
  PENDING: { color: '#98a2b3', text: '等待' },
  RUNNING: { color: '#2b7fff', text: '运行中', icon: <LoadingOutlined spin /> },
  SUCCEEDED: { color: '#12b76a', text: '成功' },
  FAILED: { color: '#f04438', text: '失败' },
  SKIPPED: { color: '#98a2b3', text: '跳过' },
}

const handleStyle = (color: string) => ({
  width: 9, height: 9, background: '#fff', border: `2px solid ${color}`,
})

/** 图标芯片（Dify 节点左侧的彩色圆角图标） */
function IconChip({ color, bg, icon }: { color: string; bg: string; icon: React.ReactNode }) {
  return (
    <span style={{
      width: 26, height: 26, borderRadius: 8, background: bg, color,
      display: 'inline-flex', alignItems: 'center', justifyContent: 'center',
      fontSize: 14, flex: 'none',
    }}>{icon}</span>
  )
}

/** 运行状态徽标 */
function StatusBadge({ status }: { status?: string }) {
  if (!status) return null
  const meta = RUN_STATUS[status] ?? { color: '#98a2b3', text: status }
  return (
    <span style={{
      fontSize: 11, color: meta.color, display: 'inline-flex', alignItems: 'center',
      gap: 3, marginLeft: 'auto', flex: 'none',
    }}>
      {meta.icon} {meta.text}
    </span>
  )
}

function cardStyle(kind: NodeKind, selected: boolean, runStatus?: string) {
  const base = KIND_META[kind]
  const runColor = runStatus ? RUN_STATUS[runStatus]?.color : undefined
  return {
    background: '#fff',
    border: `1.5px solid ${selected ? base.color : (runColor ?? '#e4e7ec')}`,
    borderRadius: 12,
    boxShadow: selected ? `0 0 0 3px ${base.color}22` : '0 1px 3px rgba(16,24,40,.08)',
    padding: 0,
    width: 220,
  } as React.CSSProperties
}

// ---- 自定义节点 ----

function HeaderRow({ kind, name, runStatus }: { kind: NodeKind; name: string; runStatus?: string }) {
  const meta = KIND_META[kind]
  const icon = kind === 'AGENT' ? <RobotOutlined />
    : kind === 'INTENT' ? <BranchesOutlined />
    : kind === 'TOOL' ? <ApiOutlined /> : <SendOutlined />
  return (
    <div style={{ display: 'flex', alignItems: 'center', gap: 8, padding: '10px 12px' }}>
      <IconChip color={meta.color} bg={meta.bg} icon={icon} />
      <div style={{ minWidth: 0 }}>
        <div style={{ fontWeight: 600, fontSize: 13, lineHeight: '18px' }}>{name}</div>
        <div style={{ fontSize: 11, color: '#667085' }}>{meta.label}</div>
      </div>
      <StatusBadge status={runStatus} />
    </div>
  )
}

function StartNode({ data, selected }: NodeProps<FlowNode>) {
  const d = data as GraphNodeData
  return (
    <div style={{ ...cardStyle('START', selected, d.runStatus), width: 150 }}>
      <Handle type="source" position={Position.Right} id="out" style={handleStyle(KIND_META.START.color)} />
      <HeaderRow kind="START" name={d.name} runStatus={d.runStatus} />
    </div>
  )
}

function EndNode({ data, selected }: NodeProps<FlowNode>) {
  const d = data as GraphNodeData
  return (
    <div style={{ ...cardStyle('END', selected, d.runStatus), width: 150 }}>
      <Handle type="target" position={Position.Left} id="in" style={handleStyle(KIND_META.END.color)} />
      <HeaderRow kind="END" name={d.name} runStatus={d.runStatus} />
    </div>
  )
}

function AgentNode({ data, selected }: NodeProps<FlowNode>) {
  const d = data as GraphNodeData
  const cfg = d.config
  return (
    <div style={cardStyle('AGENT', selected, d.runStatus)}>
      <Handle type="target" position={Position.Left} id="in" style={handleStyle(KIND_META.AGENT.color)} />
      <HeaderRow kind="AGENT" name={d.name} runStatus={d.runStatus} />
      <div style={{
        borderTop: '1px solid #f2f4f7', padding: '8px 12px', fontSize: 11,
        color: '#475467', display: 'flex', alignItems: 'center', gap: 6,
      }}>
        <RobotOutlined style={{ color: KIND_META.AGENT.color }} />
        <span style={{
          overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap',
        }}>{cfg?.agentCode ?? '未绑定 Agent（双击配置）'}</span>
      </div>
      {d.onDelete && (
        <CloseOutlined
          onClick={(e) => { e.stopPropagation(); d.onDelete?.(d.nodeKeyOf ?? '') }}
          style={{
            position: 'absolute', top: -8, right: -8, width: 18, height: 18, borderRadius: '50%',
            background: '#fff', border: '1px solid #e4e7ec', color: '#98a2b3', fontSize: 10,
            display: 'none', alignItems: 'center', justifyContent: 'center',
          }}
          className="flow-node-delete"
        />
      )}
      <Handle type="source" position={Position.Right} id="out" style={handleStyle(KIND_META.AGENT.color)} />
    </div>
  )
}

/** 意图识别节点（Dify 分类器形态）：每个候选意图一个独立出口把手，路由直接可视 */
function IntentNode({ data, selected }: NodeProps<FlowNode>) {
  const d = data as GraphNodeData
  const intents = d.config?.intents ?? []
  const rowH = 26
  return (
    <div style={{ ...cardStyle('INTENT', selected, d.runStatus), width: 240 }}>
      <Handle type="target" position={Position.Left} id="in" style={handleStyle(KIND_META.INTENT.color)} />
      <HeaderRow kind="INTENT" name={d.name} runStatus={d.runStatus} />
      <div style={{ borderTop: '1px solid #f2f4f7', padding: '6px 0' }}>
        {intents.length === 0 && (
          <div style={{ padding: '4px 12px', fontSize: 11, color: '#98a2b3' }}>
            未配置候选意图（双击配置）
          </div>
        )}
        {intents.map((intent) => (
          <div key={intent.label}
            style={{
              position: 'relative', height: rowH, display: 'flex',
              alignItems: 'center', padding: '0 12px', fontSize: 12, color: '#344054',
            }}>
            <span style={{
              width: 6, height: 6, borderRadius: '50%', background: KIND_META.INTENT.color,
              marginRight: 8, flex: 'none',
            }} />
            <span style={{
              overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap', minWidth: 0,
            }}>{intent.label}</span>
            <Handle
              type="source" position={Position.Right} id={intent.label}
              style={{
                ...handleStyle(KIND_META.INTENT.color),
                top: '50%', transform: 'translateY(-50%)', right: -5,
              }}
            />
          </div>
        ))}
        <div style={{
          position: 'relative', height: rowH, display: 'flex', alignItems: 'center',
          padding: '0 12px', fontSize: 12, color: '#98a2b3',
          borderTop: intents.length ? '1px dashed #f2f4f7' : undefined,
        }}>
          <span style={{ marginRight: 8 }}>＊</span>
          <span>兜底（未命中候选）</span>
          <Handle
            type="source" position={Position.Right} id="*"
            style={{
              ...handleStyle('#d0d5dd'), borderStyle: 'dashed',
              top: '50%', transform: 'translateY(-50%)', right: -5,
            }}
          />
        </div>
      </div>
    </div>
  )
}


function ToolNode({ data, selected }: NodeProps<FlowNode>) {
  const d = data as GraphNodeData
  const cfg = d.config
  return (
    <div style={cardStyle('TOOL', selected, d.runStatus)}>
      <Handle type="target" position={Position.Left} id="in" style={handleStyle(KIND_META.TOOL.color)} />
      <HeaderRow kind="TOOL" name={d.name} runStatus={d.runStatus} />
      <div style={{
        borderTop: '1px solid #f2f4f7', padding: '8px 12px', fontSize: 11,
        color: '#475467', display: 'flex', alignItems: 'center', gap: 6,
      }}>
        <ApiOutlined style={{ color: KIND_META.TOOL.color }} />
        <span style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
          {cfg?.serverCode ? `${cfg.serverCode} / ${cfg.toolName ?? ''}` : '未绑定 MCP 工具（双击配置）'}
        </span>
      </div>
      {d.onDelete && (
        <CloseOutlined
          onClick={(e) => { e.stopPropagation(); d.onDelete?.(d.nodeKeyOf ?? '') }}
          className="flow-node-delete"
          style={{
            position: 'absolute', top: -8, right: -8, width: 18, height: 18, borderRadius: '50%',
            background: '#fff', border: '1px solid #e4e7ec', color: '#98a2b3', fontSize: 10,
            alignItems: 'center', justifyContent: 'center',
          }}
        />
      )}
      <Handle type="source" position={Position.Right} id="out" style={handleStyle(KIND_META.TOOL.color)} />
    </div>
  )
}


function LlmNode({ data, selected }: NodeProps<FlowNode>) {
  const d = data as GraphNodeData
  const cfg = d.config
  return (
    <div style={cardStyle('LLM', selected, d.runStatus)}>
      <Handle type="target" position={Position.Left} id="in" style={handleStyle(KIND_META.LLM.color)} />
      <HeaderRow kind="LLM" name={d.name} runStatus={d.runStatus} />
      <div style={{
        borderTop: '1px solid #f2f4f7', padding: '8px 12px', fontSize: 11, color: '#475467',
      }}>
        <div>模型：{cfg?.alias ?? 'llm-text（默认）'}</div>
        {cfg?.userPrompt && (
          <div style={{
            marginTop: 4, color: '#667085', overflow: 'hidden', textOverflow: 'ellipsis',
            whiteSpace: 'nowrap',
          }}>
            {cfg.userPrompt.slice(0, 50)}
          </div>
        )}
      </div>
      {d.onDelete && (
        <CloseOutlined onClick={(e) => { e.stopPropagation(); d.onDelete?.(d.nodeKeyOf ?? '') }}
          className="flow-node-delete" style={{
            position: 'absolute', top: -8, right: -8, width: 18, height: 18, borderRadius: '50%',
            background: '#fff', border: '1px solid #e4e7ec', color: '#98a2b3', fontSize: 10,
            alignItems: 'center', justifyContent: 'center',
          }} />
      )}
      <Handle type="source" position={Position.Right} id="out" style={handleStyle(KIND_META.LLM.color)} />
    </div>
  )
}

function CodeNode({ data, selected }: NodeProps<FlowNode>) {
  const d = data as GraphNodeData
  return (
    <div style={cardStyle('CODE', selected, d.runStatus)}>
      <Handle type="target" position={Position.Left} id="in" style={handleStyle(KIND_META.CODE.color)} />
      <HeaderRow kind="CODE" name={d.name} runStatus={d.runStatus} />
      <div style={{
        borderTop: '1px solid #f2f4f7', padding: '8px 12px', fontSize: 11, color: '#475467',
        fontFamily: 'monospace',
      }}>
        <span style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap', display: 'block' }}>
          {d.config?.expression ? d.config.expression.slice(0, 60) : '未配置表达式（双击配置）'}
        </span>
      </div>
      {d.onDelete && (
        <CloseOutlined onClick={(e) => { e.stopPropagation(); d.onDelete?.(d.nodeKeyOf ?? '') }}
          className="flow-node-delete" style={{
            position: 'absolute', top: -8, right: -8, width: 18, height: 18, borderRadius: '50%',
            background: '#fff', border: '1px solid #e4e7ec', color: '#98a2b3', fontSize: 10,
            alignItems: 'center', justifyContent: 'center',
          }} />
      )}
      <Handle type="source" position={Position.Right} id="out" style={handleStyle(KIND_META.CODE.color)} />
    </div>
  )
}

const nodeTypes = {
  start: StartNode,
  end: EndNode,
  agent: AgentNode,
  intent: IntentNode,
  tool: ToolNode,
  llm: LlmNode,
  code: CodeNode,
}

const rfTypeOf = (kind: NodeKind) => kind.toLowerCase() // START→start ...

// ---- 图 DSL ↔ React Flow 互转 ----

function nodeHeight(kind: NodeKind, config?: WorkflowGraph['nodes'][number]['config']) {
  if (kind === 'INTENT') {
    return 48 + (config?.intents?.length ?? 0) * 26 + 36
  }
  return kind === 'AGENT' ? 72 : 48
}

function toRf(graph: WorkflowGraph, onDelete?: (key: string) => void):
  { nodes: FlowNode[]; edges: RFEdge[] } {
  const nodes: FlowNode[] = graph.nodes.map((n, i) => ({
    id: n.key,
    type: rfTypeOf(n.type as NodeKind),
    position: { x: n.x ?? 80 + (i % 4) * 260, y: n.y ?? 60 + Math.floor(i / 4) * 150 },
    data: {
      kind: n.type as NodeKind,
      name: n.name || n.key,
      config: n.config ?? null,
      onDelete,
      nodeKeyOf: n.key,
    } as GraphNodeData & { nodeKeyOf: string },
  }))
  const edges: RFEdge[] = graph.edges.map((e, i) => {
    const fromNode = graph.nodes.find((n) => n.key === e.from)
    const conditional = !!e.condition?.intent
    return {
      id: `e-${e.from}-${e.to}-${i}`,
      source: e.from,
      target: e.to,
      sourceHandle: conditional ? e.condition!.intent : undefined,
      type: 'default',
      style: { stroke: conditional ? '#c3b5fd' : '#d0d5dd', strokeWidth: 1.5 },
      label: conditional ? e.condition!.intent : undefined,
      labelStyle: { fontSize: 10, fill: '#7a5af8', fontWeight: 600 },
      labelBgStyle: { fill: '#f4f3ff', fillOpacity: 0.9 },
      labelBgPadding: [4, 2],
      labelBgBorderRadius: 4,
      data: { conditionIntent: e.condition?.intent },
    }
  })
  return { nodes, edges }
}

function fromRf(nodes: FlowNode[], edges: RFEdge[]): WorkflowGraph {
  const kinds = new Map(nodes.map((n) => [n.id, n.data.kind] as const))
  return {
    nodes: nodes.map((n) => ({
      key: n.id,
      type: n.data.kind,
      name: n.data.name,
      x: Math.round(n.position.x),
      y: Math.round(n.position.y),
      config: n.data.config ?? undefined,
    })),
    edges: edges.map((e) => {
      const sourceKind = kinds.get(e.source)
      if (sourceKind === 'INTENT') {
        const intent = e.sourceHandle
          ?? (e.data as { conditionIntent?: string } | undefined)?.conditionIntent
        return {
          from: e.source,
          to: e.target,
          condition: intent ? { intent } : undefined,
        }
      }
      return { from: e.source, to: e.target, condition: undefined }
    }),
  }
}

/** dagre 自动布局 */
function autoLayout(nodes: FlowNode[], edges: RFEdge[], graph: WorkflowGraph): FlowNode[] {
  const g = new dagre.graphlib.Graph()
  g.setDefaultEdgeLabel(() => ({}))
  g.setGraph({ rankdir: 'LR', nodesep: 44, ranksep: 100 })
  nodes.forEach((n) => {
    const cfg = graph.nodes.find((gn) => gn.key === n.id)?.config
    g.setNode(n.id, { width: n.data.kind === 'INTENT' ? 240 : 220, height: nodeHeight(n.data.kind, cfg) })
  })
  edges.forEach((e) => g.setEdge(e.source, e.target))
  dagre.layout(g)
  return nodes.map((n) => {
    const pos = g.node(n.id)
    const cfg = graph.nodes.find((gn) => gn.key === n.id)?.config
    return { ...n, position: { x: (pos?.x ?? 0) - 110, y: (pos?.y ?? 0) - nodeHeight(n.data.kind, cfg) / 2 } }
  })
}

// ---- 画布主体（需在 Provider 内以使用 useReactFlow）----

function CanvasInner(props: {
  current: WorkflowSummary | null
  dirty: boolean
  canManage: boolean
  canRun: boolean
  run: WorkflowRunView | null
  runActive: boolean
  nodes: FlowNode[]
  edges: RFEdge[]
  onNodesChange: (changes: unknown[]) => void
  onEdgesChange: (changes: unknown[]) => void
  onConnect: (c: Connection) => void
  setDirty: (v: boolean) => void
  onNodeOpen: (node: FlowNode) => void
  onDropBlock: (kind: 'AGENT' | 'INTENT' | 'TOOL' | 'LLM' | 'CODE', position: { x: number; y: number }) => void
  onAutoLayout: () => void
  onSave: () => void
  onPublish: () => void
  onRun: () => void
  onCancelRun: () => void
  onAiGenerate: () => void
  onHistory: () => void
}) {
  const { screenToFlowPosition } = useReactFlow()
  const [dragOver, setDragOver] = useState(false)

  // 运行态边样式：源节点状态着色 + 在途动画
  const styledEdges = useMemo(() => {
    const statusByKey = new Map(props.run?.nodes.map((n) => [n.nodeKey, n.status] as const) ?? [])
    if (statusByKey.size === 0) return props.edges
    return props.edges.map((e) => {
      const sourceStatus = statusByKey.get(e.source)
      const stroke = sourceStatus === 'SUCCEEDED' ? '#12b76a'
        : sourceStatus === 'FAILED' ? '#f04438'
        : sourceStatus === 'RUNNING' ? '#2b7fff' : e.style?.stroke
      const conditional = !!(e.data as { conditionIntent?: string } | undefined)?.conditionIntent
      const inactive = sourceStatus === 'SUCCEEDED' && conditional === true
        && statusByKey.get(e.target) === 'SKIPPED'
      return {
        ...e,
        animated: sourceStatus === 'RUNNING',
        style: { ...e.style, stroke: inactive ? '#e4e7ec' : stroke, strokeWidth: 1.5,
          strokeDasharray: inactive ? '4 3' : undefined },
      }
    })
  }, [props.edges, props.run])

  return (
    <div
      style={{ height: 640, border: '1px solid var(--ant-color-border)', borderRadius: 10, position: 'relative', overflow: 'hidden' }}
      onDragOver={(e) => { e.preventDefault(); setDragOver(true) }}
      onDragLeave={() => setDragOver(false)}
      onDrop={(e) => {
        e.preventDefault()
        setDragOver(false)
        const kind = e.dataTransfer.getData('application/x-flow-block') as 'AGENT' | 'INTENT' | 'TOOL' | 'LLM' | 'CODE'
        if (!['AGENT', 'INTENT', 'TOOL', 'LLM', 'CODE'].includes(kind)) return
        const position = screenToFlowPosition({ x: e.clientX, y: e.clientY })
        props.onDropBlock(kind, position)
      }}
    >
      <ReactFlow
        nodeTypes={nodeTypes}
        nodes={props.nodes}
        edges={styledEdges}
        onNodesChange={(changes) => { props.onNodesChange(changes as never); props.setDirty(true) }}
        onEdgesChange={(changes) => { props.onEdgesChange(changes as never); props.setDirty(true) }}
        onConnect={props.onConnect}
        onNodeDoubleClick={(_, node) => props.onNodeOpen(node as FlowNode)}
        fitView
        proOptions={{ hideAttribution: true }}
        deleteKeyCode={['Backspace', 'Delete']}
        defaultEdgeOptions={{ type: 'default', style: { stroke: '#d0d5dd', strokeWidth: 1.5 } }}
        connectionLineStyle={{ stroke: '#2b7fff', strokeWidth: 2 }}
        className={dragOver ? 'flow-canvas-dragover' : ''}
      >
        <Background gap={18} size={1.4} color='#e9ecf1' />
        <Controls showInteractive={false} position="bottom-left" />
        <MiniMap pannable zoomable position="bottom-right"
          style={{ width: 140, height: 90, borderRadius: 8 }} />
      </ReactFlow>

      {/* 悬浮顶栏 */}
      <div style={{
        position: 'absolute', top: 10, left: 10, right: 10, zIndex: 5,
        display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8,
        pointerEvents: 'none',
      }}>
        <div style={{
          pointerEvents: 'auto', background: 'rgba(255,255,255,.95)', backdropFilter: 'blur(4px)',
          border: '1px solid #e4e7ec', borderRadius: 10, padding: '6px 12px',
          display: 'flex', alignItems: 'center', gap: 10, boxShadow: '0 1px 3px rgba(16,24,40,.08)',
        }}>
          <b style={{ fontSize: 13 }}>{props.current?.name ?? '未选择编排'}</b>
          {props.current && (
            <>
              <Typography.Text type="secondary" style={{ fontSize: 11 }}>
                {props.current.workflowCode} · rev{props.current.revision}
              </Typography.Text>
              <Tag color={props.current.status === 1 ? 'green' : props.current.status === 2 ? 'default' : 'gold'}
                style={{ marginRight: 0 }}>
                {props.current.status === 1 ? '已发布' : props.current.status === 2 ? '停用' : '草稿'}
              </Tag>
              <Typography.Text type={props.dirty ? 'warning' : 'secondary'} style={{ fontSize: 11 }}>
                {props.dirty ? '● 未保存' : '已同步'}
              </Typography.Text>
            </>
          )}
        </div>
        <div style={{
          pointerEvents: 'auto', background: 'rgba(255,255,255,.95)', backdropFilter: 'blur(4px)',
          border: '1px solid #e4e7ec', borderRadius: 10, padding: 4,
          display: 'flex', gap: 4, boxShadow: '0 1px 3px rgba(16,24,40,.08)',
        }}>
          <Tooltip title="运行历史">
            <Button size="small" type="text" icon={<HistoryOutlined />} disabled={!props.current}
              onClick={props.onHistory} />
          </Tooltip>
          <Tooltip title="自动布局">
            <Button size="small" type="text" icon={<LayoutOutlined />} disabled={!props.current || !props.canManage}
              onClick={props.onAutoLayout} />
          </Tooltip>
          <Button size="small" icon={<SaveOutlined />} disabled={!props.current || !props.canManage}
            onClick={props.onSave}>保存</Button>
          <Button size="small" disabled={!props.current || !props.canManage}
            onClick={props.onPublish}>发布</Button>
          {props.runActive
            ? <Button size="small" danger onClick={props.onCancelRun}>终止</Button>
            : <Button size="small" type="primary" icon={<PlayCircleOutlined />}
                disabled={!props.current || !props.canRun} onClick={props.onRun}>试运行</Button>}
        </div>
      </div>

      {/* 组件面板（拖拽入画布） */}
      {props.current && props.canManage && (
        <div style={{
          position: 'absolute', left: 10, top: 64, zIndex: 5, width: 150,
          background: 'rgba(255,255,255,.95)', backdropFilter: 'blur(4px)',
          border: '1px solid #e4e7ec', borderRadius: 10, padding: 8,
          boxShadow: '0 1px 3px rgba(16,24,40,.08)',
        }}>
          <div style={{ fontSize: 11, color: '#98a2b3', marginBottom: 6 }}>拖拽块到画布</div>
          {(['INTENT', 'AGENT', 'TOOL', 'LLM', 'CODE'] as const).map((kind) => {
            const meta = KIND_META[kind]
            const icon = kind === 'AGENT' ? <RobotOutlined /> : <BranchesOutlined />
            return (
              <div key={kind}
                draggable
                onDragStart={(e) => {
                  e.dataTransfer.setData('application/x-flow-block', kind)
                  e.dataTransfer.effectAllowed = 'move'
                }}
                style={{
                  display: 'flex', alignItems: 'center', gap: 8, padding: '7px 8px',
                  borderRadius: 8, cursor: 'grab', marginBottom: 4, fontSize: 12,
                  border: '1px solid #f2f4f7', background: '#fff',
                }}
                onMouseEnter={(e) => (e.currentTarget.style.borderColor = meta.color)}
                onMouseLeave={(e) => (e.currentTarget.style.borderColor = '#f2f4f7')}
              >
                <IconChip color={meta.color} bg={meta.bg} icon={icon} />
                {kind === 'AGENT' ? 'Agent 节点' : kind === 'TOOL' ? 'MCP 工具'
                  : kind === 'LLM' ? 'LLM 调用' : '代码'}
              </div>
            )
          })}
          <div style={{ fontSize: 10, color: '#c0c8d2', marginTop: 4 }}>
            双击节点配置 · 从右侧圆点拉线连接
          </div>
        </div>
      )}
    </div>
  )
}

// ---- 页面 ----

interface ConfigState {
  open: boolean
  nodeKey: string | null
  kind: NodeKind
  name: string
  agentCode?: string
  instructionsTemplate?: string
  alias?: string
  serverCode?: string
  toolName?: string
  systemPrompt?: string
  userPrompt?: string
  expression?: string
  intents: { label: string; description?: string }[]
}

const EMPTY_CONFIG: ConfigState = {
  open: false, nodeKey: null, kind: 'AGENT', name: '', intents: [],
}

export default function FlowsPage() {
  const { message, modal } = AntdApp.useApp()
  const session = useAuthStore((state) => state.session)
  const perm = (code: string) => hasPerm(session, code)
  const canManage = perm('workflow:manage')
  const canRun = perm('workflow:run')

  const [list, setList] = useState<WorkflowSummary[]>([])
  const [current, setCurrent] = useState<WorkflowSummary | null>(null)
  const [nodes, setNodes, onNodesChange] = useNodesState<FlowNode>([])
  const [edges, setEdges, onEdgesChange] = useEdgesState<RFEdge>([])
  const [dirty, setDirty] = useState(false)

  const [createOpen, setCreateOpen] = useState(false)
  const [createForm, setCreateForm] = useState({ code: '', name: '', description: '' })

  const [agents, setAgents] = useState<AgentSummary[]>([])
  const [mcpServers, setMcpServers] = useState<McpServerRow[]>([])
  const [serverTools, setServerTools] = useState<McpToolRow[]>([])
  const [config, setConfig] = useState<ConfigState>(EMPTY_CONFIG)

  const [run, setRun] = useState<WorkflowRunView | null>(null)
  const [runPolling, setRunPolling] = useState(false)
  const runTimerRef = useRef<ReturnType<typeof setInterval> | null>(null)
  const [aiOpen, setAiOpen] = useState(false)
  const [aiRequirement, setAiRequirement] = useState('')
  const [aiBusy, setAiBusy] = useState(false)
  const [historyOpen, setHistoryOpen] = useState(false)
  const [runs, setRuns] = useState<WorkflowRunView[]>([])

  const loadList = useCallback(async () => {
    try {
      const page = await gatewayApi.listWorkflows({ pageNo: 1, pageSize: 100 })
      setList(page.items)
    } catch (e) {
      message.error((e as Error).message)
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  useEffect(() => {
    loadList()
    gatewayApi.adminListAgents({ pageNo: 1, pageSize: 100 })
      .then((page) => setAgents(page.items.filter((a) => a.defaultVersion && a.status === 1)))
      .catch(() => setAgents([]))
    gatewayApi.listMcpServers({ pageNo: 1, pageSize: 100 })
      .then((rows) => setMcpServers(rows.filter((s) => s.status === 1)))
      .catch(() => setMcpServers([]))
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  const applyGraph = useCallback((graph: WorkflowGraph) => {
    const rf = toRf(graph, (key) => deleteNodeByKey(key))
    setNodes(rf.nodes)
    setEdges(rf.edges)
    setDirty(false)
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [setNodes, setEdges])

  function stopPolling() {
    if (runTimerRef.current) clearInterval(runTimerRef.current)
    runTimerRef.current = null
    setRunPolling(false)
  }

  async function openFlow(row: WorkflowSummary) {
    try {
      const detail = await gatewayApi.workflowDetail(row.workflowCode)
      setCurrent(detail.workflow)
      applyGraph(detail.graph)
      setRun(null)
      stopPolling()
    } catch (e) {
      message.error((e as Error).message)
    }
  }

  function newFlow() {
    setCreateForm({ code: '', name: '', description: '' })
    setCreateOpen(true)
  }

  async function doCreate() {
    if (!createForm.code.trim() || !createForm.name.trim()) {
      message.warning('编码与名称必填')
      return
    }
    try {
      const summary = await gatewayApi.createWorkflow(createForm.code.trim(), {
        name: createForm.name.trim(),
        description: createForm.description.trim() || undefined,
        graph: {
          nodes: [
            { key: 'start', type: 'START', name: '开始', x: 60, y: 160 },
            { key: 'end', type: 'END', name: '结束', x: 760, y: 160 },
          ],
          edges: [],
        },
      })
      message.success('已创建（草稿）')
      setCreateOpen(false)
      await loadList()
      await openFlow({ ...summary })
    } catch (e) {
      message.error((e as Error).message)
    }
  }

  function snapshotGraph(): WorkflowGraph {
    return fromRf(nodes, edges)
  }

  async function doSave() {
    if (!current) return
    try {
      const summary = await gatewayApi.saveWorkflow(current.workflowCode, {
        name: current.name,
        description: current.description ?? undefined,
        graph: snapshotGraph(),
      })
      message.success(`已保存（revision ${summary.revision}，保存后回到草稿需重新发布）`)
      setCurrent(summary)
      setDirty(false)
      loadList()
    } catch (e) {
      message.error((e as Error).message)
    }
  }

  async function doPublish() {
    if (!current) return
    if (dirty) {
      message.warning('有未保存的修改，请先保存再发布')
      return
    }
    try {
      const summary = await gatewayApi.setWorkflowStatus(current.workflowCode, 1)
      message.success('已发布（可运行）')
      setCurrent(summary)
      loadList()
    } catch (e) {
      message.error((e as Error).message)
    }
  }

  // ---- 画布操作 ----

  function deleteNodeByKey(nodeKey: string) {
    setNodes((nds) => nds.filter((n) => n.id !== nodeKey))
    setEdges((eds) => eds.filter((e) => e.source !== nodeKey && e.target !== nodeKey))
    setConfig({ ...EMPTY_CONFIG })
    setDirty(true)
  }

  const onConnect = useCallback((connection: Connection) => {
    setEdges((eds) => addEdge({
      ...connection,
      type: 'default',
      // INTENT 节点出边：条件 = 分支把手 id（每个意图一个把手）
      ...((() => {
        const source = nodes.find((n) => n.id === connection.source)
        if (source?.data.kind === 'INTENT' && connection.sourceHandle
            && connection.sourceHandle !== 'in') {
          return {
            label: connection.sourceHandle,
            labelStyle: { fontSize: 10, fill: '#7a5af8', fontWeight: 600 },
            labelBgStyle: { fill: '#f4f3ff', fillOpacity: 0.9 },
            labelBgPadding: [4, 2] as [number, number],
            labelBgBorderRadius: 4,
            data: { conditionIntent: connection.sourceHandle },
            style: { stroke: '#c3b5fd', strokeWidth: 1.5 },
          }
        }
        return {}
      })()),
    } as RFEdge, eds))
    setDirty(true)
  }, [nodes, setEdges, setDirty])

  function loadServerTools(serverCode: string) {
    gatewayApi.mcpServerTools(serverCode)
      .then(setServerTools)
      .catch(() => setServerTools([]))
  }

  function openNodeConfig(node: FlowNode) {
    if (node.data.kind === 'START' || node.data.kind === 'END') return
    if (node.data.kind === 'TOOL' && node.data.config?.serverCode) {
      loadServerTools(node.data.config.serverCode)
    }
    setConfig({
      open: true, nodeKey: node.id, kind: node.data.kind, name: node.data.name,
      agentCode: node.data.config?.agentCode,
      instructionsTemplate: node.data.config?.instructionsTemplate,
      alias: node.data.config?.alias,
      serverCode: node.data.config?.serverCode,
      toolName: node.data.config?.toolName,
      systemPrompt: node.data.config?.systemPrompt,
      userPrompt: node.data.config?.userPrompt,
      expression: node.data.config?.expression,
      intents: node.data.config?.intents?.map((i) => ({ ...i })) ?? [],
    })
  }

  function addNodeAt(kind: 'AGENT' | 'INTENT' | 'TOOL' | 'LLM' | 'CODE', position?: { x: number; y: number }) {
    const key = `${kind.toLowerCase()}_${Math.random().toString(36).slice(2, 6)}`
    const newNode: FlowNode = {
      id: key,
      type: rfTypeOf(kind),
      position: position ?? { x: 300 + Math.random() * 100, y: 140 + Math.random() * 100 },
      data: {
        kind,
        name: kind === 'AGENT' ? 'Agent 节点' : kind === 'TOOL' ? 'MCP 工具'
          : kind === 'LLM' ? 'LLM 调用' : '代码',
        config: kind === 'INTENT'
          ? { intents: [{ label: '意图A', description: '' }, { label: '意图B', description: '' }] }
          : kind === 'TOOL'
            ? { serverCode: undefined, toolName: undefined }
            : kind === 'LLM'
              ? { alias: undefined, systemPrompt: undefined, userPrompt: '{{input}}' }
              : kind === 'CODE'
                ? { expression: 'input' }
                : null,
      },
    }
    setNodes((nds) => [...nds, newNode])
    setDirty(true)
    setTimeout(() => openNodeConfig(newNode), 50)
  }

  function doAutoLayout() {
    setNodes((nds) => autoLayout(nds, edges, snapshotGraph()))
    setDirty(true)
  }

  // ---- AI 生成编排 ----

  async function doGenerate() {
    if (!aiRequirement.trim()) {
      message.warning('请描述业务需求')
      return
    }
    setAiBusy(true)
    try {
      const result = await gatewayApi.generateWorkflow(aiRequirement.trim())
      applyGraph(result.graph)
      setNodes((nds) => autoLayout(nds, edges, result.graph))
      setAiOpen(false)
      modal.info({
        title: '已生成编排草稿（未保存）',
        content: result.note ?? '已应用到画布，请检查后保存/发布',
      })
    } catch (e) {
      message.error((e as Error).message)
    } finally {
      setAiBusy(false)
    }
  }

  // ---- 试运行与轮询 ----

  async function doRun() {
    if (!current) return
    if (dirty) {
      message.warning('有未保存的修改，请先保存再试运行')
      return
    }
    let instructions = ''
    const ok = await new Promise<boolean>((resolve) => {
      let value = ''
      modal.confirm({
        title: `试运行 · ${current.workflowCode}`,
        content: <Input.TextArea rows={3} placeholder="运行指令（自然语言）"
          onChange={(e) => { value = e.target.value }} />,
        okText: '运行',
        cancelText: '取消',
        onOk: () => { instructions = value; resolve(true) },
        onCancel: () => resolve(false),
      })
    })
    if (!ok) return
    try {
      const view = await gatewayApi.runWorkflow(current.workflowCode,
        { instructions: instructions.trim() })
      message.success(`运行已触发：${view.runId}`)
      setRun(view)
      setRunPolling(true)
      setNodes((nds) => nds.map((n) => {
        const nodeRun = view.nodes.find((nr) => nr.nodeKey === n.id)
        return { ...n, data: { ...n.data, runStatus: nodeRun?.status } }
      }))
    } catch (e) {
      message.error((e as Error).message)
    }
  }

  async function doCancelRun() {
    if (!run) return
    try {
      const view = await gatewayApi.cancelWorkflowRun(run.runId)
      setRun(view)
      stopPolling()
      message.success('已终止')
    } catch (e) {
      message.error((e as Error).message)
    }
  }

  useEffect(() => {
    if (!run || !runPolling) return
    const timer = setInterval(async () => {
      try {
        const view = await gatewayApi.workflowRun(run.runId)
        setRun(view)
        setNodes((nds) => nds.map((n) => {
          const nodeRun = view.nodes.find((nr) => nr.nodeKey === n.id)
          if (!nodeRun) return n
          return { ...n, data: { ...n.data, runStatus: nodeRun.status } }
        }))
        if (view.status !== 'RUNNING') stopPolling()
      } catch { /* 轮询失败容忍 */ }
    }, 1500)
    runTimerRef.current = timer
    return () => { if (runTimerRef.current) clearInterval(runTimerRef.current) }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [run?.runId, runPolling])

  // ---- 运行历史 ----

  async function openHistory() {
    if (!current) return
    try {
      const page = await gatewayApi.listWorkflowRuns(current.workflowCode, 1, 20)
      setRuns(page.items)
      setHistoryOpen(true)
    } catch (e) {
      message.error((e as Error).message)
    }
  }

  async function loadRunToCanvas(runId: string) {
    try {
      const view = await gatewayApi.workflowRun(runId)
      setRun(view)
      setNodes((nds) => nds.map((n) => {
        const nodeRun = view.nodes.find((nr) => nr.nodeKey === n.id)
        return { ...n, data: { ...n.data, runStatus: nodeRun?.status } }
      }))
      setHistoryOpen(false)
    } catch (e) {
      message.error((e as Error).message)
    }
  }

  const styledNodes = useMemo(() => nodes.map((n) => ({
    ...n,
    data: {
      ...n.data,
      runStatus: run?.nodes.find((nr) => nr.nodeKey === n.id)?.status,
      onDelete: canManage ? (key: string) => deleteNodeByKey(key) : undefined,
      nodeKeyOf: n.id,
    },
  })) as FlowNode[], [nodes, run, canManage])

  return (
    <Card
      title="画布编排"
      extra={
        <Space wrap>
          <Button icon={<PlusOutlined />} disabled={!canManage}
            onClick={newFlow}>新建编排</Button>
          <Button icon={<ThunderboltOutlined />} disabled={!canManage}
            onClick={() => setAiOpen(true)}>AI 生成编排</Button>
        </Space>
      }
    >
      <Row gutter={16}>
        <Col span={5}>
          <Table
            rowKey="workflowCode"
            size="small"
            dataSource={list}
            pagination={false}
            data-testid="flows-table"
            onRow={(row) => ({ onClick: () => void openFlow(row),
              style: { cursor: 'pointer',
                background: current?.workflowCode === row.workflowCode
                  ? 'var(--ant-color-primary-bg, #e6f0ff)' : undefined } })}
            columns={[
              {
                title: '编排', dataIndex: 'workflowCode', ellipsis: true,
                render: (_, row) => (
                  <Space direction="vertical" size={0}>
                    <span style={{ fontWeight: 600 }}>{row.name}</span>
                    <span style={{ fontSize: 11, color: 'var(--ant-color-text-tertiary)' }}>
                      {row.workflowCode}
                    </span>
                  </Space>
                ),
              },
              {
                title: '状态', dataIndex: 'status', width: 68,
                render: (s: number) => (
                  <Tag color={s === 1 ? 'green' : s === 2 ? 'default' : 'gold'}>
                    {s === 1 ? '已发布' : s === 2 ? '停用' : '草稿'}
                  </Tag>
                ),
              },
            ]}
            locale={{ emptyText: <Empty description="暂无编排，点右上角新建" image={Empty.PRESENTED_IMAGE_SIMPLE} /> }}
          />
        </Col>
        <Col span={19}>
          <ReactFlowProvider>
            <CanvasInner
              current={current}
              dirty={dirty}
              canManage={canManage}
              canRun={canRun}
              run={run}
              runActive={runPolling || run?.status === 'RUNNING'}
              nodes={styledNodes}
              edges={edges}
              onNodesChange={onNodesChange as unknown as (changes: unknown[]) => void}
              onEdgesChange={onEdgesChange as unknown as (changes: unknown[]) => void}
              onConnect={onConnect}
              setDirty={setDirty}
              onNodeOpen={openNodeConfig}
              onDropBlock={(kind, position) => addNodeAt(kind, position)}
              onAutoLayout={doAutoLayout}
              onSave={doSave}
              onPublish={doPublish}
              onRun={doRun}
              onCancelRun={doCancelRun}
              onAiGenerate={() => setAiOpen(true)}
              onHistory={openHistory}
            />
          </ReactFlowProvider>
          {run && (
            <Alert
              style={{ marginTop: 8 }}
              type={run.status === 'SUCCEEDED' ? 'success'
                : run.status === 'FAILED' ? 'error'
                : run.status === 'PARTIAL' ? 'warning' : 'info'}
              showIcon
              message={(
                <Space wrap>
                  <span>运行 {run.runId}</span>
                  <Tag color={RUN_STATUS[run.status]?.color ?? 'blue'}>{run.status}</Tag>
                  <CopyOutlined style={{ cursor: 'pointer' }}
                    onClick={() => { navigator.clipboard?.writeText(run.runId); message.success('已复制') }} />
                  {run.errorMessage && <span style={{ color: 'var(--ant-color-error)' }}>{run.errorMessage}</span>}
                </Space>
              )}
            />
          )}
        </Col>
      </Row>

      {/* 新建编排 */}
      <Modal
        title="新建编排" open={createOpen} onCancel={() => setCreateOpen(false)}
        onOk={() => void doCreate()} okText="创建" cancelText="取消" destroyOnClose
      >
        <Form layout="vertical">
          <Form.Item label="编码" required tooltip="唯一，如 support-router">
            <Input value={createForm.code}
              onChange={(e) => setCreateForm({ ...createForm, code: e.target.value })} />
          </Form.Item>
          <Form.Item label="名称" required>
            <Input value={createForm.name}
              onChange={(e) => setCreateForm({ ...createForm, name: e.target.value })} />
          </Form.Item>
          <Form.Item label="描述">
            <Input.TextArea rows={2} value={createForm.description}
              onChange={(e) => setCreateForm({ ...createForm, description: e.target.value })} />
          </Form.Item>
        </Form>
      </Modal>

      {/* 节点配置（Dify 右侧面板形态） */}
      <Drawer
        title={(
          <Space>
            <IconChip color={KIND_META[config.kind]?.color ?? '#999'}
              bg={KIND_META[config.kind]?.bg ?? '#f5f5f5'}
              icon={config.kind === 'AGENT' ? <RobotOutlined />
                : config.kind === 'TOOL' ? <ApiOutlined />
                : config.kind === 'LLM' ? <ThunderboltOutlined /> : <BranchesOutlined />} />
            {config.nodeKey}
          </Space>
        )}
        open={config.open}
        width={520}
        onClose={() => setConfig({ ...EMPTY_CONFIG })}
        extra={
          config.nodeKey && (
            <Button danger size="small" icon={<DeleteOutlined />}
              onClick={() => deleteNodeByKey(config.nodeKey!)}>删除节点</Button>
          )
        }
      >
        <Form layout="vertical">
          <Form.Item label="节点名称" required>
            <Input value={config.name}
              onChange={(e) => setConfig({ ...config, name: e.target.value })} />
          </Form.Item>
          {config.kind === 'LLM' && (
            <>
              <Form.Item label="模型 alias" tooltip="走模型网关；留空 = llm-text">
                <Input value={config.alias} placeholder="llm-text"
                  onChange={(e) => setConfig({ ...config, alias: e.target.value })} />
              </Form.Item>
              <Form.Item label="System Prompt（可选）" tooltip="系统提示词">
                <Input.TextArea rows={3} value={config.systemPrompt ?? ''}
                  placeholder="你是一个数据摘要助手..."
                  onChange={(e) => setConfig({ ...config, systemPrompt: e.target.value })} />
              </Form.Item>
              <Form.Item label="User Prompt（支持 {{节点key}} 引用上游输出）" required>
                <Input.TextArea rows={4} value={config.userPrompt ?? ''}
                  placeholder="请总结以下内容：{{agent_1}}"
                  onChange={(e) => setConfig({ ...config, userPrompt: e.target.value })} />
              </Form.Item>
            </>
          )}
          {config.kind === 'CODE' && (
            <>
              <Alert type="info" showIcon style={{ marginBottom: 12 }}
                message={<span>使用 Aviator 表达式引擎。变量 <code>input</code> = 运行指令，
                其他变量名 = 上游节点输出对象。<code>return</code> 值作为节点输出。
                例：<code>agent_1.text</code> 取上游 Agent 的输出文本。</span>} />
              <Form.Item label="表达式" required>
                <Input.TextArea rows={6} value={config.expression ?? ''}
                  placeholder="agent_1.text"
                  onChange={(e) => setConfig({ ...config, expression: e.target.value })} />
              </Form.Item>
            </>
          )}
          {config.kind === 'TOOL' && (
            <>
              <Form.Item label="MCP Server" required tooltip="来自 MCP 注册中心（启用态）">
                <Select
                  showSearch optionFilterProp="label"
                  value={config.serverCode || undefined}
                  placeholder="选择 MCP Server"
                  onChange={(v) => { setConfig({ ...config, serverCode: v, toolName: undefined }); loadServerTools(v) }}
                  options={mcpServers.map((s) => ({
                    value: s.serverCode, label: `${s.name}（${s.serverCode}）`,
                  }))}
                />
              </Form.Item>
              <Form.Item label="工具" required tooltip="来自 tools/list 聚合（点 MCP 注册中心页「刷新工具」同步）">
                <Select
                  showSearch optionFilterProp="label"
                  value={config.toolName || undefined}
                  placeholder="选择工具"
                  onChange={(v) => setConfig({ ...config, toolName: v })}
                  options={serverTools.map((t) => ({
                    value: t.toolName, label: `${t.toolName}（${t.description || '无描述'}）`,
                  }))}
                />
              </Form.Item>
            </>
          )}
          {config.kind === 'AGENT' && (
            <>
              <Form.Item label="绑定 Agent" required tooltip="仅列出已发布的 Agent">
                <Select
                  showSearch optionFilterProp="label"
                  value={config.agentCode || undefined}
                  placeholder="选择 Agent"
                  onChange={(v) => setConfig({ ...config, agentCode: v })}
                  options={agents.map((a) => ({
                    value: a.agentCode, label: `${a.name}（${a.agentCode}）`,
                  }))}
                />
              </Form.Item>
              <Form.Item label="指令模板（可选）"
                tooltip={'支持 {{其他节点key}} 引用上游输出；留空 = 运行指令 + 上游输出自动拼接'}>
                <Input.TextArea rows={4} value={config.instructionsTemplate}
                  placeholder={'基于意图识别结果处理：{{route}}'}
                  onChange={(e) => setConfig({ ...config, instructionsTemplate: e.target.value })} />
              </Form.Item>
            </>
          )}
          {config.kind === 'INTENT' && (
            <>
              <Alert type="info" showIcon style={{ marginBottom: 12 }}
                message="每个候选意图会生成一个独立出口，连线即路由：从对应出口拉线到目标节点。" />
              <Form.Item label="候选意图" required>
                {config.intents.map((item, idx) => (
                  <Space key={idx} style={{ display: 'flex', marginBottom: 6 }} align="baseline">
                    <InputNumber style={{ width: 34 }} disabled value={idx + 1} />
                    <Input placeholder="标签（如 退款）" value={item.label}
                      style={{ width: 140 }}
                      onChange={(e) => {
                        const next = [...config.intents]
                        next[idx] = { ...item, label: e.target.value }
                        setConfig({ ...config, intents: next })
                      }} />
                    <Input placeholder="判定说明（给分类模型看）" value={item.description}
                      style={{ width: 220 }}
                      onChange={(e) => {
                        const next = [...config.intents]
                        next[idx] = { ...item, description: e.target.value }
                        setConfig({ ...config, intents: next })
                      }} />
                    <Button size="small" type="text" danger icon={<DeleteOutlined />}
                      onClick={() => setConfig({ ...config,
                        intents: config.intents.filter((_, i) => i !== idx) })} />
                  </Space>
                ))}
                <Button size="small" icon={<PlusOutlined />}
                  onClick={() => setConfig({ ...config,
                    intents: [...config.intents, { label: '', description: '' }] })}>加一个意图</Button>
              </Form.Item>
              <Form.Item label="分类模型 alias（可选）" tooltip="默认 llm-text；走平台模型网关">
                <Input value={config.alias} placeholder="llm-text"
                  onChange={(e) => setConfig({ ...config, alias: e.target.value })} />
              </Form.Item>
            </>
          )}
          <Button type="primary" onClick={() => void saveNodeConfig()}>应用</Button>
        </Form>
      </Drawer>

      {/* AI 生成 */}
      <Modal
        title="AI 生成编排" open={aiOpen} onCancel={() => setAiOpen(false)}
        onOk={() => void doGenerate()} okText="生成" cancelText="取消"
        confirmLoading={aiBusy} destroyOnClose
      >
        <Alert type="info" showIcon style={{ marginBottom: 12 }}
          message="描述业务需求，模型将结合已发布的 Agent 目录生成 DAG 草稿（应用到画布后可继续人工调整）。" />
        <Input.TextArea rows={4} value={aiRequirement}
          placeholder="例：客户咨询先做意图分类，退款类走退款 Agent，投诉类走工单 Agent，其他直接结束"
          onChange={(e) => setAiRequirement(e.target.value)} />
      </Modal>

      {/* 运行历史 */}
      <Drawer
        title={`运行历史 · ${current?.workflowCode ?? ''}`}
        open={historyOpen}
        width={640}
        onClose={() => setHistoryOpen(false)}
      >
        <Table
          rowKey="runId" size="small"
          dataSource={runs}
          pagination={{ pageSize: 10 }}
          onRow={(row) => ({ onClick: () => void loadRunToCanvas(row.runId),
            style: { cursor: 'pointer' } })}
          columns={[
            { title: '运行', dataIndex: 'runId', ellipsis: true, width: 200 },
            { title: '状态', dataIndex: 'status', width: 100,
              render: (s: string) => <Tag color={RUN_STATUS[s]?.color ?? 'blue'}>{s}</Tag> },
            { title: '触发人', dataIndex: 'triggeredBy', width: 90 },
            { title: '时间', dataIndex: 'createdAt', width: 150,
              render: (v: string | null) => (v ?? '').replace('T', ' ').slice(0, 19) },
          ]}
          locale={{ emptyText: <Empty description="暂无运行记录" image={Empty.PRESENTED_IMAGE_SIMPLE} /> }}
        />
        <div style={{ marginTop: 8, fontSize: 12, color: 'var(--ant-color-text-tertiary)' }}>
          点击任意运行可在画布上回放其节点状态
        </div>
      </Drawer>
    </Card>
  )

  async function saveNodeConfig() {
    if (!config.nodeKey) return
    if (config.kind === 'AGENT' && !config.agentCode) {
      message.warning('请选择绑定的 Agent')
      return
    }
    if (config.kind === 'TOOL' && (!config.serverCode || !config.toolName)) {
      message.warning('请绑定 MCP Server 与工具')
      return
    }
    if (config.kind === 'LLM' && !(config.userPrompt ?? '').trim()) {
      message.warning('User Prompt 必填')
      return
    }
    if (config.kind === 'CODE' && !(config.expression ?? '').trim()) {
      message.warning('表达式必填')
      return
    }
    if (config.kind === 'INTENT' && config.intents.filter((i) => i.label.trim()).length === 0) {
      message.warning('至少配置 1 个候选意图')
      return
    }
    setNodes((nds) => nds.map((n) => {
      if (n.id !== config.nodeKey) return n
      return {
        ...n,
        data: {
          ...n.data,
          name: config.name.trim() || n.data.name,
          config: config.kind === 'AGENT'
            ? {
                agentCode: config.agentCode,
                instructionsTemplate: config.instructionsTemplate?.trim() || undefined,
              }
            : config.kind === 'TOOL'
              ? { serverCode: config.serverCode, toolName: config.toolName }
              : config.kind === 'LLM'
                ? { alias: config.alias?.trim() || undefined,
                    systemPrompt: config.systemPrompt?.trim() || undefined,
                    userPrompt: config.userPrompt?.trim() || undefined }
                : config.kind === 'CODE'
                  ? { expression: config.expression?.trim() || undefined }
                  : {
                alias: config.alias?.trim() || undefined,
                intents: config.intents.filter((i) => i.label.trim())
                  .map((i) => ({ label: i.label.trim(), description: i.description?.trim() || undefined })),
              },
        },
      }
    }))
    // 意图候选变更后，清理指向已删除标签的连线（把手不复存在）
    if (config.kind === 'INTENT') {
      const labels = new Set(config.intents.filter((i) => i.label.trim())
        .map((i) => i.label.trim()).concat('*'))
      setEdges((eds) => eds.filter((e) => {
        if (e.source !== config.nodeKey) return true
        const handle = e.sourceHandle ?? (e.data as { conditionIntent?: string } | undefined)?.conditionIntent
        return !handle || labels.has(handle)
      }))
    }
    setConfig({ ...EMPTY_CONFIG })
    setDirty(true)
  }
}
