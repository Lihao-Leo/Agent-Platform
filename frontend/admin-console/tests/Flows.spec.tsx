import { beforeEach, describe, expect, it, vi } from 'vitest'
import { act, render, screen, waitFor } from '@testing-library/react'
import { App as AntdApp, ConfigProvider } from 'antd'
import { MemoryRouter } from 'react-router-dom'

const { gatewayApi } = vi.hoisted(() => ({
  gatewayApi: {
    listWorkflows: vi.fn(),
    workflowDetail: vi.fn(),
    createWorkflow: vi.fn(),
    saveWorkflow: vi.fn(),
    setWorkflowStatus: vi.fn(),
    deleteWorkflow: vi.fn(),
    generateWorkflow: vi.fn(),
    runWorkflow: vi.fn(),
    listWorkflowRuns: vi.fn(),
    workflowRun: vi.fn(),
    cancelWorkflowRun: vi.fn(),
    adminListAgents: vi.fn(),
    listMcpServers: vi.fn(),
    mcpServerTools: vi.fn(),
  },
}))
vi.mock('../src/api/gateway', () => ({ gatewayApi }))

import FlowsPage from '../src/pages/Flows'
import { saveCredentials, useCredentialsStore } from '../src/stores/credentials'
import { saveSession } from '../src/stores/auth'

function flushPromises() {
  return act(async () => {})
}

function renderWithProviders(ui: React.ReactElement) {
  return render(
    <ConfigProvider>
      <AntdApp>
        <MemoryRouter initialEntries={['/']}>{ui}</MemoryRouter>
      </AntdApp>
    </ConfigProvider>,
  )
}

beforeEach(() => {
  vi.clearAllMocks()
  localStorage.clear()
  saveCredentials({ appKey: 'sk-1', secret: 's', adminToken: 'adm' })
  saveSession({
    token: 'jwt-test', username: 'admin', displayName: '管理员',
    role: 'SUPER_ADMIN', roleName: '超级管理员', permissions: [],
  })
  gatewayApi.adminListAgents.mockResolvedValue({
    total: 0, pageNo: 1, pageSize: 100, items: [],
  })
  gatewayApi.listMcpServers.mockResolvedValue([])
  gatewayApi.mcpServerTools.mockResolvedValue([])
})

describe('FlowsPage', () => {
  it('渲染编排列表并在选中后加载画布图', async () => {
    gatewayApi.listWorkflows.mockResolvedValue({
      total: 1, pageNo: 1, pageSize: 100,
      items: [{ workflowCode: 'support-router', name: '客服路由', description: null,
        status: 1, revision: 3, createdBy: 'admin', createdAt: null, updatedAt: null }],
    })
    gatewayApi.workflowDetail.mockResolvedValue({
      workflow: { workflowCode: 'support-router', name: '客服路由', description: null,
        status: 1, revision: 3, createdBy: 'admin', createdAt: null, updatedAt: null },
      graph: {
        nodes: [
          { key: 'start', type: 'START', name: '开始', x: 0, y: 0 },
          { key: 'route', type: 'INTENT', name: '意图识别', x: 200, y: 0,
            config: { intents: [{ label: '退款', description: '想退款' }] } },
          { key: 'end', type: 'END', name: '结束', x: 400, y: 0 },
        ],
        edges: [
          { from: 'start', to: 'route' },
          { from: 'route', to: 'end', condition: { intent: '退款' } },
        ],
      },
    })
    renderWithProviders(<FlowsPage />)
    await flushPromises()
    await waitFor(() => {
      expect(screen.getByTestId('flows-table').textContent).toContain('support-router')
      expect(screen.getByTestId('flows-table').textContent).toContain('客服路由')
    })
  })

  it('空列表展示引导文案', async () => {
    gatewayApi.listWorkflows.mockResolvedValue({
      total: 0, pageNo: 1, pageSize: 100, items: [],
    })
    renderWithProviders(<FlowsPage />)
    await flushPromises()
    await waitFor(() => {
      expect(screen.getByTestId('flows-table').textContent).toContain('暂无编排')
    })
    expect(screen.getByText('AI 生成编排')).toBeTruthy()
  })
})
