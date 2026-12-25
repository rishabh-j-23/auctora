import { expect, test } from '@playwright/test'
import type { APIRequestContext } from '@playwright/test'
import { ApiClient, createApiContext, createTenant, type Tenant } from '../support/api'

test.describe.configure({ mode: 'serial' })

test.describe('external agent: REST gateway, Intent Guard and MCP', () => {
  let ctx: APIRequestContext
  let t: Tenant
  let ws: string
  let agentId: string
  let clientId: string
  let clientSecret: string
  let agentToken: string
  let gateway: ApiClient

  test.beforeAll(async () => {
    ctx = await createApiContext()
    t = await createTenant(ctx, 'gateway')
    ws = t.workspaceId

    const agents = await t.api.get(`/api/workspaces/${ws}/agents`)
    agentId = agents.body[0].id
    const rotated = await t.api.post(`/api/workspaces/${ws}/agents/${agentId}/rotate-secret`)
    expect(rotated.status, rotated.text).toBe(200)
    expect(rotated.body.clientSecret).toMatch(/^auc_sk_/)
    clientId = rotated.body.agent.clientId
    clientSecret = rotated.body.clientSecret

    const anonymous = new ApiClient(ctx)
    const bad = await anonymous.post('/api/v1/tokens', {
      clientId,
      clientSecret: 'wrong',
      intent: 'test',
    })
    expect(bad.status).toBe(401)

    const exchange = await anonymous.post('/api/v1/tokens', {
      clientId,
      clientSecret,
      intent: 'Refund $30 for order 1042 because the item arrived scratched.',
    })
    expect(exchange.status, exchange.text).toBe(200)
    expect(exchange.body.accessToken).toBeTruthy()
    expect(exchange.body.expiresIn).toBeGreaterThan(0)
    agentToken = exchange.body.accessToken
    gateway = new ApiClient(ctx, agentToken)
  })

  test.afterAll(async () => {
    await ctx?.dispose()
  })

  test('REST gateway applies ALLOW, DENY, ASK and Intent Guard', async () => {
    const lookup = await gateway.post('/gateway/v1/actions', {
      tool: 'billing.get_order',
      arguments: { orderId: '1042' },
    })
    expect(lookup.status, lookup.text).toBe(200)
    expect(lookup.body.decision).toBe('ALLOW')
    expect(lookup.body.result.found).toBe(true)
    expect(lookup.body.receiptId).toBeTruthy()

    const denied = await gateway.post('/gateway/v1/actions', {
      tool: 'billing.issue_refund',
      arguments: { orderId: '1042', amount: 5000, reason: 'e2e' },
    })
    expect(denied.status, denied.text).toBe(403)
    expect(denied.body.decision).toBe('DENY')
    expect(denied.body.ruleId).toBe('rule-refund-deny')

    const asked = await gateway.post('/gateway/v1/actions', {
      tool: 'billing.issue_refund',
      arguments: { orderId: '1042', amount: 250, reason: 'e2e ask' },
    })
    expect(asked.status, asked.text).toBe(202)
    expect(asked.body.decision).toBe('ASK')
    expect(asked.body.approvalId).toBeTruthy()
    expect(asked.body.approvalExpiresAt).toBeTruthy()

    const poll = await gateway.get(`/gateway/v1/approvals/${asked.body.approvalId}`)
    expect(poll.status, poll.text).toBe(200)
    expect(poll.body.status).toBe('PENDING')
  })

  test('Intent Guard escalates amount mismatch and allows exact intent', async () => {
    // Token intent mentions $30, but the call asks for $40 (policy-allowed, guard escalates).
    const mismatch = await gateway.post('/gateway/v1/actions', {
      tool: 'billing.issue_refund',
      arguments: { orderId: '1042', amount: 40, reason: 'e2e mismatch' },
    })
    expect(mismatch.status, mismatch.text).toBe(202)
    expect(mismatch.body.decision).toBe('ASK')
    expect(mismatch.body.intent.verdict).toBe('ESCALATE')

    const exact = await gateway.post('/gateway/v1/actions', {
      tool: 'billing.issue_refund',
      arguments: { orderId: '1042', amount: 30, reason: 'e2e exact' },
    })
    expect(exact.status, exact.text).toBe(200)
    expect(exact.body.decision).toBe('ALLOW')
    expect(exact.body.intent.verdict).toBe('ALIGNED')
  })

  test('MCP handles initialize, notifications, tool calls and protocol errors', async () => {
    const init = await gateway.post('/gateway/mcp', {
      jsonrpc: '2.0',
      id: 1,
      method: 'initialize',
      params: {
        protocolVersion: '2025-03-26',
        capabilities: {},
        clientInfo: { name: 'playwright', version: '1.0' },
      },
    })
    expect(init.status, init.text).toBe(200)
    expect(init.body.result.serverInfo.name).toBe('auctora')
    expect(init.body.result.capabilities.tools.listChanged).toBe(false)

    const note = await gateway.post('/gateway/mcp', {
      jsonrpc: '2.0',
      method: 'notifications/initialized',
    })
    expect(note.status, note.text).toBe(202)

    const list = await gateway.post('/gateway/mcp', {
      jsonrpc: '2.0',
      id: 2,
      method: 'tools/list',
      params: {},
    })
    expect(list.status, list.text).toBe(200)
    expect(list.body.result.tools).toHaveLength(4)
    expect(
      list.body.result.tools.find((tool: any) => tool.name === 'billing.issue_refund').inputSchema
        .required,
    ).toContain('amount')

    const allow = await gateway.post('/gateway/mcp', {
      jsonrpc: '2.0',
      id: 3,
      method: 'tools/call',
      params: { name: 'billing.get_order', arguments: { orderId: '1042' } },
    })
    expect(allow.status, allow.text).toBe(200)
    expect(allow.body.result.isError).toBe(false)
    expect(allow.body.result.structuredContent.decision).toBe('allow')
    expect(allow.body.result.structuredContent.receiptId).toBeTruthy()

    const deny = await gateway.post('/gateway/mcp', {
      jsonrpc: '2.0',
      id: 4,
      method: 'tools/call',
      params: {
        name: 'billing.issue_refund',
        arguments: { orderId: '1042', amount: 5000 },
      },
    })
    expect(deny.status, deny.text).toBe(200)
    expect(deny.body.result.isError).toBe(true)
    expect(deny.body.result.structuredContent.decision).toBe('deny')
    expect(deny.body.result.structuredContent.ruleName).toBeTruthy()

    const ask = await gateway.post('/gateway/mcp', {
      jsonrpc: '2.0',
      id: 5,
      method: 'tools/call',
      params: {
        name: 'billing.issue_refund',
        arguments: { orderId: '1042', amount: 300 },
      },
    })
    expect(ask.status, ask.text).toBe(200)
    expect(ask.body.result.isError).toBe(true)
    expect(ask.body.result.structuredContent.decision).toBe('ask')
    expect(ask.body.result.structuredContent.approvalId).toBeTruthy()

    const unknown = await gateway.post('/gateway/mcp', {
      jsonrpc: '2.0',
      id: 6,
      method: 'does/not/exist',
    })
    expect(unknown.status, unknown.text).toBe(200)
    expect(unknown.body.error.code).toBe(-32601)

    const noAuth = await new ApiClient(gateway.request).post('/gateway/mcp', {
      jsonrpc: '2.0',
      id: 7,
      method: 'tools/list',
    })
    expect(noAuth.status).toBe(401)

    const finalVerify = await t.api.post(`/api/workspaces/${ws}/audit/verify`)
    expect(finalVerify.status, finalVerify.text).toBe(200)
    expect(finalVerify.body.valid).toBe(true)
  })
})
