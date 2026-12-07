import { useEffect, useState } from 'react'
import {
  Alert, App as AntdApp, Button, Card, Drawer, Empty, Form, Input, InputNumber, Modal,
  Select, Space, Statistic, Table, Tag,
} from 'antd'
import { DeleteOutlined, ExperimentOutlined, PlayCircleOutlined, PlusOutlined } from '@ant-design/icons'
import type { ColumnsType } from 'antd/es/table'
import { gatewayApi } from '../api/gateway'
import type { AgentSummary } from '../api/gateway'
import { hasPerm, useAuthStore } from '../stores/auth'

interface Dataset {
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
}

interface EvalCaseRow {
  id: number
  name: string
  sortNo: number
  input: string
  expected: string | null
  scoringType: string
  enabled: number
}

interface EvalRunRow {
  runId: string
  datasetCode: string
  targetAgentCode: string
  targetVersion: string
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
}

interface CaseResultRow {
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

const runStatusTag = (s: string) => {
  const color = s === 'SUCCEEDED' ? 'green' : s === 'PARTIAL' ? 'orange'
    : s === 'FAILED' ? 'red' : s === 'RUNNING' ? 'blue' : 'default'
  return <Tag color={color}>{s}</Tag>
}

const caseStatusTag = (s: string) => {
  const color = s === 'PASSED' ? 'green' : s === 'FAILED' ? 'red'
    : s === 'ERROR' ? 'volcano' : s === 'RUNNING' ? 'blue' : 'default'
  return <Tag color={color}>{s}</Tag>
}

const EMPTY_DATASET = { datasetCode: '', name: '', description: '', targetAgentCode: '',
  judgeAlias: '', passThreshold: 60, gateEnabled: false, minPassRate: 80 }

export default function EvalsPage() {
  const { message, modal } = AntdApp.useApp()
  const session = useAuthStore((state) => state.session)
  const perm = (code: string) => hasPerm(session, code)
  const canManage = perm('eval:manage')

  const [datasets, setDatasets] = useState<Dataset[]>([])
  const [current, setCurrent] = useState<Dataset | null>(null)
  const [cases, setCases] = useState<EvalCaseRow[]>([])
  const [runs, setRuns] = useState<EvalRunRow[]>([])
  const [loading, setLoading] = useState(false)

  const [dsOpen, setDsOpen] = useState(false)
  const [dsForm, setDsForm] = useState<typeof EMPTY_DATASET>(EMPTY_DATASET)
  const [caseOpen, setCaseOpen] = useState(false)
  const [caseForm, setCaseForm] = useState<{ id: number | null; name: string; input: string;
    expected: string; scoringType: string; sortNo: number; enabled: boolean }>(
    { id: null, name: '', input: '', expected: '', scoringType: 'CONTAINS_ALL', sortNo: 0, enabled: true })
  const [runOpen, setRunOpen] = useState(false)
  const [runForm, setRunForm] = useState<{ targetVersion: string; concurrency: number; timeoutSec: number }>(
    { targetVersion: '', concurrency: 3, timeoutSec: 60 })
  const [runDetail, setRunDetail] = useState<EvalRunRow | null>(null)
  const [caseResults, setCaseResults] = useState<CaseResultRow[]>([])
  const [polling, setPolling] = useState<string | null>(null)

  async function loadDatasets() {
    try {
      const r = await gatewayApi.listEvalDatasets({ keyword: '', pageNo: 1, pageSize: 100 })
      setDatasets(r.rows as Dataset[])
    } catch (e) {
      message.error((e as Error).message)
    }
  }

  async function loadAll(currentCode?: string) {
    await loadDatasets()
    const code = currentCode ?? current?.datasetCode
    if (code) await selectDataset(code, false)
  }

  async function selectDataset(code: string, reset = true) {
    const ds = datasets.find((d) => d.datasetCode === code) ?? null
    if (reset && ds) setCurrent(ds)
    try {
      setCases(await gatewayApi.evalCases(code))
      const runsPage = await gatewayApi.listEvalRuns(code, undefined, 1, 20)
      setRuns(runsPage.rows as EvalRunRow[])
    } catch (e) {
      message.error((e as Error).message)
    }
  }

  const [globalRuns, setGlobalRuns] = useState<EvalRunRow[]>([])

  useEffect(() => {
    loadDatasets()
    // 全局运行数据（跨评测集汇总）
    gatewayApi.listEvalRuns(undefined, undefined, 1, 100)
      .then((r) => setGlobalRuns(r.rows as EvalRunRow[]))
      .catch(() => {})
  }, [])

  // 运行中轮询
  useEffect(() => {
    if (!polling) return
    const t = setInterval(async () => {
      try {
        const view = await gatewayApi.evalRunDetail(polling)
        if (view.status !== 'RUNNING') {
          setPolling(null)
          setRunDetail(view)
          if (current) void selectDataset(current.datasetCode, false)
          message.info(`评测完成：${view.status}，通过率 ${view.passRate ?? '-'}%`)
        } else {
          setRunDetail(view)
        }
      } catch { /* 轮询失败容忍 */ }
    }, 1500)
    return () => clearInterval(t)
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [polling])

  async function doSaveDataset() {
    if (!dsForm.datasetCode.trim() || !dsForm.name.trim() || !dsForm.targetAgentCode.trim()) {
      message.warning('编码/名称/目标 Agent 必填')
      return
    }
    try {
      await gatewayApi.saveEvalDataset(dsForm.datasetCode.trim(), {
        name: dsForm.name.trim(),
        description: dsForm.description.trim() || undefined,
        targetAgentCode: dsForm.targetAgentCode.trim(),
        judgeAlias: dsForm.judgeAlias.trim() || undefined,
        passThreshold: dsForm.passThreshold,
        gateEnabled: dsForm.gateEnabled,
        minPassRate: dsForm.minPassRate,
      })
      message.success('评测集已保存')
      setDsOpen(false)
      loadDatasets()
    } catch (e) {
      message.error((e as Error).message)
    }
  }

  async function doSaveCase() {
    if (!current) return
    if (!caseForm.name.trim() || !caseForm.input.trim()) {
      message.warning('用例名与输入必填')
      return
    }
    const expected = caseForm.expected.trim()
    if (expected) {
      try { JSON.parse(expected) } catch {
        message.warning('expected 不是合法 JSON'); return
      }
    }
    try {
      await gatewayApi.saveEvalCase(current.datasetCode, caseForm.id ?? undefined, {
        name: caseForm.name.trim(),
        sortNo: caseForm.sortNo,
        input: caseForm.input.trim(),
        expected: expected || undefined,
        scoringType: caseForm.scoringType,
        enabled: caseForm.enabled ? 1 : 0,
      })
      message.success('用例已保存')
      setCaseOpen(false)
      setCases(await gatewayApi.evalCases(current.datasetCode))
    } catch (e) {
      message.error((e as Error).message)
    }
  }

  async function doRun() {
    if (!current) return
    try {
      const view = await gatewayApi.startEvalRun(current.datasetCode, {
        targetVersion: runForm.targetVersion.trim() || undefined,
        concurrency: runForm.concurrency,
        timeoutMs: runForm.timeoutSec * 1000,
      })
      message.success(`评测已触发：${view.runId}`)
      setRunOpen(false)
      setRunDetail(view)
      setPolling(view.runId)
      const runsPage = await gatewayApi.listEvalRuns(current.datasetCode, undefined, 1, 20)
      setRuns(runsPage.rows as EvalRunRow[])
    } catch (e) {
      message.error((e as Error).message)
    }
  }

  async function openRunDetail(row: EvalRunRow) {
    try {
      setRunDetail(await gatewayApi.evalRunDetail(row.runId))
      setCaseResults(await gatewayApi.evalRunCases(row.runId))
    } catch (e) {
      message.error((e as Error).message)
    }
  }

  const caseColumns: ColumnsType<EvalCaseRow> = [
    { title: '用例', dataIndex: 'name', width: 160 },
    { title: '输入', dataIndex: 'input', ellipsis: true },
    {
      title: '评分', dataIndex: 'scoringType', width: 120,
      render: (v: string) => <Tag>{v}</Tag>,
    },
    {
      title: '状态', dataIndex: 'enabled', width: 70,
      render: (v: number) => <Tag color={v === 1 ? 'green' : 'default'}>{v === 1 ? '启用' : '跳过'}</Tag>,
    },
    {
      title: '', key: 'a', width: 130,
      render: (_, row) => canManage && (
        <Space size={4}>
          <Button size="small" type="link" onClick={() => {
            setCaseForm({ id: row.id, name: row.name, input: row.input,
              expected: row.expected ?? '', scoringType: row.scoringType,
              sortNo: row.sortNo, enabled: row.enabled === 1 })
            setCaseOpen(true)
          }}>编辑</Button>
          <Button size="small" type="link" danger onClick={() => modal.confirm({
            title: '删除用例', content: `删除「${row.name}」？`,
            okText: '删除', okButtonProps: { danger: true }, cancelText: '取消',
            onOk: async () => {
              await gatewayApi.deleteEvalCase(current!.datasetCode, row.id)
              setCases(await gatewayApi.evalCases(current!.datasetCode))
            },
          })}>删除</Button>
        </Space>
      ),
    },
  ]

  const runColumns: ColumnsType<EvalRunRow> = [
    { title: '运行', dataIndex: 'runId', width: 200, ellipsis: true,
      render: (v: string, row) => <a onClick={() => void openRunDetail(row)}>{v}</a> },
    { title: '被测', dataIndex: 'targetAgentCode', width: 160 },
    { title: '版本', dataIndex: 'targetVersion', width: 70 },
    { title: '状态', dataIndex: 'status', width: 100, render: runStatusTag },
    { title: '通过', dataIndex: 'passed', width: 60 },
    { title: '失败', dataIndex: 'failed', width: 60 },
    { title: '错误', dataIndex: 'errorCount', width: 60 },
    { title: '通过率', dataIndex: 'passRate', width: 80,
      render: (v: number | null) => v == null ? '-' : `${v}%` },
    { title: '时间', dataIndex: 'createdAt', width: 150,
      render: (v: string | null) => (v ?? '').replace('T', ' ').slice(0, 19) },
  ]

  return (
    <Card
      title="评测中心"
      extra={
        <Button type="primary" icon={<PlusOutlined />} disabled={!canManage}
          onClick={() => { setDsForm(EMPTY_DATASET); setDsOpen(true) }}>
          新建评测集
        </Button>
      }
    >
      {globalRuns.length > 0 && (() => {
        const terminal = globalRuns.filter((r) => r.status !== 'RUNNING')
        const totalRun = terminal.length
        const avgRate = totalRun > 0
          ? Math.round(terminal.reduce((s, r) => s + (r.passRate ?? 0), 0) / totalRun)
          : null
        const uniqueAgents = new Set(globalRuns.map((r) => r.targetAgentCode)).size
        return (
          <div style={{ display: 'flex', gap: 32, marginBottom: 16, padding: '12px 16px',
            background: 'var(--ant-color-fill-tertiary, #f5f6fa)', borderRadius: 8 }}>
            <Statistic title="评测运行" value={globalRuns.length} />
            <Statistic title="已完成" value={totalRun} />
            <Statistic title="被测 Agent" value={uniqueAgents} />
            <Statistic title="平均通过率" value={avgRate ?? '-'}
              suffix={avgRate != null ? '%' : ''}
              valueStyle={{ color: avgRate != null && avgRate >= 80 ? '#12b76a'
                : avgRate != null && avgRate >= 50 ? '#f79009' : '#f04438' }} />
          </div>
        )
      })()}

      <Table
        rowKey="datasetCode"
        size="small"
        data-testid="eval-datasets-table"
        dataSource={datasets}
        loading={loading}
        pagination={false}
        onRow={(row) => ({ onClick: () => void selectDataset(row.datasetCode),
          style: { cursor: 'pointer',
            background: current?.datasetCode === row.datasetCode
              ? 'var(--ant-color-primary-bg, #e6f0ff)' : undefined } })}
        columns={[
          {
            title: '评测集', dataIndex: 'datasetCode', width: 240,
            render: (_, row) => (
              <Space direction="vertical" size={0}>
                <Space size={6}>
                  <ExperimentOutlined style={{ color: 'var(--ant-color-primary)' }} />
                  <b>{row.name}</b>
                  {row.gateEnabled === 1 && <Tag color="purple">发布门禁 ≥{row.minPassRate}%</Tag>}
                </Space>
                <span style={{ fontSize: 11, color: 'var(--ant-color-text-tertiary)' }}>
                  {row.datasetCode} → {row.targetAgentCode}
                </span>
              </Space>
            ),
          },
          {
            title: '判分', dataIndex: 'judgeAlias', width: 120,
            render: (v: string | null) => v ?? 'llm-text（默认）',
          },
          { title: '状态', dataIndex: 'status', width: 80,
            render: (s: number) => <Tag color={s === 1 ? 'green' : 'default'}>{s === 1 ? '启用' : '停用'}</Tag> },
          {
            title: '操作', key: 'a', width: 200,
            render: (_, row) => (
              <Space size={4} wrap>
                {canManage && (
                  <>
                    <Button size="small" type="link" onClick={(e) => {
                      e.stopPropagation()
                      setDsForm({
                        datasetCode: row.datasetCode, name: row.name,
                        description: row.description ?? '', targetAgentCode: row.targetAgentCode,
                        judgeAlias: row.judgeAlias ?? '', passThreshold: row.passThreshold,
                        gateEnabled: row.gateEnabled === 1, minPassRate: row.minPassRate,
                      })
                      setDsOpen(true)
                    }}>编辑</Button>
                    <Button size="small" type="link" danger onClick={(e) => {
                      e.stopPropagation()
                      modal.confirm({
                        title: '删除评测集', content: `删除「${row.datasetCode}」及其全部用例？`,
                        okText: '删除', okButtonProps: { danger: true }, cancelText: '取消',
                        onOk: async () => {
                          await gatewayApi.deleteEvalDataset(row.datasetCode)
                          if (current?.datasetCode === row.datasetCode) setCurrent(null)
                          loadDatasets()
                        },
                      })
                    }}>删除</Button>
                  </>
                )}
                <Button size="small" type="link" onClick={(e) => {
                  e.stopPropagation()
                  void selectDataset(row.datasetCode)
                }}>查看</Button>
              </Space>
            ),
          },
        ]}
        locale={{ emptyText: <Empty description="暂无评测集" image={Empty.PRESENTED_IMAGE_SIMPLE} /> }}
      />

      {current && (
        <div style={{ marginTop: 16 }}>
          <Space style={{ marginBottom: 10 }} wrap>
            <Button size="small" type="primary" icon={<PlayCircleOutlined />} disabled={!canManage}
              onClick={() => { setRunForm({ targetVersion: runs[0]?.targetVersion ?? '', concurrency: 3, timeoutSec: 60 }); setRunOpen(true) }}>
              发起评测
            </Button>
            <span style={{ fontSize: 12, color: 'var(--ant-color-text-tertiary)' }}>
              被测 {current.targetAgentCode} · 判分 {current.judgeAlias ?? 'llm-text'} ·
              LLM 阈值 {current.passThreshold} 分
              {current.gateEnabled === 1 && ` · 门禁 ≥${current.minPassRate}%`}
            </span>
          </Space>

          <div style={{ marginBottom: 12 }}>
            <Space size={24}>
              <Statistic title="用例数" value={cases.length} />
              <Statistic title="最近通过率" value={runs[0]?.passRate ?? '-'}
                suffix={runs[0]?.passRate != null ? '%' : ''} precision={0} />
              <Statistic title="最近平均分" value={runs[0]?.avgScore ?? '-'} />
            </Space>
          </div>

          <div style={{ fontSize: 13, fontWeight: 600, marginBottom: 6 }}>评测用例</div>
          <Table
            rowKey="id" size="small" columns={caseColumns} dataSource={cases}
            pagination={false}
            locale={{ emptyText: <Empty description="无用例，点上方按钮添加" image={Empty.PRESENTED_IMAGE_SIMPLE} /> }}
          />

          <div style={{ fontSize: 13, fontWeight: 600, margin: '14px 0 6px' }}>运行历史</div>
          <Table
            rowKey="runId" size="small" columns={runColumns} dataSource={runs}
            pagination={{ pageSize: 10 }}
            locale={{ emptyText: <Empty description="暂无运行" image={Empty.PRESENTED_IMAGE_SIMPLE} /> }}
          />
        </div>
      )}

      {/* 新建/编辑评测集 */}
      <Modal
        title={dsForm.datasetCode && datasets.some((d) => d.datasetCode === dsForm.datasetCode)
          ? `编辑评测集 · ${dsForm.datasetCode}` : '新建评测集'}
        open={dsOpen} onCancel={() => setDsOpen(false)} onOk={() => void doSaveDataset()}
        okText="保存" cancelText="取消" width={640} destroyOnClose
      >
        <Form layout="vertical">
          <Form.Item label="编码" required>
            <Input value={dsForm.datasetCode} disabled={datasets.some((d) => d.datasetCode === dsForm.datasetCode)}
              onChange={(e) => setDsForm({ ...dsForm, datasetCode: e.target.value })} />
          </Form.Item>
          <Form.Item label="名称" required>
            <Input value={dsForm.name} onChange={(e) => setDsForm({ ...dsForm, name: e.target.value })} />
          </Form.Item>
          <Form.Item label="描述">
            <Input.TextArea rows={2} value={dsForm.description}
              onChange={(e) => setDsForm({ ...dsForm, description: e.target.value })} />
          </Form.Item>
          <Form.Item label="目标 Agent 编码" required tooltip="被测 Agent（目录中需已存在）">
            <Input value={dsForm.targetAgentCode}
              onChange={(e) => setDsForm({ ...dsForm, targetAgentCode: e.target.value })} />
          </Form.Item>
          <Form.Item label="LLM 判分模型 alias（可选）" tooltip="LLM_JUDGE 用例的判分模型；留空 = llm-text">
            <Input value={dsForm.judgeAlias}
              onChange={(e) => setDsForm({ ...dsForm, judgeAlias: e.target.value })} />
          </Form.Item>
          <Space wrap>
            <Form.Item label="LLM 通过阈值（分）">
              <InputNumber min={0} max={100} value={dsForm.passThreshold}
                onChange={(v) => setDsForm({ ...dsForm, passThreshold: v ?? 60 })} />
            </Form.Item>
            <Form.Item label="发布门禁">
              <Select value={dsForm.gateEnabled ? 1 : 0} style={{ width: 100 }}
                onChange={(v) => setDsForm({ ...dsForm, gateEnabled: v === 1 })}>
                <Select.Option value={1}>开启</Select.Option>
                <Select.Option value={0}>关闭</Select.Option>
              </Select>
            </Form.Item>
            <Form.Item label="门禁最低通过率 %">
              <InputNumber min={0} max={100} value={dsForm.minPassRate}
                onChange={(v) => setDsForm({ ...dsForm, minPassRate: v ?? 80 })} />
            </Form.Item>
          </Space>
        </Form>
      </Modal>

      {/* 用例编辑 */}
      <Modal
        title={caseForm.id ? '编辑用例' : '新增用例'}
        open={caseOpen} onCancel={() => setCaseOpen(false)} onOk={() => void doSaveCase()}
        okText="保存" cancelText="取消" width={640} destroyOnClose
      >
        <Form layout="vertical">
          <Form.Item label="用例名" required>
            <Input value={caseForm.name} onChange={(e) => setCaseForm({ ...caseForm, name: e.target.value })} />
          </Form.Item>
          <Form.Item label="输入（用户消息/指令）" required>
            <Input.TextArea rows={2} value={caseForm.input}
              onChange={(e) => setCaseForm({ ...caseForm, input: e.target.value })} />
          </Form.Item>
          <Form.Item label="评分方式" required>
            <Select value={caseForm.scoringType}
              onChange={(v) => setCaseForm({ ...caseForm, scoringType: v })}>
              <Select.Option value="CONTAINS_ALL">包含全部关键词</Select.Option>
              <Select.Option value="CONTAINS_ANY">包含任一关键词</Select.Option>
              <Select.Option value="REGEX">正则匹配</Select.Option>
              <Select.Option value="LLM_JUDGE">LLM 评审</Select.Option>
            </Select>
          </Form.Item>
          <Form.Item label="期望（JSON）" required
            tooltip='CONTAINS 类: {"keywords":["a","b"]}；REGEX: {"pattern":"..."}；LLM_JUDGE: {"rubric":"评分标准","reference":"参考答案"}'>
            <Input.TextArea rows={3} value={caseForm.expected}
              onChange={(e) => setCaseForm({ ...caseForm, expected: e.target.value })} />
          </Form.Item>
          <Form.Item label="排序">
            <InputNumber min={0} value={caseForm.sortNo}
              onChange={(v) => setCaseForm({ ...caseForm, sortNo: v ?? 0 })} />
          </Form.Item>
        </Form>
      </Modal>

      {/* 发起评测 */}
      <Modal
        title={`发起评测 · ${current?.datasetCode ?? ''}`}
        open={runOpen} onCancel={() => setRunOpen(false)} onOk={() => void doRun()}
        okText="运行" cancelText="取消" destroyOnClose
      >
        <Form layout="vertical">
          <Form.Item label="被测版本（可选）" tooltip="留空 = Agent 当前默认版本">
            <Input value={runForm.targetVersion} placeholder="1.0.0"
              onChange={(e) => setRunForm({ ...runForm, targetVersion: e.target.value })} />
          </Form.Item>
          <Form.Item label="并发度">
            <InputNumber min={1} max={8} value={runForm.concurrency}
              onChange={(v) => setRunForm({ ...runForm, concurrency: v ?? 3 })} />
          </Form.Item>
          <Form.Item label="单用例超时（秒）">
            <InputNumber min={5} max={600} value={runForm.timeoutSec}
              onChange={(v) => setRunForm({ ...runForm, timeoutSec: v ?? 60 })} />
          </Form.Item>
        </Form>
      </Modal>

      {/* 运行详情 */}
      <Drawer
        title={`评测运行 · ${runDetail?.runId ?? ''}`}
        open={!!runDetail} width={760} onClose={() => setRunDetail(null)}
      >
        {runDetail && (
          <>
            <Space size={24} style={{ marginBottom: 12 }} wrap>
              {runStatusTag(runDetail.status)}
              <Statistic title="总数" value={runDetail.total} />
              <Statistic title="通过" value={runDetail.passed} valueStyle={{ color: '#12b76a' }} />
              <Statistic title="失败" value={runDetail.failed} valueStyle={{ color: '#f04438' }} />
              <Statistic title="错误" value={runDetail.errorCount} />
              <Statistic title="通过率" value={runDetail.passRate ?? '-'}
                suffix={runDetail.passRate != null ? '%' : ''} />
              <Statistic title="平均分" value={runDetail.avgScore ?? '-'} />
              <Statistic title="P95 延迟" value={runDetail.p95LatencyMs ?? '-'} suffix="ms" />
            </Space>
            {runDetail.errorMessage && <Alert type="error" showIcon message={runDetail.errorMessage} style={{ marginBottom: 10 }} />}
            <Table
              rowKey={(r) => `${r.caseName}`} size="small"
              dataSource={caseResults} pagination={false}
              columns={[
                { title: '用例', dataIndex: 'caseName', width: 140 },
                { title: '状态', dataIndex: 'status', width: 90, render: caseStatusTag },
                { title: '得分', dataIndex: 'score', width: 70,
                  render: (v: number | null) => v ?? '-' },
                { title: '实际输出', dataIndex: 'actualOutput', ellipsis: true },
                { title: '耗时', dataIndex: 'latencyMs', width: 90,
                  render: (v: number | null) => v == null ? '-' : `${v}ms` },
                { title: '', key: 'd', width: 70,
                  render: (_, r) => (
                    <Button size="small" type="link" onClick={() => modal.info({
                      title: `评分明细 · ${r.caseName}`,
                      content: (
                        <div style={{ fontSize: 12, whiteSpace: 'pre-wrap' }}>
                          <div><b>输入：</b>{r.input}</div>
                          <div style={{ marginTop: 6 }}><b>期望：</b>{r.expected}</div>
                          <div style={{ marginTop: 6 }}><b>实际输出：</b>{r.actualOutput}</div>
                          <div style={{ marginTop: 6 }}><b>评分明细：</b>{r.judgeDetail}</div>
                          {r.errorMessage && <div style={{ color: '#f04438', marginTop: 6 }}><b>错误：</b>{r.errorMessage}</div>}
                        </div>
                      ),
                    })}>明细</Button>
                  ),
                },
              ]}
              locale={{ emptyText: <Empty description="无用例结果" image={Empty.PRESENTED_IMAGE_SIMPLE} /> }}
            />
          </>
        )}
      </Drawer>
    </Card>
  )
}
