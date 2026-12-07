import { useEffect, useState } from 'react'
import {
  App as AntdApp, Avatar, Button, Card, Drawer, Empty, Input, Modal, Select, Space, Table, Tag,
} from 'antd'
import { CommentOutlined, UserOutlined, RobotOutlined, SendOutlined } from '@ant-design/icons'
import type { ColumnsType } from 'antd/es/table'
import { gatewayApi } from '../api/gateway'
import type { AgentSessionRow, AgentSessionMessageRow, AgentSummary } from '../api/gateway'
import { hasPerm, useAuthStore } from '../stores/auth'
import { appKeyReady, useCredentialsStore } from '../stores/credentials'

const roleView = (role: string) =>
  role === 'USER'
    ? { icon: <UserOutlined />, color: '#2b7fff', name: '用户' }
    : { icon: <RobotOutlined />, color: '#12b76a', name: 'Agent' }

export default function ChatSessionsPage() {
  const { message, modal } = AntdApp.useApp()
  const session = useAuthStore((state) => state.session)
  const appKey = useCredentialsStore((state) => state.appKey)
  const secret = useCredentialsStore((state) => state.secret)
  const credsReady = appKeyReady({ appKey, secret })
  const perm = (code: string) => hasPerm(session, code)

  const [list, setList] = useState<AgentSessionRow[]>([])
  const [loading, setLoading] = useState(false)
  const [query, setQuery] = useState({ agentCode: '', tenantId: '' })
  const [agents, setAgents] = useState<AgentSummary[]>([])

  const [drawerSession, setDrawerSession] = useState<AgentSessionRow | null>(null)
  const [messages, setMessages] = useState<AgentSessionMessageRow[]>([])

  const [chatOpen, setChatOpen] = useState(false)
  const [chatAgent, setChatAgent] = useState<string | undefined>()
  const [chatSessionId, setChatSessionId] = useState('')
  const [chatInput, setChatInput] = useState('')
  const [chatBusy, setChatBusy] = useState(false)
  const [chatLog, setChatLog] = useState<{ role: string; text: string }[]>([])

  async function load() {
    setLoading(true)
    try {
      setList(await gatewayApi.adminListAgentSessions({
        agentCode: query.agentCode.trim() || undefined,
        tenantId: query.tenantId.trim() || undefined,
        pageNo: 1, pageSize: 100,
      }))
    } catch (e) {
      message.error((e as Error).message)
    } finally {
      setLoading(false)
    }
  }

  useEffect(() => {
    load()
    gatewayApi.adminListAgents({ pageNo: 1, pageSize: 100 })
      .then((page) => setAgents(page.items.filter((a) => a.defaultVersion && a.status === 1)))
      .catch(() => setAgents([]))
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  async function openDrawer(row: AgentSessionRow) {
    try {
      setDrawerSession(row)
      setMessages(await gatewayApi.adminAgentSessionMessages(row.sessionId))
    } catch (e) {
      message.error((e as Error).message)
    }
  }

  async function sendChat() {
    if (!chatAgent || !chatInput.trim()) {
      message.warning('选择 Agent 并输入消息')
      return
    }
    if (!credsReady) {
      message.warning('试聊走业务面 HMAC，请先在「业务凭证」页配置 AppKey / AppSecret')
      return
    }
    setChatBusy(true)
    const userText = chatInput.trim()
    setChatLog((prev) => [...prev, { role: 'USER', text: userText }])
    setChatInput('')
    try {
      const result = await gatewayApi.agentChat(chatAgent, {
        sessionId: chatSessionId.trim() || undefined,
        message: userText,
      })
      setChatLog((prev) => [...prev, { role: 'ASSISTANT', text: result.reply }])
      if (!chatSessionId.trim()) setChatSessionId(result.sessionId)
      load()
    } catch (e) {
      message.error((e as Error).message)
    } finally {
      setChatBusy(false)
    }
  }

  const columns: ColumnsType<AgentSessionRow> = [
    {
      title: '会话', dataIndex: 'sessionId', width: 230,
      render: (_, row) => (
        <Space direction="vertical" size={0}>
          <a onClick={() => void openDrawer(row)}>
            {row.title ?? row.sessionId}
          </a>
          <span style={{ fontSize: 11, color: 'var(--ant-color-text-tertiary)' }}>
            {row.sessionId}
          </span>
        </Space>
      ),
    },
    { title: 'Agent', dataIndex: 'agentCode', width: 180 },
    { title: '版本', dataIndex: 'agentVersion', width: 80 },
    { title: '租户', dataIndex: 'tenantId', width: 130 },
    {
      title: '消息数', dataIndex: 'messageCount', width: 80,
      render: (v: number) => <Tag color="blue">{v}</Tag>,
    },
    {
      title: '状态', dataIndex: 'status', width: 90,
      render: (s: string) => <Tag color={s === 'ACTIVE' ? 'green' : 'default'}>{s}</Tag>,
    },
    {
      title: '最近消息', dataIndex: 'lastMessageAt', width: 160,
      render: (v: string | null) => (v ?? '').replace('T', ' ').slice(0, 19),
    },
  ]

  return (
    <Card
      title="会话记录"
      extra={
        <Button type="primary" icon={<CommentOutlined />} disabled={!perm('agent:read')}
          onClick={() => { setChatLog([]); setChatSessionId(''); setChatOpen(true) }}>
          试聊（走业务面 HMAC）
        </Button>
      }
    >
      <Space style={{ marginBottom: 12 }} wrap>
        <Input
          placeholder="Agent 编码"
          value={query.agentCode}
          style={{ width: 180 }}
          onChange={(e) => setQuery({ ...query, agentCode: e.target.value })}
          onPressEnter={load}
          allowClear
        />
        <Input
          placeholder="租户"
          value={query.tenantId}
          style={{ width: 140 }}
          onChange={(e) => setQuery({ ...query, tenantId: e.target.value })}
          onPressEnter={load}
          allowClear
        />
        <Button type="primary" onClick={load}>查询</Button>
        <span style={{ fontSize: 12, color: 'var(--ant-color-text-tertiary)' }}>
          对话型 Agent（远程 MCP 运行时）的多轮会话观测；调用方经
          POST /api/v1/agents/{'{code}'}/chat 收发（支持 SSE 流式）
        </span>
      </Space>
      <Table
        rowKey="sessionId"
        columns={columns}
        dataSource={list}
        loading={loading}
        size="small"
        data-testid="chat-sessions-table"
        pagination={{ pageSize: 20, showTotal: (t) => `共 ${t} 个会话` }}
        locale={{ emptyText: <Empty description="暂无会话（对话型 Agent 需 REMOTE_MCP 运行时）" image={Empty.PRESENTED_IMAGE_SIMPLE} /> }}
      />

      {/* 会话消息抽屉 */}
      <Drawer
        title={`会话 · ${drawerSession?.sessionId ?? ''}`}
        open={!!drawerSession}
        width={640}
        onClose={() => setDrawerSession(null)}
      >
        {drawerSession && (
          <>
            <Descriptions_
              row={drawerSession}
            />
            <div style={{ display: 'flex', flexDirection: 'column', gap: 10, marginTop: 12 }}>
              {messages.map((m) => {
                const rv = roleView(m.role)
                return (
                  <div key={m.seq} style={{ display: 'flex', gap: 8 }}>
                    <Avatar size={26} style={{ background: rv.color, flex: 'none' }}>{rv.icon}</Avatar>
                    <div style={{
                      background: 'var(--ant-color-fill-tertiary, #f5f6fa)', borderRadius: 10,
                      padding: '8px 12px', fontSize: 13, whiteSpace: 'pre-wrap',
                      maxWidth: 520,
                    }}>
                      {m.content}
                      <div style={{ fontSize: 10, color: 'var(--ant-color-text-tertiary)', marginTop: 4 }}>
                        #{m.seq} · {rv.name} · {(m.createdAt ?? '').replace('T', ' ').slice(0, 19)}
                      </div>
                    </div>
                  </div>
                )
              })}
              {messages.length === 0 && <Empty description="无消息" image={Empty.PRESENTED_IMAGE_SIMPLE} />}
            </div>
          </>
        )}
      </Drawer>

      {/* 试聊 */}
      <Modal
        title="Agent 试聊" open={chatOpen} onCancel={() => setChatOpen(false)}
        footer={null} width={640} destroyOnClose
      >
        <Space style={{ marginBottom: 10 }} wrap>
          <Select
            showSearch optionFilterProp="label" style={{ width: 280 }}
            placeholder="选择对话型 Agent（REMOTE_MCP）"
            value={chatAgent || undefined}
            onChange={(v) => { setChatAgent(v); setChatSessionId(''); setChatLog([]) }}
            options={agents.map((a) => ({ value: a.agentCode, label: `${a.name}（${a.agentCode}）` }))}
          />
          {chatSessionId && <Tag color="blue">{chatSessionId}</Tag>}
        </Space>
        <div style={{
          height: 260, overflow: 'auto', border: '1px solid var(--ant-color-border)',
          borderRadius: 8, padding: 10, display: 'flex', flexDirection: 'column', gap: 8,
          marginBottom: 10,
        }}>
          {chatLog.length === 0 && (
            <Empty description="发消息开始对话（同会话自动携带多轮上下文）" image={Empty.PRESENTED_IMAGE_SIMPLE} />
          )}
          {chatLog.map((m, i) => {
            const rv = roleView(m.role)
            return (
              <div key={i} style={{
                alignSelf: m.role === 'USER' ? 'flex-end' : 'flex-start',
                maxWidth: '80%', background: m.role === 'USER' ? '#e6f0ff' : '#f5f6fa',
                borderRadius: 10, padding: '8px 12px', fontSize: 13, whiteSpace: 'pre-wrap',
              }}>{m.text}</div>
            )
          })}
        </div>
        <Space.Compact style={{ width: '100%' }}>
          <Input
            placeholder="输入消息…"
            value={chatInput}
            disabled={!chatAgent || chatBusy}
            onChange={(e) => setChatInput(e.target.value)}
            onPressEnter={() => void sendChat()}
          />
          <Button type="primary" icon={<SendOutlined />} loading={chatBusy}
            disabled={!chatAgent || !credsReady} onClick={() => void sendChat()}>
            发送
          </Button>
        </Space.Compact>
        {!credsReady && (
          <div style={{ fontSize: 12, color: 'var(--ant-color-text-tertiary)', marginTop: 6 }}>
            需先在「业务凭证」页配置 AppKey / AppSecret
          </div>
        )}
      </Modal>
    </Card>
  )
}

/** 会话元信息（抽屉顶部） */
function Descriptions_({ row }: { row: AgentSessionRow }) {
  return (
    <div style={{
      fontSize: 12, color: 'var(--ant-color-text-secondary)',
      background: 'var(--ant-color-fill-tertiary, #f5f6fa)', borderRadius: 8, padding: 10,
    }}>
      Agent {row.agentCode}@{row.agentVersion} · {row.messageCount} 条消息 · 状态 {row.status}
    </div>
  )
}
