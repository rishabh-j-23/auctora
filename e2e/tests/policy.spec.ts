import { expect, test } from '@playwright/test'
import type { APIRequestContext } from '@playwright/test'
import { ApiClient, createApiContext, createTenant, DRAFT_RULES, type Tenant } from '../support/api'

test.describe.configure({ mode: 'serial' })

test.describe('policy validation, dry-run and live versioning', () => {
  let ctx: APIRequestContext
  let t: Tenant
  let ws: string
  let gateway: ApiClient

  test.beforeAll(async () => {
    ctx = await createApiContext()
    t = await createTenant(ctx, 'policy')
    ws = t.workspaceId

    const agents = await t.api.get(`/api/workspaces/${ws}/agents`)
    const rotated = await t.api.post(
      `/api/workspaces/${ws}/agents/${agents.body[0].id}/rotate-secret`,
    )
    const exchange = await new ApiClient(ctx).post('/api/v1/tokens', {
      clientId: rotated.body.agent.clientId,
      clientSecret: rotated.body.clientSecret,
      intent: 'Refund $90 for order 1042',
    })
    expect(exchange.status, exchange.text).toBe(200)
    gateway = new ApiClient(ctx, exchange.body.accessToken)
  })

  test.afterAll(async () => {
    await ctx?.dispose()
  })

  test('rejects invalid rules and dry-runs draft policy', async () => {
    const bad = await t.api.put(`/api/workspaces/${ws}/policy`, {
      name: 'Bad',
      requireIntentCheck: true,
      maxActionsPerDay: 500,
      maxDailyAmount: 500,
      rules: [{ name: 'broken', effect: 'ALLOW', tools: ['no.such_tool'], conditions: [] }],
    })
    expect(bad.status).toBe(400)

    const draft = await t.api.post(`/api/workspaces/${ws}/policy/test`, {
      tool: 'billing.issue_refund',
      args: { amount: 90, orderId: '1042' },
      name: 'Draft',
      requireIntentCheck: true,
      rules: DRAFT_RULES,
    })
    expect(draft.status, draft.text).toBe(200)
    expect(draft.body.effect).toBe('ASK')
  })

  test('publishing policy v2 takes effect immediately and keeps history', async () => {
    const published = await t.api.put(`/api/workspaces/${ws}/policy`, {
      name: 'Support Safety Policy',
      requireIntentCheck: true,
      maxActionsPerDay: 500,
      maxDailyAmount: 500,
      rules: DRAFT_RULES,
    })
    expect(published.status, published.text).toBe(200)
    expect(published.body.version).toBe(2)
    expect(published.body.active).toBe(true)

    const call = await gateway.post('/gateway/v1/actions', {
      tool: 'billing.issue_refund',
      arguments: { orderId: '1042', amount: 90, reason: 'under new limit' },
    })
    expect(call.status, call.text).toBe(202)
    expect(call.body.ruleId).toBe('rule-refund-ask')

    const history = await t.api.get(`/api/workspaces/${ws}/policies`)
    expect(history.status, history.text).toBe(200)
    expect(history.body).toHaveLength(2)
    expect(history.body[0].version).toBe(2)
    expect(history.body[1].active).toBe(false)
  })
})
