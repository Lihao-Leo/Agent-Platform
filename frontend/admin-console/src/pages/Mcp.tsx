import { useEffect, useState } from 'react'
import {
  App as AntdApp, Button, Card, Descriptions, Drawer, Empty, Form, Input, Modal,
  Select, Space, Table, Tag, Tooltip,
} from 'antd'
import { ApiOutlined, PlusOutlined, ReloadOutlined, ThunderboltOutlined } from '@ant-design/icons'
import type { ColumnsType } from 'antd/es/table'
import { gatewayApi } from '../api/gateway'
import type { McpServerRow, McpToolGrantRow, McpToolRow } from '../api/gateway'
import { hasPerm, useAuthStore } from '../stores/auth'

const healthTag = (status: string | null) => {
  if (status === 'UP') return <Tag color="green">UP</Tag>
  if (status === 'DOWN') return <Tag color="red">DOWN</Tag>
  return <Tag>UNKNOWN</Tag>
}

interface RegisterState {
  serverCode: string
  name: string
  description: string
  endpointOverride: string
  nacosServiceName: string
  authType: 'NONE' | 'BEARER' | 'HEADER'
  authHeader: string
  authCredential: string
  tags: string
}

const EMPTY_REGISTER: RegisterState = {
  serverCode: '', name: '', description: '', endpointOverride: '', nacosServiceName: '',
  authType: 'NONE', authHeader: '', authCredential: '', tags: '',
}

export default function McpPage() {
  const { message, modal } = AntdApp.useApp()
  const session = useAuthStore((state) => state.session)
  const perm = (code: string) => hasPerm(session, code)
  const canManage = perm('mcp:manage')

  const [list, setList] = useState<McpServerRow[]>([])
  const [loading, setLoading] = useState(false)
  const [query, setQuery] = useState('')
  const [registerOpen, setRegisterOpen] = useState(false)
  const [form, setForm] = useState<RegisterState>(EMPTY_REGISTER)
  const [submitting, setSubmitting] = useState(false)
  const [toolsOpen, setToolsOpen] = useState(false)
  const [toolsServer, setToolsServer] = useState<McpServerRow | null>(null)
  const [tools, setTools] = useState<McpToolRow[]>([])
  const [grantsOpen, setGrantsOpen] = useState(false)
  const [grants, setGrants] = useState<McpToolGrantRow[]>([])

  async function load() {
    setLoading(true)
    try {
      setList(await gatewayApi.listMcpServers({
        keyword: query.trim() || undefined, pageNo: 1, pageSize: 100,
      }))
    } catch (e) {
      message.error((e as Error).message)
    } finally {
      setLoading(false)
    }
  }

  useEffect(() => { load() /* eslint-disable-line react-hooks/exhaustive-deps */ }, [])

  async function doRegister() {
    if (!form.serverCode.trim() || !form.name.trim()) {
      message.warning('编码与名称必填')
      return
    }
    if (!form.endpointOverride.trim() && !form.nacosServiceName.trim()) {
      message.warning('直连端点与 Nacos 服务名至少填一个')
      return
    }
    const tags = form.tags.trim()
    if (tags) {
      try { JSON.parse(tags) } catch {
        message.warning('tags 不是合法 JSON'); return
      }
    }
    setSubmitting(true)
    try {
      await gatewayApi.registerMcpServer(form.serverCode.trim(), {
        name: form.name.trim(),
        description: form.description.trim() || undefined,
        endpointOverride: form.endpointOverride.trim() || undefined,
        nacosServiceName: form.nacosServiceName.trim() || undefined,
        authType: form.authType,
        authHeader: form.authType === 'HEADER' ? form.authHeader.trim() || undefined : undefined,
        authCredential: form.authCredential.trim() || undefined,
        tags: tags || undefined,
      })
      message.success('已登记（可点「刷新工具」做健康探测与聚合）')
      setRegisterOpen(false)
      load()
    } catch (e) {
      message.error((e as Error).message)
    } finally {
      setSubmitting(false)
    }
  }

  async function refresh(row: McpServerRow) {
    try {
      const result = await gatewayApi.refreshMcpServer(row.serverCode)
      message.success(`健康 ${result.health} · 聚合工具 ${result.tools} 个`)
      load()
    } catch (e) {
      message.error((e as Error).message)
      load()
    }
  }

  async function openTools(row: McpServerRow) {
    setToolsServer(row)
    try {
      setTools(await gatewayApi.mcpServerTools(row.serverCode))
      setToolsOpen(true)
    } catch (e) {
      message.error((e as Error).message)
    }
  }

  async function openGrants() {
    try {
      setGrants(await gatewayApi.listToolGrants(undefined))
      setGrantsOpen(true)
    } catch (e) {
      message.error((e as Error).message)
    }
  }

  const columns: ColumnsType<McpServerRow> = [
    {
      title: 'MCP Server', dataIndex: 'serverCode', width: 240,
      render: (_, row) => (
        <Space direction="vertical" size={0}>
          <Space size={6}>
            <ApiOutlined style={{ color: 'var(--ant-color-primary)' }} />
            <b>{row.serverCode}</b>
          </Space>
          <span style={{ fontSize: 12, color: 'var(--ant-color-text-tertiary)' }}>{row.name}</span>
        </Space>
      ),
    },
    {
      title: '端点', key: 'endpoint', width: 260,
      render: (_, row) => (
        <span style={{ fontSize: 12 }}>
          {row.endpointOverride ?? `Nacos: ${row.nacosServiceName}`}
        </span>
      ),
    },
    {
      title: '健康', dataIndex: 'healthStatus', width: 100,
      render: (v: string | null, row) => (
        <Space size={4}>
          {healthTag(v)}
          {row.lastError && (
            <Tooltip title={row.lastError}>
              <ThunderboltOutlined style={{ color: 'var(--ant-color-error)' }} />
            </Tooltip>
          )}
        </Space>
      ),
    },
    {
      title: '鉴权', dataIndex: 'authType', width: 90,
      render: (v: string, row) => (
        <Tag>{v}{row.hasCredential ? ' 🔑' : ''}</Tag>
      ),
    },
    {
      title: '状态', dataIndex: 'status', width: 80,
      render: (s: number) => <Tag color={s === 1 ? 'blue' : 'default'}>{s === 1 ? '启用' : '停用'}</Tag>,
    },
    {
      title: '操作', key: 'actions', width: 260,
      render: (_, row) => (
        <Space size={4} wrap>
          <Button size="small" icon={<ReloadOutlined />} disabled={!canManage}
            onClick={() => void refresh(row)}>刷新工具</Button>
          <Button size="small" onClick={() => void openTools(row)}>工具</Button>
          {canManage && (
            <Button size="small"
              onClick={async () => {
                await gatewayApi.setMcpServerStatus(row.serverCode,
                  row.status === 1 ? 0 : 1)
                load()
              }}>
              {row.status === 1 ? '停用' : '启用'}
            </Button>
          )}
          {canManage && (
            <Button size="small" danger
              onClick={() => modal.confirm({
                title: '删除 MCP Server',
                content: `删除「${row.serverCode}」及其工具聚合？`,
                okText: '删除', okButtonProps: { danger: true }, cancelText: '取消',
                onOk: async () => {
                  await gatewayApi.deleteMcpServer(row.serverCode)
                  load()
                },
              })}>删除</Button>
          )}
        </Space>
      ),
    },
  ]

  return (
    <Card
      title="MCP 注册中心"
      extra={
        <Space>
          <Button icon={<ApiOutlined />} disabled={!canManage} onClick={() => void openGrants()}>
            工具授权
          </Button>
          <Button type="primary" icon={<PlusOutlined />} disabled={!canManage}
            onClick={() => { setForm(EMPTY_REGISTER); setRegisterOpen(true) }}>
            登记 MCP Server
          </Button>
        </Space>
      }
    >
      <Space style={{ marginBottom: 12 }} wrap>
        <Input
          placeholder="编码 / 名称"
          value={query}
          style={{ width: 220 }}
          onChange={(e) => setQuery(e.target.value)}
          onPressEnter={load}
          allowClear
        />
        <Button type="primary" onClick={load}>查询</Button>
        <span style={{ fontSize: 12, color: 'var(--ant-color-text-tertiary)' }}>
          业务级 MCP 注册：目录 / 健康探测 / 工具聚合 / per-Agent 授权（Nacos 管实例发现，平台管治理）
        </span>
      </Space>
      <Table
        rowKey="serverCode"
        columns={columns}
        dataSource={list}
        loading={loading}
        size="small"
        data-testid="mcp-table"
        pagination={{ pageSize: 20, showTotal: (t) => `共 ${t} 台` }}
        locale={{ emptyText: <Empty description="暂无 MCP Server，点右上角登记" image={Empty.PRESENTED_IMAGE_SIMPLE} /> }}
      />

      {/* 登记 */}
      <Modal
        title="登记 MCP Server" open={registerOpen} onCancel={() => setRegisterOpen(false)}
        onOk={() => void doRegister()} confirmLoading={submitting}
        okText="登记" cancelText="取消" width={640} destroyOnClose
      >
        <Form layout="vertical">
          <Form.Item label="编码" required tooltip="唯一，编排/授权引用主体，如 erp-mcp">
            <Input value={form.serverCode}
              onChange={(e) => setForm({ ...form, serverCode: e.target.value })} />
          </Form.Item>
          <Form.Item label="名称" required>
            <Input value={form.name}
              onChange={(e) => setForm({ ...form, name: e.target.value })} />
          </Form.Item>
          <Form.Item label="能力描述">
            <Input.TextArea rows={2} value={form.description}
              onChange={(e) => setForm({ ...form, description: e.target.value })} />
          </Form.Item>
          <Form.Item label="标签（JSON 数组，可选）" tooltip='如 ["erp","inventory"]'>
            <Input value={form.tags} placeholder='["erp"]'
              onChange={(e) => setForm({ ...form, tags: e.target.value })} />
          </Form.Item>
          <Form.Item label="直连端点（本地/测试）" tooltip="如 http://127.0.0.1:8080/mcp；与 Nacos 服务名二选一">
            <Input value={form.endpointOverride}
              onChange={(e) => setForm({ ...form, endpointOverride: e.target.value })} />
          </Form.Item>
          <Form.Item label="Nacos 服务名（生产推荐）" tooltip="服务地址 + /mcp 为约定端点">
            <Input value={form.nacosServiceName} placeholder="mcp-agent-erp"
              onChange={(e) => setForm({ ...form, nacosServiceName: e.target.value })} />
          </Form.Item>
          <Form.Item label="鉴权" tooltip="凭据 AES 加密存储，调用时注入请求头（凭据永不下发沙箱/包）">
            <Space wrap>
              <Select value={form.authType} style={{ width: 110 }}
                onChange={(v) => setForm({ ...form, authType: v })}>
                <Select.Option value="NONE">无</Select.Option>
                <Select.Option value="BEARER">Bearer</Select.Option>
                <Select.Option value="HEADER">自定义 Header</Select.Option>
              </Select>
              {form.authType === 'HEADER' && (
                <Input placeholder="Header 名（如 X-Api-Key）" value={form.authHeader}
                  style={{ width: 180 }}
                  onChange={(e) => setForm({ ...form, authHeader: e.target.value })} />
              )}
              {form.authType !== 'NONE' && (
                <Input.Password placeholder="凭据" value={form.authCredential}
                  style={{ width: 220 }}
                  onChange={(e) => setForm({ ...form, authCredential: e.target.value })} />
              )}
            </Space>
          </Form.Item>
        </Form>
      </Modal>

      {/* 工具聚合 */}
      <Drawer
        title={`工具聚合 · ${toolsServer?.serverCode ?? ''}`}
        open={toolsOpen} width={640}
        onClose={() => setToolsOpen(false)}
        extra={
          <Button size="small" icon={<ReloadOutlined />} disabled={!canManage}
            onClick={async () => {
              if (!toolsServer) return
              try {
                const r = await gatewayApi.refreshMcpServer(toolsServer.serverCode)
                message.success(`健康 ${r.health} · ${r.tools} 个工具`)
                setTools(await gatewayApi.mcpServerTools(toolsServer.serverCode))
              } catch (e) {
                message.error((e as Error).message)
              }
            }}>刷新</Button>
        }
      >
        <Table
          rowKey="toolName" size="small" dataSource={tools}
          pagination={false}
          columns={[
            { title: '工具', dataIndex: 'toolName', width: 180 },
            { title: '描述', dataIndex: 'description', ellipsis: true },
            {
              title: '入参 Schema', dataIndex: 'inputSchema', width: 110,
              render: (v: string) => v
                ? <Button size="small" type="link" onClick={() => modal.info({
                    title: '入参 JSON Schema', content: <pre style={{ maxHeight: 400, overflow: 'auto' }}>{v}</pre>,
                  })}>查看</Button> : '-',
            },
            { title: '状态', dataIndex: 'enabled', width: 70,
              render: (v: number) => <Tag color={v === 1 ? 'green' : 'default'}>{v === 1 ? '可用' : '停用'}</Tag> },
          ]}
          locale={{ emptyText: <Empty description="尚未聚合（点右上角刷新）" image={Empty.PRESENTED_IMAGE_SIMPLE} /> }}
        />
        {toolsServer && (
          <Descriptions size="small" column={1} bordered style={{ marginTop: 12 }}>
            <Descriptions.Item label="端点">
              {toolsServer.endpointOverride ?? `Nacos: ${toolsServer.nacosServiceName}`}
            </Descriptions.Item>
            <Descriptions.Item label="描述">{toolsServer.description ?? '-'}</Descriptions.Item>
          </Descriptions>
        )}
      </Drawer>

      {/* 工具授权 */}
      <Drawer
        title="per-Agent 工具授权"
        open={grantsOpen} width={720}
        onClose={() => setGrantsOpen(false)}
      >
        <Space style={{ marginBottom: 12 }} wrap>
          <Button size="small" type="primary" disabled={!canManage}
            onClick={() => {
              let value = { tenantId: 'admin-console', agentCode: '', version: '', serverCode: '', toolName: '' }
              modal.confirm({
                title: '新增授权',
                content: (
                  <Form layout="vertical">
                    <Form.Item label="Agent 编码"><Input onChange={(e) => { value.agentCode = e.target.value }} /></Form.Item>
                    <Form.Item label="版本"><Input onChange={(e) => { value.version = e.target.value }} /></Form.Item>
                    <Form.Item label="MCP Server 编码"><Input onChange={(e) => { value.serverCode = e.target.value }} /></Form.Item>
                    <Form.Item label="工具名"><Input onChange={(e) => { value.toolName = e.target.value }} /></Form.Item>
                  </Form>
                ),
                okText: '授权', cancelText: '取消',
                onOk: async () => {
                  try {
                    await gatewayApi.grantTool({ ...value, tenantId: 'admin-console' })
                    message.success('已授权')
                    setGrants(await gatewayApi.listToolGrants(undefined))
                  } catch (e) {
                    message.error((e as Error).message)
                  }
                },
              })
            }}>新增授权</Button>
          <span style={{ fontSize: 12, color: 'var(--ant-color-text-tertiary)' }}>
            未授权的 Agent 经沙箱 toolset 调用 MCP 工具将被网关 403
          </span>
        </Space>
        <Table
          rowKey="id" size="small" dataSource={grants}
          pagination={{ pageSize: 10 }}
          columns={[
            { title: 'Agent', dataIndex: 'agentCode', width: 180 },
            { title: '版本', dataIndex: 'version', width: 80 },
            { title: 'MCP Server', dataIndex: 'serverCode', width: 160 },
            { title: '工具', dataIndex: 'toolName', width: 160 },
            { title: '授权人', dataIndex: 'grantedBy', width: 90 },
            {
              title: '', key: 'actions', width: 70,
              render: (_, row) => canManage && (
                <Button size="small" danger
                  onClick={async () => {
                    await gatewayApi.revokeToolGrant(row.id)
                    setGrants(await gatewayApi.listToolGrants(undefined))
                  }}>撤销</Button>
              ),
            },
          ]}
          locale={{ emptyText: <Empty description="暂无授权" image={Empty.PRESENTED_IMAGE_SIMPLE} /> }}
        />
      </Drawer>
    </Card>
  )
}
