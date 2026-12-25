import { expect, test } from '@playwright/test'
import type { APIRequestContext } from '@playwright/test'
import { ApiClient, createApiContext, createTenant, type Tenant } from '../support/api'

test.describe.configure({ mode: 'serial' })

test.describe('agent disable, approval cancellation and durable token revocation', () => {
  let ctx: APIRequestContext
  let t: Tenant
  let ws: string
  let agentId: string
  let clientId: string
  let clientSecret: string
  let revokedToken: string

  test.beforeAll(async () => {
    ctx = await createApiContext()
    t = await createTenant(ctx, 'revoke')
    ws = t.workspaceId
    const agents = await t.api.get(`/api/workspaces/${ws}/agents`)
    agentId = agents.body[0].id
    const rotated = await t.api.post(`/api/workspaces/${ws}/agents/${agentId}/rotate-secret`)
    clientId = rotated.body.agent.clientId
    clientSecret = rotated.body.clientSecret
    const exchange = await new ApiClient(ctx).post('/api/v1/tokens', {
      clientId,
      clientSecret,
      intent: 'Check order 1042 status',
    })
    expect(exchange.status, exchange.text).toBe(200)
    revokedToken = exchange.body.accessToken
  })

  test.afterAll(async () => {
    await ctx?.dispose()
  })

  test('disable cancels pending approvals and revokes REST + MCP access permanently', async () => {
    const session = await t.api.post(`/api/workspaces/${ws}/playground/sessions`, {
      title: 'cancel me',
    })
    const injection = await t.api.post(
      `/api/workspaces/${ws}/playground/sessions/${session.body.id}/scenarios/prompt-injection`,
    )
    expect(injection.status, injection.text).toBe(200)
    expect(injection.body.status).toBe('AWAITING_APPROVAL')
    const cancelApprovalId = injection.body.pendingApprovalId

    const disabled = await t.api.post(`/api/workspaces/${ws}/agents/${agentId}/disable`)
    expect(disabled.status, disabled.text).toBe(200)
    expect(disabled.body.status).toBe('DISABLED')

    const cancelled = await t.api.get(`/api/workspaces/${ws}/approvals/${cancelApprovalId}`)
    expect(cancelled.status, cancelled.text).toBe(200)
    expect(cancelled.body.status).toBe('CANCELLED')

    const old = new ApiClient(ctx, revokedToken)
    const gw = await old.post('/gateway/v1/actions', {
      tool: 'billing.get_order',
      arguments: { orderId: '1042' },
    })
    expect(gw.status, gw.text).toBe(401)
    expect(gw.body.error).toBe('token_revoked')

    const mcp = await old.post('/gateway/mcp', {
      jsonrpc: '2.0',
      id: 9,
      method: 'tools/list',
    })
    expect(mcp.status, mcp.text).toBe(401)
    expect(mcp.body.error.message).toMatch(/revoked/i)

    const enabled = await t.api.post(`/api/workspaces/${ws}/agents/${agentId}/enable`)
    expect(enabled.status, enabled.text).toBe(200)
    expect(enabled.body.status).toBe('ACTIVE')

    const stillDead = await old.post('/gateway/v1/actions', {
      tool: 'billing.get_order',
      arguments: { orderId: '1042' },
    })
    expect(stillDead.status, stillDead.text).toBe(401)
    expect(stillDead.body.error).toBe('token_revoked')

    const fresh = await new ApiClient(ctx).post('/api/v1/tokens', {
      clientId,
      clientSecret,
      intent: 'Check order 1042 status',
    })
    expect(fresh.status, fresh.text).toBe(200)
    const freshGw = await new ApiClient(ctx, fresh.body.accessToken).post(
      '/gateway/v1/actions',
      { tool: 'billing.get_order', arguments: { orderId: '1042' } },
    )
    expect(freshGw.status, freshGw.text).toBe(200)
    expect(freshGw.body.decision).toBe('ALLOW')
  })
})
