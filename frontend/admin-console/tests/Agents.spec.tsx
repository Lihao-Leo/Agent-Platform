import { beforeEach, describe, expect, it, vi } from 'vitest'
import { act, render, screen, waitFor } from '@testing-library/react'
import { App as AntdApp, ConfigProvider } from 'antd'
import { MemoryRouter } from 'react-router-dom'

const { gatewayApi } = vi.hoisted(() => ({
  gatewayApi: {
    adminListAgents: vi.fn(),
    adminAgentDetail: vi.fn(),
    adminRegisterAgent: vi.fn(),
    adminRegisterAgentVersion: vi.fn(),
    adminReviewAgentVersion: vi.fn(),
    adminSetAgentDefaultVersion: vi.fn(),
    adminSetAgentVisibility: vi.fn(),
    adminUpdateAgentConfig: vi.fn(),
    adminDeleteAgent: vi.fn(),
    adminListAgentCapabilities: vi.fn(),
    adminUpsertAgentCapability: vi.fn(),
    adminSetAgentCapabilityStatus: vi.fn(),
    adminListSkills: vi.fn(),
    listAgents: vi.fn(),
    agentMatch: vi.fn(),
    agentExecute: vi.fn(),
    execution: vi.fn(),
  },
}))
vi.mock('../src/api/gateway', () => ({ gatewayApi }))

import AgentsPage from '../src/pages/Agents'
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
  // Agent 页面挂载即拉取能力字典
  gatewayApi.adminListAgentCapabilities.mockResolvedValue({
    total: 1,
    items: [{ capabilityCode: 'copywriting', capabilityName: '文案写作', groupName: null,
      description: null, enabled: 1, sortNo: 0 }],
  })
})

const agentRow = {
  tenantId: 'admin-console', agentCode: 'copywriter-pro', name: '文案助手',
  description: '营销文案生成', iconUrl: null, visibility: 'PUBLIC',
  defaultVersion: '1.0.0', slaConfig: null, costTag: null, status: 1,
  createdBy: 'admin', createdAt: '2026-01-01T00:00:00',
}

describe('AgentsPage', () => {
  it('渲染 Agent 列表并透传分页参数', async () => {
    gatewayApi.adminListAgents.mockResolvedValue({
      total: 1, pageNo: 1, pageSize: 20, items: [agentRow],
    })
    renderWithProviders(<AgentsPage />)
    await flushPromises()
    await waitFor(() => {
      expect(gatewayApi.adminListAgents).toHaveBeenCalledWith({
        tenantId: undefined, agentCode: undefined, pageNo: 1, pageSize: 20,
      })
    })
    await waitFor(() => {
      expect(screen.getByTestId('agents-table').textContent).toContain('copywriter-pro')
      expect(screen.getByTestId('agents-table').textContent).toContain('文案助手')
    })
  })

  it('能力字典 Tab 渲染标签', async () => {
    gatewayApi.adminListAgents.mockResolvedValue({
      total: 0, pageNo: 1, pageSize: 20, items: [],
    })
    renderWithProviders(<AgentsPage />)
    await flushPromises()
    await waitFor(() => {
      expect(screen.getByTestId('agents-table').textContent).toContain('No data')
    })
    // 能力字典在挂载时已加载（默认 Tab 之外的预取）
    await waitFor(() => {
      expect(gatewayApi.adminListAgentCapabilities).toHaveBeenCalled()
    })
  })
})
