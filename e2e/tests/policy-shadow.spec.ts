import { expect, test } from '@playwright/test'
import { ApiClient, createTenant } from '../support/api'

test('shadow mode records hypothetical decisions without changing enforcement', async ({ request }) => {
  const t = await createTenant(request, 'shadow')
  const ws = t.workspaceId
  const agents = await t.api.get(`/api/workspaces/${ws}/agents`)
  const rotated = await t.api.post(`/api/workspaces/${ws}/agents/${agents.body[0].id}/rotate-secret`)
  const exchange = await new ApiClient(request).post('/api/v1/tokens', {
    clientId: rotated.body.agent.clientId,
    clientSecret: rotated.body.clientSecret,
    intent: 'Refund $40 for order 1042',
  })
  expect(exchange.status, exchange.text).toBe(200)
  const gateway = new ApiClient(request, exchange.body.accessToken)

  const configured = await t.api.put(`/api/workspaces/${ws}/policy/shadow`, {
    name: 'No-refunds experiment',
    requireIntentCheck: true,
    maxActionsPerDay: 500,
    maxDailyAmount: 1000,
    rules: [
      { id: 's-read', name: 'Read lookups', effect: 'ALLOW', tools: ['billing.get_order'], conditions: [] },
      { id: 's-deny', name: 'Block refunds', effect: 'DENY', tools: ['billing.issue_refund'], conditions: [] },
    ],
  })
  expect(configured.status, configured.text).toBe(200)
  const current = await t.api.get(`/api/workspaces/${ws}/policy/shadow`)
  expect(current.body.name).toBe('No-refunds experiment')

  const refund = await gateway.post('/gateway/v1/actions', {
    tool: 'billing.issue_refund',
    arguments: { orderId: '1042', amount: 40, reason: 'shadow e2e' },
  })
  expect(refund.status, refund.text).toBe(200)
  expect(refund.body.decision).toBe('ALLOW')

  const audit = await t.api.get(`/api/workspaces/${ws}/audit?limit=300`)
  const shadowEvents = audit.body.filter((e: any) => e.type === 'policy.shadow_decided')
  expect(shadowEvents.length).toBeGreaterThanOrEqual(1)
  const refundShadow = shadowEvents.find((e: any) => e.payload.tool === 'billing.issue_refund')
  expect(refundShadow.payload.activeEffect).toBe('ALLOW')
  expect(refundShadow.payload.shadowEffect).toBe('DENY')
  expect(refundShadow.payload.agreement).toBe(false)

  const cleared = await t.api.delete(`/api/workspaces/${ws}/policy/shadow`)
  expect(cleared.status, cleared.text).toBe(200)
  expect((await t.api.get(`/api/workspaces/${ws}/policy/shadow`)).body).toBeNull()
  expect((await t.api.post(`/api/workspaces/${ws}/audit/verify`)).body.valid).toBe(true)
})
