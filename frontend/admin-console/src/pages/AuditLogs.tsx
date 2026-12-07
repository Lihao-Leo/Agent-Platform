import { useEffect, useState } from 'react'
import {
  App as AntdApp, Button, Card, Drawer, Empty, Input, Select, Space, Table, Tag,
} from 'antd'
import { ReloadOutlined } from '@ant-design/icons'
import type { ColumnsType } from 'antd/es/table'
import { gatewayApi } from '../api/gateway'
import type { AuditLogRow } from '../api/gateway'

const resultTag = (r: string) => {
  const color = r === 'OK' ? 'green' : r === 'DENIED' ? 'orange' : 'red'
  return <Tag color={color}>{r}</Tag>
}

export default function AuditLogsPage() {
  const { message } = AntdApp.useApp()
  const [list, setList] = useState<AuditLogRow[]>([])
  const [dropped, setDropped] = useState(0)
  const [loading, setLoading] = useState(false)
  const [query, setQuery] = useState({ actor: '', keyword: '', result: '' as '' | 'OK' | 'DENIED' | 'ERROR' })
  const [detail, setDetail] = useState<AuditLogRow | null>(null)

  async function load() {
    setLoading(true)
    try {
      const r = await gatewayApi.listAuditLogs({
        actor: query.actor.trim() || undefined,
        keyword: query.keyword.trim() || undefined,
        result: query.result || undefined,
        pageNo: 1, pageSize: 50,
      })
      setList(r.rows)
      setDropped(r.droppedCount)
    } catch (e) {
      message.error((e as Error).message)
    } finally {
      setLoading(false)
    }
  }

  useEffect(() => { load() /* eslint-disable-line react-hooks/exhaustive-deps */ }, [])

  const columns: ColumnsType<AuditLogRow> = [
    {
      title: '时间', dataIndex: 'occurredAt', width: 170,
      render: (v: string) => (v ?? '').replace('T', ' ').slice(0, 23),
    },
    {
      title: '操作人', dataIndex: 'actor', width: 130,
      render: (v: string, row) => (
        <Space size={4}>
          <Tag color={row.actorType === 'ADMIN' ? 'blue' : 'default'}>{row.actorType}</Tag>
          {v}
        </Space>
      ),
    },
    {
      title: '动作', key: 'action', width: 200,
      render: (_, row) => (
        <span style={{ fontSize: 12 }}>
          <Tag>{row.method}</Tag>
          <span style={{ color: 'var(--ant-color-text-secondary)' }}>{row.path}</span>
        </span>
      ),
    },
    {
      title: '资源', dataIndex: 'resourceId', width: 140, ellipsis: true,
      render: (v: string | null, row) => v ?? row.resourceType ?? '-',
    },
    {
      title: '结果', dataIndex: 'result', width: 90,
      render: (r: string, row) => (
        <Space size={4}>{resultTag(r)}<span style={{ fontSize: 11 }}>{row.statusCode}</span></Space>
      ),
    },
    { title: 'IP', dataIndex: 'ip', width: 120 },
    {
      title: '耗时', dataIndex: 'latencyMs', width: 80,
      render: (v: number | null) => v == null ? '-' : `${v}ms`,
    },
    {
      title: '', key: 'detail', width: 70,
      render: (_, row) => row.detail && (
        <Button size="small" type="link" onClick={() => setDetail(row)}>详情</Button>
      ),
    },
  ]

  return (
    <Card
      title="审计日志"
      extra={
        <Button icon={<ReloadOutlined />} onClick={load}>刷新</Button>
      }
    >
      <Space style={{ marginBottom: 12 }} wrap>
        <Input
          placeholder="操作人"
          value={query.actor}
          style={{ width: 160 }}
          onChange={(e) => setQuery({ ...query, actor: e.target.value })}
          onPressEnter={load}
          allowClear
        />
        <Input
          placeholder="路径关键词"
          value={query.keyword}
          style={{ width: 200 }}
          onChange={(e) => setQuery({ ...query, keyword: e.target.value })}
          onPressEnter={load}
          allowClear
        />
        <Select
          value={query.result || undefined}
          placeholder="结果"
          style={{ width: 110 }}
          allowClear
          onChange={(v) => setQuery({ ...query, result: (v ?? '') as typeof query.result })}
          options={[
            { value: 'OK', label: 'OK' },
            { value: 'DENIED', label: 'DENIED' },
            { value: 'ERROR', label: 'ERROR' },
          ]}
        />
        <Button type="primary" onClick={load}>查询</Button>
        {dropped > 0 && (
          <Tag color="orange">队列饱和丢弃 {dropped} 条</Tag>
        )}
        <span style={{ fontSize: 12, color: 'var(--ant-color-text-tertiary)' }}>
          管理面变更全量留痕（POST/PUT/DELETE 与失败请求）；仅查询、无删除端点
        </span>
      </Space>
      <Table
        rowKey="id"
        columns={columns}
        dataSource={list}
        loading={loading}
        size="small"
        data-testid="audit-table"
        pagination={{ pageSize: 20, showTotal: (t) => `共 ${t} 条` }}
        locale={{ emptyText: <Empty description="暂无审计记录" image={Empty.PRESENTED_IMAGE_SIMPLE} /> }}
      />

      <Drawer
        title={`审计详情 · #${detail?.id ?? ''}`}
        open={!!detail}
        width={640}
        onClose={() => setDetail(null)}
      >
        {detail && (
          <pre style={{
            fontSize: 12, whiteSpace: 'pre-wrap', wordBreak: 'break-all',
            background: 'var(--ant-color-fill-tertiary, #f5f6fa)',
            borderRadius: 8, padding: 12,
          }}>{detail.detail ?? '（无参数摘要）'}</pre>
        )}
      </Drawer>
    </Card>
  )
}
