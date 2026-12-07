import { beforeEach, describe, expect, it, vi } from 'vitest'
import { act, render, screen, waitFor } from '@testing-library/react'
import { App as AntdApp, ConfigProvider } from 'antd'
import { MemoryRouter } from 'react-router-dom'

const { gatewayApi } = vi.hoisted(() => ({
  gatewayApi: {
    adminListAgentSessions: vi.fn(),
    adminAgentSessionMessages: vi.fn(),
    agentChat: vi.fn(),
    agentChatSessions: vi.fn(),
    adminListAgents: vi.fn(),
  },
}))
vi.mock('../src/api/gateway', () => ({ gatewayApi }))

import ChatSessionsPage from '../src/pages/ChatSessions'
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
  gatewayApi.adminListAgents.mockResolvedValue({ total: 0, pageNo: 1, pageSize: 100, items: [] })
})

describe('ChatSessionsPage', () => {
  it('渲染会话列表', async () => {
    gatewayApi.adminListAgentSessions.mockResolvedValue([
      { sessionId: 'sess_1', agentCode: 'chat-agent', agentVersion: '1.0.0',
        title: '你好', status: 'ACTIVE', messageCount: 4,
        lastMessageAt: '2026-12-04T10:00:00', createdAt: '2026-12-04T09:00:00' },
    ])
    renderWithProviders(<ChatSessionsPage />)
    await flushPromises()
    await waitFor(() => {
      expect(screen.getByTestId('chat-sessions-table').textContent)
        .toContain('chat-agent')
      expect(screen.getByTestId('chat-sessions-table').textContent).toContain('你好')
    })
  })

  it('空列表展示引导文案', async () => {
    gatewayApi.adminListAgentSessions.mockResolvedValue([])
    renderWithProviders(<ChatSessionsPage />)
    await flushPromises()
    await waitFor(() => {
      expect(screen.getByTestId('chat-sessions-table').textContent).toContain('暂无会话')
    })
  })
})
