import { useEffect, useRef, useState } from 'react'
import {
  Alert, App as AntdApp, Button, Card, Col, Descriptions, Drawer, Form, Input, InputNumber,
  Modal, Row, Select, Space, Table, Tabs, Tag, Tooltip,
} from 'antd'
import { RobotOutlined, ThunderboltOutlined } from '@ant-design/icons'
import type { ColumnsType } from 'antd/es/table'
import { gatewayApi } from '../api/gateway'
import type {
  AgentCapabilityView, AgentDetail, AgentDirectoryItem, AgentPage, AgentSummary,
  AgentVersionView, SkillPage,
} from '../api/gateway'
import { hasPerm, useAuthStore } from '../stores/auth'
import { appKeyReady, useCredentialsStore } from '../stores/credentials'

const visibilityText: Record<string, string> = { PUBLIC: '公开', PRIVATE: '私有' }
const versionStatusText: Record<number, string> = { 0: '待审核', 1: '已发布', 2: '已废弃' }
const versionStatusColor: Record<number, string> = { 0: 'gold', 1: 'green', 2: 'default' }

function parseJsonSafe(text: string | null | undefined): any {
  try {
    return JSON.parse(text ?? '') ?? {}
  } catch {
    return {}
  }
}

/** JSON 字段宽松校验：填了就必须是合法 JSON；合法返回原文，非法提示并返回 undefined */
function tryParseJson(text: string, label: string, warning: (msg: string) => void): string | undefined {
  if (!text.trim()) return undefined
  try {
    JSON.parse(text)
    return text
  } catch {
    warning(`${label} 不是合法 JSON`)
    return undefined
  }
}

interface RegisterState {
  tenantId: string
  agentCode: string
  name: string
  description: string
  iconUrl: string
  visibility: 'PRIVATE' | 'PUBLIC'
}

const EMPTY_REGISTER: RegisterState = {
  tenantId: 'admin-console', agentCode: '', name: '', description: '', iconUrl: '',
  visibility: 'PRIVATE',
}

interface VersionState {
  version: string
  runtimeType: 'SANDBOX' | 'REMOTE_MCP'
  bindSkill: string
  bindSkillVersion: string
  remoteServiceName: string
  remoteTool: string
  remoteEndpoint: string
  remoteTimeout: number
  config: string
  changelog: string
  capabilities: string[]
}

const EMPTY_VERSION: VersionState = {
  version: '', runtimeType: 'SANDBOX', bindSkill: '', bindSkillVersion: '',
  remoteServiceName: '', remoteTool: 'run', remoteEndpoint: '', remoteTimeout: 120,
  config: '', changelog: '', capabilities: [],
}

interface RunState {
  open: boolean
  agentCode: string
  instructions: string
  submitting: boolean
  taskId: string
  status: string
  progress: number | null
}

const EMPTY_RUN: RunState = {
  open: false, agentCode: '', instructions: '', submitting: false,
  taskId: '', status: '', progress: null,
}

interface MatchState {
  capabilities: string
  keyword: string
  topK: number
  loading: boolean
  items: {
    agentCode: string; name: string; description: string | null
    defaultVersion: string; score: number; matchedCapabilities: string[]
  }[]
}

const EMPTY_MATCH: MatchState = {
  capabilities: '', keyword: '', topK: 10, loading: false, items: [],
}

interface CapabilityForm {
  capabilityCode: string
  capabilityName: string
  groupName: string
  description: string
  sortNo: number
}

const EMPTY_CAPABILITY: CapabilityForm = {
  capabilityCode: '', capabilityName: '', groupName: '', description: '', sortNo: 0,
}

export default function AgentsPage() {
  const { message, modal } = AntdApp.useApp()
  const session = useAuthStore((state) => state.session)
  const appKey = useCredentialsStore((state) => state.appKey)
  const secret = useCredentialsStore((state) => state.secret)
  const credsReady = appKeyReady({ appKey, secret })
  const perm = (code: string) => hasPerm(session, code)

  const [tab, setTab] = useState('agents')

  const [query, setQuery] = useState({ tenantId: '', agentCode: '' })
  const [list, setList] = useState<AgentPage & { loading?: boolean }>({
    total: 0, pageNo: 1, pageSize: 20, items: [],
  })

  const [registerOpen, setRegisterOpen] = useState(false)
  const [register, setRegister] = useState<RegisterState>(EMPTY_REGISTER)
  const [registerSubmitting, setRegisterSubmitting] = useState(false)

  const [detail, setDetail] = useState<AgentDetail | null>(null)
  const [detailOpen, setDetailOpen] = useState(false)
  const [slaConfig, setSlaConfig] = useState('')
  const [costTag, setCostTag] = useState('')

  const [versionOpen, setVersionOpen] = useState(false)
  const [version, setVersion] = useState<VersionState>(EMPTY_VERSION)
  const [versionSubmitting, setVersionSubmitting] = useState(false)
  const [capabilities, setCapabilities] = useState<AgentCapabilityView[]>([])
  const [skills, setSkills] = useState<{ tenantId: string; skillCode: string; name: string }[]>([])

  const [run, setRun] = useState<RunState>(EMPTY_RUN)
  const runTimerRef = useRef<ReturnType<typeof setInterval> | null>(null)

  const [match, setMatch] = useState<MatchState>(EMPTY_MATCH)
  const [quotaOpen, setQuotaOpen] = useState(false)
  const [quotaForm, setQuotaForm] = useState<{ agentCode: string; qps: number | null;
    dailyLimit: number | null; enabled: boolean }>(
    { agentCode: '', qps: null, dailyLimit: null, enabled: true })

  const [capOpen, setCapOpen] = useState(false)
  const [capForm, setCapForm] = useState<CapabilityForm>(EMPTY_CAPABILITY)
  const [capSubmitting, setCapSubmitting] = useState(false)
  const [capList, setCapList] = useState<AgentCapabilityView[]>([])

  async function load(pageNo = 1, pageSize = 20) {
    setList((prev) => ({ ...prev, loading: true }))
    try {
      setList({
        ...(await gatewayApi.adminListAgents({
          tenantId: query.tenantId.trim() || undefined,
          agentCode: query.agentCode.trim() || undefined,
          pageNo,
          pageSize,
        })),
        pageNo,
        pageSize,
        loading: false,
      })
    } catch (e) {
      message.error((e as Error).message)
      setList((prev) => ({ ...prev, loading: false }))
    }
  }

  async function loadCapabilities() {
    try {
      const page = await gatewayApi.adminListAgentCapabilities(undefined, false)
      setCapList(page.items)
    } catch { /* 字典加载失败容忍 */ }
  }

  useEffect(() => {
    load(1, 20)
    loadCapabilities()
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  /** 试运行轮询：有 taskId 时每 2s 查一次，终态停止（对齐 Skills 页）。 */
  useEffect(() => {
    if (!run.taskId || !run.open) return
    const poll = async () => {
      try {
        const view = await gatewayApi.execution(run.taskId)
        setRun((prev) => ({
          ...prev, status: view.status, progress: view.progress ?? null,
        }))
        if (['SUCCEEDED', 'FAILED', 'CANCELLED'].includes(view.status)) {
          if (runTimerRef.current) clearInterval(runTimerRef.current)
          runTimerRef.current = null
        }
      } catch { /* 轮询失败容忍 */ }
    }
    runTimerRef.current = setInterval(poll, 2000)
    return () => {
      if (runTimerRef.current) clearInterval(runTimerRef.current)
      runTimerRef.current = null
    }
  }, [run.taskId, run.open])

  async function doRegister() {
    if (!register.agentCode.trim() || !register.name.trim()) {
      message.warning('agentCode 与 name 必填')
      return
    }
    setRegisterSubmitting(true)
    try {
      await gatewayApi.adminRegisterAgent(register.tenantId.trim(), {
        agentCode: register.agentCode.trim(),
        name: register.name.trim(),
        description: register.description.trim() || undefined,
        iconUrl: register.iconUrl.trim() || undefined,
        visibility: register.visibility,
      })
      message.success('Agent 已登记')
      setRegisterOpen(false)
      load(1, 20)
    } catch (e) {
      message.error((e as Error).message)
    } finally {
      setRegisterSubmitting(false)
    }
  }

  async function openDetail(row: AgentSummary) {
    try {
      const result = await gatewayApi.adminAgentDetail(row.tenantId, row.agentCode)
      setDetail(result)
      setSlaConfig(result.agent.slaConfig ?? '')
      setCostTag(result.agent.costTag ?? '')
      setDetailOpen(true)
    } catch (e) {
      message.error((e as Error).message)
    }
  }

  async function saveConfig() {
    if (!detail) return
    const sla = tryParseJson(slaConfig, 'SLA 配置', message.warning)
    if (sla === undefined && slaConfig.trim()) return
    const tag = tryParseJson(costTag, '成本标签', message.warning)
    if (tag === undefined && costTag.trim()) return
    try {
      await gatewayApi.adminUpdateAgentConfig(detail.agent.tenantId, detail.agent.agentCode,
        { slaConfig: sla, costTag: tag })
      message.success('SLA / 成本标签已更新（即时生效）')
      setDetail(await gatewayApi.adminAgentDetail(detail.agent.tenantId, detail.agent.agentCode))
    } catch (e) {
      message.error((e as Error).message)
    }
  }

  function openVersionModal() {
    if (!detail) return
    setVersion(EMPTY_VERSION)
    setVersionOpen(true)
    gatewayApi.adminListAgentCapabilities(undefined, true)
      .then((page) => setCapabilities(page.items))
      .catch(() => setCapabilities([]))
    gatewayApi.adminListSkills({ pageNo: 1, pageSize: 100 })
      .then((page: SkillPage) => setSkills(
        page.items
          .filter((s) => s.defaultVersion)
          .map((s) => ({ tenantId: s.tenantId, skillCode: s.skillCode, name: s.name })),
      ))
      .catch(() => setSkills([]))
  }

  async function doRegisterVersion() {
    if (!detail) return
    if (!version.version.trim()) {
      message.warning('version 必填')
      return
    }
    const config = tryParseJson(version.config, '运行配置 config', message.warning)
    if (config === undefined && version.config.trim()) return
    let payload: Parameters<typeof gatewayApi.adminRegisterAgentVersion>[2]
    if (version.runtimeType === 'SANDBOX') {
      if (!version.bindSkill) {
        message.warning('绑定 Skill 必填')
        return
      }
      const [bindTenant, bindCode] = version.bindSkill.split('/')
      if (!bindTenant || !bindCode) {
        message.warning('绑定 Skill 数据异常，请重新选择')
        return
      }
      payload = {
        version: version.version.trim(),
        bindSkillTenant: bindTenant,
        bindSkillCode: bindCode,
        bindSkillVersion: version.bindSkillVersion.trim() || undefined,
        runtimeType: 'SANDBOX',
        config: config,
        changelog: version.changelog.trim() || undefined,
        capabilities: version.capabilities.map((code) => ({ capabilityCode: code })),
      }
    } else {
      if (!version.remoteServiceName.trim() && !version.remoteEndpoint.trim()) {
        message.warning('远程运行时需填 Nacos 服务名或直连地址')
        return
      }
      const runtimeConfig: Record<string, unknown> = {
        serviceName: version.remoteServiceName.trim() || undefined,
        tool: version.remoteTool.trim() || undefined,
        endpointOverride: version.remoteEndpoint.trim() || undefined,
        timeoutMs: version.remoteTimeout * 1000,
      }
      payload = {
        version: version.version.trim(),
        runtimeType: 'REMOTE_MCP',
        config: config ? JSON.stringify({ ...runtimeConfig, ...JSON.parse(config) })
          : JSON.stringify(runtimeConfig),
        changelog: version.changelog.trim() || undefined,
        capabilities: version.capabilities.map((code) => ({ capabilityCode: code })),
      }
    }
    setVersionSubmitting(true)
    try {
      await gatewayApi.adminRegisterAgentVersion(detail.agent.tenantId, detail.agent.agentCode,
        payload)
      message.success('版本已登记（待审核）')
      setVersionOpen(false)
      setDetail(await gatewayApi.adminAgentDetail(detail.agent.tenantId, detail.agent.agentCode))
    } catch (e) {
      message.error((e as Error).message)
    } finally {
      setVersionSubmitting(false)
    }
  }

  async function reviewVersion(row: AgentVersionView, target: 1 | 2) {
    if (!detail) return
    const label = target === 1 ? '审核通过并发布' : '驳回废弃'
    let reason: string | undefined
    if (target === 2) {
      reason = await new Promise<string | undefined>((resolve) => {
        let value = ''
        modal.confirm({
          title: `驳回版本 ${row.version}`,
          content: (
            <Input
              placeholder="驳回原因（留痕）"
              onChange={(e) => { value = e.target.value }}
            />
          ),
          okText: '驳回',
          cancelText: '取消',
          onOk: () => resolve(value.trim() || '未填写原因'),
          onCancel: () => resolve(undefined),
        })
      })
      if (reason === undefined) return
    }
    try {
      await gatewayApi.adminReviewAgentVersion(detail.agent.tenantId, detail.agent.agentCode,
        row.version, target, reason)
      message.success(`版本已${label}`)
      setDetail(await gatewayApi.adminAgentDetail(detail.agent.tenantId, detail.agent.agentCode))
    } catch (e) {
      message.error((e as Error).message)
    }
  }

  async function makeDefault(row: AgentVersionView) {
    if (!detail) return
    const ok = await new Promise<boolean>((resolve) => {
      modal.confirm({
        title: '默认版本切换确认',
        content: `将「${detail.agent.agentCode}」默认版本切换到 ${row.version}？新执行立即解析到目标版本。`,
        okText: '切换',
        cancelText: '取消',
        onOk: () => resolve(true),
        onCancel: () => resolve(false),
      })
    })
    if (!ok) return
    try {
      await gatewayApi.adminSetAgentDefaultVersion(detail.agent.tenantId, detail.agent.agentCode,
        row.version)
      message.success(`默认版本已切换至 ${row.version}`)
      setDetail(await gatewayApi.adminAgentDetail(detail.agent.tenantId, detail.agent.agentCode))
    } catch (e) {
      message.error((e as Error).message)
    }
  }

  async function toggleVisibility(row: AgentSummary) {
    const target = row.visibility === 'PUBLIC' ? 'PRIVATE' : 'PUBLIC'
    const ok = await new Promise<boolean>((resolve) => {
      modal.confirm({
        title: target === 'PUBLIC' ? '上架确认' : '下架确认',
        content: target === 'PUBLIC'
          ? `将「${row.agentCode}」设为 PUBLIC？目录对所有持 AppKey 业务方可见可调。`
          : `将「${row.agentCode}」下架为 PRIVATE？其他租户将不可见不可调。`,
        okText: '确认',
        cancelText: '取消',
        onOk: () => resolve(true),
        onCancel: () => resolve(false),
      })
    })
    if (!ok) return
    try {
      await gatewayApi.adminSetAgentVisibility(row.tenantId, row.agentCode, target)
      message.success(target === 'PUBLIC' ? '已上架' : '已下架')
      load(list.pageNo, list.pageSize)
    } catch (e) {
      message.error((e as Error).message)
    }
  }

  async function doDelete(row: AgentSummary) {
    const ok = await new Promise<boolean>((resolve) => {
      modal.confirm({
        title: '删除 Agent 确认',
        content: `硬删「${row.agentCode}」的元数据与全部版本？历史执行记录保留审计。`,
        okText: '删除',
        okButtonProps: { danger: true },
        cancelText: '取消',
        onOk: () => resolve(true),
        onCancel: () => resolve(false),
      })
    })
    if (!ok) return
    try {
      await gatewayApi.adminDeleteAgent(row.tenantId, row.agentCode)
      message.success('Agent 已删除')
      load(list.pageNo, list.pageSize)
    } catch (e) {
      message.error((e as Error).message)
    }
  }

  async function startRun() {
    if (!run.agentCode) return
    if (!credsReady) {
      message.warning('请先在「业务凭证」页配置 AppKey / AppSecret（试运行走业务面 HMAC）')
      return
    }
    setRun((prev) => ({ ...prev, submitting: true }))
    try {
      const result = await gatewayApi.agentExecute(run.agentCode, {
        clientRequestId: `agent-run-${Date.now()}`,
        instructions: run.instructions.trim() || undefined,
      })
      setRun((prev) => ({ ...prev, taskId: result.taskId, status: result.status, submitting: false }))
    } catch (e) {
      message.error((e as Error).message)
      setRun((prev) => ({ ...prev, submitting: false }))
    }
  }

  async function openQuota(row: AgentSummary) {
    try {
      const quotas = await gatewayApi.listAgentQuotas(row.agentCode)
      const mine = quotas.find((q) => q.agentCode === row.agentCode)
      setQuotaForm({
        agentCode: row.agentCode,
        qps: mine?.qps ?? null,
        dailyLimit: mine?.dailyLimit ?? null,
        enabled: mine ? mine.enabled === 1 : true,
      })
      setQuotaOpen(true)
    } catch (e) {
      message.error((e as Error).message)
    }
  }

  async function saveQuota() {
    try {
      await gatewayApi.upsertAgentQuota(quotaForm.agentCode, {
        qps: quotaForm.qps ?? undefined,
        dailyLimit: quotaForm.dailyLimit ?? undefined,
        enabled: quotaForm.enabled,
      })
      message.success('配额已保存（即时生效）')
      setQuotaOpen(false)
    } catch (e) {
      message.error((e as Error).message)
    }
  }

  async function doMatch() {
    const codes = match.capabilities.split(/[,，\n]/).map((s) => s.trim()).filter(Boolean)
    setMatch((prev) => ({ ...prev, loading: true }))
    try {
      const page = await gatewayApi.agentMatch({
        requireCapabilities: codes.length ? codes : undefined,
        keyword: match.keyword.trim() || undefined,
        topK: match.topK,
      })
      setMatch((prev) => ({ ...prev, items: page.items, loading: false }))
    } catch (e) {
      message.error((e as Error).message)
      setMatch((prev) => ({ ...prev, loading: false }))
    }
  }

  async function doUpsertCapability() {
    if (!capForm.capabilityCode.trim() || !capForm.capabilityName.trim()) {
      message.warning('capabilityCode 与 capabilityName 必填')
      return
    }
    setCapSubmitting(true)
    try {
      await gatewayApi.adminUpsertAgentCapability({
        capabilityCode: capForm.capabilityCode.trim(),
        capabilityName: capForm.capabilityName.trim(),
        groupName: capForm.groupName.trim() || undefined,
        description: capForm.description.trim() || undefined,
        sortNo: capForm.sortNo,
        enabled: 1,
      })
      message.success('能力标签已保存')
      setCapOpen(false)
      loadCapabilities()
    } catch (e) {
      message.error((e as Error).message)
    } finally {
      setCapSubmitting(false)
    }
  }

  async function toggleCapability(row: AgentCapabilityView) {
    try {
      await gatewayApi.adminSetAgentCapabilityStatus(row.capabilityCode, row.enabled !== 1)
      loadCapabilities()
    } catch (e) {
      message.error((e as Error).message)
    }
  }

  // ---- 列定义 ----

  const columns: ColumnsType<AgentSummary> = [
    {
      title: 'Agent', dataIndex: 'agentCode', width: 220,
      render: (_, row) => (
        <Space direction="vertical" size={0}>
          <Space size={6}>
            <RobotOutlined style={{ color: 'var(--ant-color-primary)' }} />
            <a onClick={() => void openDetail(row)}>{row.agentCode}</a>
          </Space>
          <span style={{ fontSize: 12, color: 'var(--ant-color-text-tertiary)' }}>{row.name}</span>
        </Space>
      ),
    },
    { title: '租户', dataIndex: 'tenantId', width: 130 },
    {
      title: '可见性', dataIndex: 'visibility', width: 90,
      render: (v: string) => (
        <Tag color={v === 'PUBLIC' ? 'green' : 'default'}>{visibilityText[v] ?? v}</Tag>
      ),
    },
    {
      title: '默认版本', dataIndex: 'defaultVersion', width: 100,
      render: (v: string | null) => v ?? <Tag color="orange">未发布</Tag>,
    },
    {
      title: '状态', dataIndex: 'status', width: 80,
      render: (s: number) => (
        <Tag color={s === 1 ? 'blue' : 'default'}>{s === 1 ? '启用' : '停用'}</Tag>
      ),
    },
    {
      title: 'SLA 目标', dataIndex: 'slaConfig', width: 150,
      render: (text: string | null) => {
        const sla = parseJsonSafe(text)
        const items: string[] = []
        if (sla.expectDurationSeconds) items.push(`时延 ${sla.expectDurationSeconds}s`)
        if (sla.availability) items.push(`可用 ${sla.availability}`)
        return items.length ? <span style={{ fontSize: 12 }}>{items.join(' · ')}</span>
          : <span style={{ color: 'var(--ant-color-text-tertiary)' }}>-</span>
      },
    },
    {
      title: '成本标签', dataIndex: 'costTag', width: 130,
      render: (text: string | null) => {
        const tag = parseJsonSafe(text)
        return tag.costCenter
          ? <Tag>{String(tag.costCenter)}</Tag>
          : <span style={{ color: 'var(--ant-color-text-tertiary)' }}>-</span>
      },
    },
    { title: '登记人', dataIndex: 'createdBy', width: 110 },
    {
      title: '操作', key: 'actions', width: 220,
      render: (_, row) => (
        <Space size={4} wrap>
          <Button size="small" onClick={() => void openDetail(row)}>详情</Button>
          {perm('agent:publish') && (
            <Button size="small" onClick={() => void toggleVisibility(row)}>
              {row.visibility === 'PUBLIC' ? '下架' : '上架'}
            </Button>
          )}
          {perm('agent:publish') && (
            <Button size="small" onClick={() => void openQuota(row)}>配额</Button>
          )}
          {perm('agent:delete') && (
            <Button size="small" danger onClick={() => void doDelete(row)}>删除</Button>
          )}
        </Space>
      ),
    },
  ]

  const versionColumns: ColumnsType<AgentVersionView> = [
    { title: '版本', dataIndex: 'version', width: 90 },
    {
      title: '运行体', key: 'bind', width: 240,
      render: (_, row) => row.runtimeType === 'REMOTE_MCP' ? (
        <span style={{ fontSize: 12 }}>
          <Tag color="purple">远程 MCP</Tag>
          <span style={{ color: 'var(--ant-color-text-tertiary)' }}>
            {parseJsonSafe(row.config).serviceName ?? parseJsonSafe(row.config).endpointOverride ?? '-'}
          </span>
        </span>
      ) : (
        <span style={{ fontSize: 12 }}>
          {row.bindSkillTenant}/{row.bindSkillCode}
          <span style={{ color: 'var(--ant-color-text-tertiary)' }}>
            @{row.bindSkillVersion ?? '默认版本'}
          </span>
        </span>
      ),
    },
    {
      title: '状态', dataIndex: 'status', width: 90,
      render: (s: number) => <Tag color={versionStatusColor[s]}>{versionStatusText[s] ?? s}</Tag>,
    },
    {
      title: '能力标签', dataIndex: 'capabilities', width: 200,
      render: (caps: AgentCapabilityView[]) => caps?.length
        ? caps.map((c) => <Tag key={c.capabilityCode}>{c.capabilityName}</Tag>)
        : <span style={{ color: 'var(--ant-color-text-tertiary)' }}>-</span>,
    },
    { title: '审核人', dataIndex: 'reviewer', width: 100,
      render: (v: string | null) => v ?? '-' },
    {
      title: '操作', key: 'actions', width: 260,
      render: (_, row) => (
        <Space size={4} wrap>
          {perm('agent:review') && row.status === 0 && (
            <>
              <Button size="small" type="primary"
                onClick={() => void reviewVersion(row, 1)}>通过发布</Button>
              <Button size="small" danger
                onClick={() => void reviewVersion(row, 2)}>驳回</Button>
            </>
          )}
          {perm('agent:review') && row.status === 1 && (
            <Tooltip title="秒级回滚 = 切换默认版本（新执行立即解析到目标版本）">
              <Button size="small" onClick={() => void makeDefault(row)}>设为默认</Button>
            </Tooltip>
          )}
          {perm('agent:review') && row.status === 1 && (
            <Button size="small" onClick={() => void reviewVersion(row, 2)}>废弃</Button>
          )}
        </Space>
      ),
    },
  ]

  return (
    <Card
      title="Agent 管理"
      extra={
        <Button type="primary" disabled={!perm('agent:register')}
          onClick={() => { setRegister(EMPTY_REGISTER); setRegisterOpen(true) }}>
          登记 Agent
        </Button>
      }
    >
      <Tabs
        activeKey={tab}
        onChange={setTab}
        items={[
          {
            key: 'agents',
            label: 'Agent 列表',
            children: (
              <>
                <Space style={{ marginBottom: 12 }} wrap>
                  <Input
                    placeholder="租户"
                    value={query.tenantId}
                    style={{ width: 150 }}
                    onChange={(e) => setQuery({ ...query, tenantId: e.target.value })}
                    onPressEnter={() => load(1, 20)}
                    allowClear
                  />
                  <Input
                    placeholder="Agent 编码"
                    value={query.agentCode}
                    style={{ width: 180 }}
                    onChange={(e) => setQuery({ ...query, agentCode: e.target.value })}
                    onPressEnter={() => load(1, 20)}
                    allowClear
                  />
                  <Button type="primary" onClick={() => load(1, 20)}>查询</Button>
                </Space>
                <Table
                  rowKey={(row) => `${row.tenantId}/${row.agentCode}`}
                  columns={columns}
                  dataSource={list.items}
                  loading={list.loading}
                  size="small"
                  data-testid="agents-table"
                  pagination={{
                    current: list.pageNo, pageSize: list.pageSize, total: list.total,
                    showSizeChanger: true,
                    onChange: (page, size) => load(page, size),
                    showTotal: (total) => `共 ${total} 个 Agent`,
                  }}
                />
              </>
            ),
          },
          {
            key: 'capabilities',
            label: '能力字典',
            children: (
              <>
                <Space style={{ marginBottom: 12 }}>
                  <Button type="primary" disabled={!perm('agent:publish')}
                    onClick={() => { setCapForm(EMPTY_CAPABILITY); setCapOpen(true) }}>
                    新增能力标签
                  </Button>
                  <span style={{ fontSize: 12, color: 'var(--ant-color-text-tertiary)' }}>
                    业务能力标签（决定目录检索与路由），区别于 Skill 的平台资源能力
                    required_abilities（决定沙箱镜像）
                  </span>
                </Space>
                <Table
                  rowKey="capabilityCode"
                  size="small"
                  data-testid="agent-capabilities-table"
                  dataSource={capList}
                  pagination={false}
                  columns={[
                    { title: '编码', dataIndex: 'capabilityCode', width: 180 },
                    { title: '名称', dataIndex: 'capabilityName', width: 160 },
                    { title: '分组', dataIndex: 'groupName', width: 120,
                      render: (v: string | null) => v ?? '-' },
                    { title: '说明', dataIndex: 'description', ellipsis: true,
                      render: (v: string | null) => v ?? '-' },
                    { title: '状态', dataIndex: 'enabled', width: 80,
                      render: (s: number | null) => (
                        <Tag color={s === 1 ? 'green' : 'default'}>
                          {s === 1 ? '启用' : '停用'}
                        </Tag>
                      ) },
                    {
                      title: '操作', key: 'actions', width: 100,
                      render: (_, row) => perm('agent:publish') && (
                        <Button size="small" onClick={() => void toggleCapability(row)}>
                          {row.enabled === 1 ? '停用' : '启用'}
                        </Button>
                      ),
                    },
                  ]}
                />
              </>
            ),
          },
          {
            key: 'routing',
            label: '路由测试',
            children: (
              <>
                <Alert
                  style={{ marginBottom: 12 }}
                  type="info" showIcon
                  message="按能力标签打分路由（命中数 × 权重降序）。业务方调用 POST /api/v1/agents/match 获得同款结果。"
                />
                <Space style={{ marginBottom: 12 }} wrap>
                  <Input
                    placeholder="能力编码（逗号分隔，如 copywriting,data-analysis）"
                    value={match.capabilities}
                    style={{ width: 320 }}
                    onChange={(e) => setMatch({ ...match, capabilities: e.target.value })}
                  />
                  <Input
                    placeholder="名称关键词"
                    value={match.keyword}
                    style={{ width: 160 }}
                    onChange={(e) => setMatch({ ...match, keyword: e.target.value })}
                  />
                  <InputNumber
                    min={1} max={50}
                    value={match.topK}
                    onChange={(v) => setMatch({ ...match, topK: v ?? 10 })}
                    addonBefore="TopK"
                    style={{ width: 130 }}
                  />
                  <Button type="primary" loading={match.loading} onClick={() => void doMatch()}>
                    路由打分
                  </Button>
                </Space>
                <Table
                  rowKey="agentCode"
                  size="small"
                  data-testid="agent-match-table"
                  dataSource={match.items}
                  pagination={false}
                  columns={[
                    { title: 'Agent', dataIndex: 'agentCode', width: 180 },
                    { title: '名称', dataIndex: 'name', width: 160 },
                    { title: '得分', dataIndex: 'score', width: 80 },
                    {
                      title: '命中能力', dataIndex: 'matchedCapabilities', width: 260,
                      render: (caps: string[]) => caps?.length
                        ? caps.map((c) => <Tag key={c} color="blue">{c}</Tag>)
                        : '-',
                    },
                    { title: '默认版本', dataIndex: 'defaultVersion', width: 100 },
                  ]}
                />
              </>
            ),
          },
        ]}
      />

      {/* 登记 Agent */}
      <Modal
        title="登记 Agent"
        open={registerOpen}
        onCancel={() => setRegisterOpen(false)}
        onOk={() => void doRegister()}
        confirmLoading={registerSubmitting}
        okText="登记"
        cancelText="取消"
        destroyOnClose
      >
        <Form layout="vertical">
          <Row gutter={12}>
            <Col span={12}>
              <Form.Item label="归属租户" required>
                <Input value={register.tenantId}
                  onChange={(e) => setRegister({ ...register, tenantId: e.target.value })} />
              </Form.Item>
            </Col>
            <Col span={12}>
              <Form.Item label="Agent 编码" required tooltip="同租户下唯一，如 copywriter-pro">
                <Input value={register.agentCode} placeholder="agent-code"
                  onChange={(e) => setRegister({ ...register, agentCode: e.target.value })} />
              </Form.Item>
            </Col>
          </Row>
          <Form.Item label="名称" required>
            <Input value={register.name}
              onChange={(e) => setRegister({ ...register, name: e.target.value })} />
          </Form.Item>
          <Form.Item label="简介">
            <Input.TextArea rows={2} value={register.description}
              onChange={(e) => setRegister({ ...register, description: e.target.value })} />
          </Form.Item>
          <Row gutter={12}>
            <Col span={12}>
              <Form.Item label="可见性" tooltip="PUBLIC=目录公开（需先有已发布版本）">
                <Select value={register.visibility}
                  onChange={(v) => setRegister({ ...register, visibility: v })}>
                  <Select.Option value="PRIVATE">私有（仅本租户）</Select.Option>
                  <Select.Option value="PUBLIC">公开（目录可见）</Select.Option>
                </Select>
              </Form.Item>
            </Col>
            <Col span={12}>
              <Form.Item label="图标 URL">
                <Input value={register.iconUrl}
                  onChange={(e) => setRegister({ ...register, iconUrl: e.target.value })} />
              </Form.Item>
            </Col>
          </Row>
        </Form>
      </Modal>

      {/* Agent 详情 */}
      <Drawer
        title={`Agent 详情 · ${detail?.agent.agentCode ?? ''}`}
        open={detailOpen}
        width={860}
        onClose={() => setDetailOpen(false)}
        extra={
          detail && perm('agent:register') && (
            <Button type="primary" onClick={openVersionModal}>登记新版本</Button>
          )
        }
      >
        {detail && (
          <>
            <Descriptions size="small" column={2} bordered style={{ marginBottom: 16 }}>
              <Descriptions.Item label="名称">{detail.agent.name}</Descriptions.Item>
              <Descriptions.Item label="租户">{detail.agent.tenantId}</Descriptions.Item>
              <Descriptions.Item label="可见性">
                <Tag color={detail.agent.visibility === 'PUBLIC' ? 'green' : 'default'}>
                  {visibilityText[detail.agent.visibility] ?? detail.agent.visibility}
                </Tag>
              </Descriptions.Item>
              <Descriptions.Item label="默认版本">
                {detail.agent.defaultVersion ?? <Tag color="orange">未发布</Tag>}
              </Descriptions.Item>
              <Descriptions.Item label="简介" span={2}>
                {detail.agent.description ?? '-'}
              </Descriptions.Item>
            </Descriptions>

            {perm('agent:publish') && (
              <Card size="small" title="SLA 与成本标签（即时生效）" style={{ marginBottom: 16 }}>
                <Form layout="vertical">
                  <Form.Item label="SLA 声明（JSON）"
                    tooltip='如 {"expectDurationSeconds":300,"availability":"99.5"}——展示与告警参考，不改变执行超时'>
                    <Input.TextArea rows={2} value={slaConfig}
                      placeholder='{"expectDurationSeconds":300,"availability":"99.5"}'
                      onChange={(e) => setSlaConfig(e.target.value)} />
                  </Form.Item>
                  <Form.Item label="成本标签（JSON）"
                    tooltip='如 {"costCenter":"marketing","owner":"..."}——统计维度，非计费配置'>
                    <Input.TextArea rows={2} value={costTag}
                      placeholder='{"costCenter":"marketing"}'
                      onChange={(e) => setCostTag(e.target.value)} />
                  </Form.Item>
                  <Button onClick={() => void saveConfig()}>保存</Button>
                </Form>
              </Card>
            )}

            <div style={{ display: 'flex', justifyContent: 'space-between', marginBottom: 8 }}>
              <span style={{ fontWeight: 600 }}>版本列表</span>
            </div>
            <Table
              rowKey="version"
              size="small"
              columns={versionColumns}
              dataSource={detail.versions}
              pagination={false}
            />
            <div style={{ marginTop: 16, display: 'flex', gap: 8 }}>
              <Button
                icon={<ThunderboltOutlined />}
                disabled={!credsReady}
                onClick={() => {
                  setRun({ ...EMPTY_RUN, open: true, agentCode: detail.agent.agentCode })
                }}
              >
                试运行（走业务面 HMAC）
              </Button>
              {!credsReady && (
                <span style={{ fontSize: 12, color: 'var(--ant-color-text-tertiary)' }}>
                  需先在「业务凭证」页配置 AppKey / AppSecret
                </span>
              )}
            </div>
          </>
        )}
      </Drawer>

      {/* 登记版本 */}
      <Modal
        title={`登记版本 · ${detail?.agent.agentCode ?? ''}`}
        open={versionOpen}
        onCancel={() => setVersionOpen(false)}
        onOk={() => void doRegisterVersion()}
        confirmLoading={versionSubmitting}
        okText="登记（待审核）"
        cancelText="取消"
        width={640}
        destroyOnClose
      >
        <Form layout="vertical">
          <Row gutter={12}>
            <Col span={8}>
              <Form.Item label="版本号" required tooltip="语义化版本，如 1.0.0">
                <Input value={version.version} placeholder="1.0.0"
                  onChange={(e) => setVersion({ ...version, version: e.target.value })} />
              </Form.Item>
            </Col>
            <Col span={16}>
              <Form.Item label="运行时" required
                tooltip="SANDBOX=平台沙箱执行 Skill 包；REMOTE_MCP=业务服务自持（Nacos 注册发现，MCP 协议调用）">
                <Select value={version.runtimeType}
                  onChange={(v) => setVersion({ ...version, runtimeType: v })}>
                  <Select.Option value="SANDBOX">沙箱（Skill 包）</Select.Option>
                  <Select.Option value="REMOTE_MCP">远程 MCP 服务</Select.Option>
                </Select>
              </Form.Item>
            </Col>
          </Row>
          {version.runtimeType === 'SANDBOX' ? (
            <>
              <Form.Item label="绑定 Skill（运行体）" required
                tooltip="Agent 执行时解析到绑定的 Skill；跨租户绑定要求该 Skill 为 PUBLIC">
                <Select
                  showSearch
                  optionFilterProp="label"
                  value={version.bindSkill || undefined}
                  placeholder="选择已发布版本的 Skill"
                  onChange={(v) => setVersion({ ...version, bindSkill: v })}
                  options={skills.map((s) => ({
                    value: `${s.tenantId}/${s.skillCode}`,
                    label: `${s.name}（${s.tenantId}/${s.skillCode}）`,
                  }))}
                />
              </Form.Item>
              <Form.Item label="绑定 Skill 版本"
                tooltip="留空 = 跟随该 Skill 默认版本（默认版本变更会静默改变本 Agent 行为，审核发布前请注意）">
                <Input value={version.bindSkillVersion} placeholder="留空跟随默认版本"
                  onChange={(e) => setVersion({ ...version, bindSkillVersion: e.target.value })} />
              </Form.Item>
            </>
          ) : (
            <>
              <Alert
                type="info" showIcon style={{ marginBottom: 12 }}
                message="远程 MCP：Agent 由业务服务自持并注册到 Nacos（约定 MCP 端点 = 服务地址 + /mcp），平台按服务名发现健康实例并转发调用；输入约定 {instructions, context}，输出取 content 文本。"
              />
              <Row gutter={12}>
                <Col span={12}>
                  <Form.Item label="Nacos 服务名"
                    tooltip="留空则约定为 mcp-agent-{agentCode}；与直连地址二选一">
                    <Input value={version.remoteServiceName} placeholder="mcp-agent-copywriter"
                      onChange={(e) => setVersion({ ...version, remoteServiceName: e.target.value })} />
                  </Form.Item>
                </Col>
                <Col span={6}>
                  <Form.Item label="MCP 工具名" tooltip="默认 run；留空则取 tools/list 首个">
                    <Input value={version.remoteTool}
                      onChange={(e) => setVersion({ ...version, remoteTool: e.target.value })} />
                  </Form.Item>
                </Col>
                <Col span={6}>
                  <Form.Item label="超时（秒）">
                    <InputNumber min={5} max={3600} style={{ width: '100%' }}
                      value={version.remoteTimeout}
                      onChange={(v) => setVersion({ ...version, remoteTimeout: v ?? 120 })} />
                  </Form.Item>
                </Col>
              </Row>
              <Form.Item label="直连地址（可选，测试用）"
                tooltip="配置后绕过 Nacos 直接调用，如 http://127.0.0.1:8080">
                <Input value={version.remoteEndpoint} placeholder="http://127.0.0.1:8080"
                  onChange={(e) => setVersion({ ...version, remoteEndpoint: e.target.value })} />
              </Form.Item>
            </>
          )}
          <Form.Item label="能力标签" tooltip="决定目录检索与按能力路由打分">
            <Select
              mode="multiple"
              value={version.capabilities}
              placeholder="选择能力标签"
              onChange={(v) => setVersion({ ...version, capabilities: v })}
              options={capabilities.map((c) => ({
                value: c.capabilityCode,
                label: `${c.capabilityName}（${c.capabilityCode}）`,
              }))}
            />
          </Form.Item>
          <Form.Item label="运行配置 config（JSON，可选）"
            tooltip="V3.0 仅存储：为后续阶段的模型偏好 / 工具授权 / 编排引用预留">
            <Input.TextArea rows={2} value={version.config}
              placeholder='{"modelPreference":{"text":"llm-text"}}'
              onChange={(e) => setVersion({ ...version, config: e.target.value })} />
          </Form.Item>
          <Form.Item label="变更说明">
            <Input value={version.changelog}
              onChange={(e) => setVersion({ ...version, changelog: e.target.value })} />
          </Form.Item>
        </Form>
      </Modal>

      {/* 试运行 */}
      <Modal
        title={`试运行 · ${run.agentCode}`}
        open={run.open}
        onCancel={() => setRun(EMPTY_RUN)}
        footer={null}
        width={640}
        destroyOnClose
      >
        <Form layout="vertical">
          <Form.Item label="instructions（自然语言指令）">
            <Input.TextArea rows={4} value={run.instructions}
              onChange={(e) => setRun({ ...run, instructions: e.target.value })} />
          </Form.Item>
          <Button type="primary" loading={run.submitting} disabled={!credsReady || !!run.taskId}
            onClick={() => void startRun()}>
            提交执行
          </Button>
        </Form>
        {run.taskId && (
          <Descriptions size="small" column={1} style={{ marginTop: 16 }} bordered>
            <Descriptions.Item label="taskId">{run.taskId}</Descriptions.Item>
            <Descriptions.Item label="状态">
              <Space>
                <Tag color={run.status === 'SUCCEEDED' ? 'green'
                  : run.status === 'FAILED' ? 'red' : 'blue'}>{run.status}</Tag>
                {run.progress != null && <span>{run.progress}%</span>}
              </Space>
            </Descriptions.Item>
          </Descriptions>
        )}
      </Modal>

      {/* per-Agent 配额 */}
      <Modal
        title={`Agent 配额 · ${quotaForm.agentCode}`}
        open={quotaOpen} onCancel={() => setQuotaOpen(false)}
        onOk={() => void saveQuota()} okText="保存（即时生效）" cancelText="取消" destroyOnClose
      >
        <Form layout="vertical">
          <Form.Item label="QPS" tooltip="Agent 维度每秒调用上限；留空 = 不限（配额链：Key → 租户 → Agent）">
            <InputNumber min={1} style={{ width: '100%' }} value={quotaForm.qps ?? undefined}
              placeholder="不限"
              onChange={(v) => setQuotaForm({ ...quotaForm, qps: v })} />
          </Form.Item>
          <Form.Item label="日调用量" tooltip="Agent 维度每日调用上限；留空 = 不限">
            <InputNumber min={1} style={{ width: '100%' }} value={quotaForm.dailyLimit ?? undefined}
              placeholder="不限"
              onChange={(v) => setQuotaForm({ ...quotaForm, dailyLimit: v })} />
          </Form.Item>
          <Form.Item label="启用">
            <Select value={quotaForm.enabled ? 1 : 0} style={{ width: 120 }}
              onChange={(v) => setQuotaForm({ ...quotaForm, enabled: v === 1 })}>
              <Select.Option value={1}>启用</Select.Option>
              <Select.Option value={0}>停用</Select.Option>
            </Select>
          </Form.Item>
        </Form>
      </Modal>

      {/* 能力标签登记 */}
      <Modal
        title="能力标签"
        open={capOpen}
        onCancel={() => setCapOpen(false)}
        onOk={() => void doUpsertCapability()}
        confirmLoading={capSubmitting}
        okText="保存"
        cancelText="取消"
        destroyOnClose
      >
        <Form layout="vertical">
          <Row gutter={12}>
            <Col span={12}>
              <Form.Item label="编码" required tooltip="如 copywriting / data-analysis">
                <Input value={capForm.capabilityCode}
                  onChange={(e) => setCapForm({ ...capForm, capabilityCode: e.target.value })} />
              </Form.Item>
            </Col>
            <Col span={12}>
              <Form.Item label="名称" required>
                <Input value={capForm.capabilityName}
                  onChange={(e) => setCapForm({ ...capForm, capabilityName: e.target.value })} />
              </Form.Item>
            </Col>
          </Row>
          <Form.Item label="分组">
            <Input value={capForm.groupName} placeholder="如 文档处理 / 数据分析"
              onChange={(e) => setCapForm({ ...capForm, groupName: e.target.value })} />
          </Form.Item>
          <Form.Item label="说明">
            <Input.TextArea rows={2} value={capForm.description}
              onChange={(e) => setCapForm({ ...capForm, description: e.target.value })} />
          </Form.Item>
        </Form>
      </Modal>
    </Card>
  )
}
