import { expect, test } from '@playwright/test'
import { ApiClient, createTenant } from '../support/api'

test('sub-agent delegation enforces scope, depth and cascade revocation', async ({ request }) => {
  const tenant = await createTenant(request, 'delegate')
  const ws = tenant.workspaceId
  const anonymous = new ApiClient(request)

  const agents = await tenant.api.get(`/api/workspaces/${ws}/agents`)
  const parentAgentId = agents.body[0].id
  const childCreated = await tenant.api.post(`/api/workspaces/${ws}/agents`, {
    name: 'Delegated Worker',
    description: 'Runs delegated actions',
  })
  expect(childCreated.status, childCreated.text).toBe(201)
  const childAgentId = childCreated.body.agent.id

  const rotated = await tenant.api.post(`/api/workspaces/${ws}/agents/${parentAgentId}/rotate-secret`)
  const rootExchange = await anonymous.post('/api/v1/tokens', {
    clientId: rotated.body.agent.clientId,
    clientSecret: rotated.body.clientSecret,
    intent: 'Check order 1042',
  })
  expect(rootExchange.status, rootExchange.text).toBe(200)
  const root = new ApiClient(request, rootExchange.body.accessToken)

  const delegated = await root.post('/gateway/v1/delegate', {
    childAgentId,
    intent: 'Check order 1042 on behalf of the human',
  })
  expect(delegated.status, delegated.text).toBe(200)
  expect(delegated.body.depth).toBe(2)
  expect(delegated.body.familyId).toBeTruthy()
  expect(delegated.body.parentJti).toBeTruthy()
  const child = new ApiClient(request, delegated.body.accessToken)

  const action = { tool: 'billing.get_order', arguments: { orderId: '1042' } }
  const childAction = await child.post('/gateway/v1/actions', action)
  expect(childAction.status, childAction.text).toBe(200)
  expect(childAction.body.decision).toBe('ALLOW')

  const mcpCall = await child.post('/gateway/mcp', {
    jsonrpc: '2.0',
    id: 1,
    method: 'tools/call',
    params: { name: 'billing.get_order', arguments: { orderId: '1042' } },
  })
  expect(mcpCall.status, mcpCall.text).toBe(200)
  expect(mcpCall.body.result.structuredContent.decision).toBe('allow')

  const selfDelegate = await root.post('/gateway/v1/delegate', {
    childAgentId: parentAgentId,
    intent: 'self',
  })
  expect(selfDelegate.status).toBe(400)

  // Disabling the parent agent revokes the root and every delegated descendant.
  const disabled = await tenant.api.post(`/api/workspaces/${ws}/agents/${parentAgentId}/disable`)
  expect(disabled.status, disabled.text).toBe(200)
  const revokedChild = await child.post('/gateway/v1/actions', action)
  expect(revokedChild.status, revokedChild.text).toBe(401)
  expect(revokedChild.body.error).toBe('token_revoked')
  const revokedRoot = await root.post('/gateway/v1/actions', action)
  expect(revokedRoot.status, revokedRoot.text).toBe(401)
  expect(revokedRoot.body.error).toBe('token_revoked')

  const verify = await tenant.api.post(`/api/workspaces/${ws}/audit/verify`)
  expect(verify.status, verify.text).toBe(200)
  expect(verify.body.valid).toBe(true)
  const audit = await tenant.api.get(`/api/workspaces/${ws}/audit?limit=300`)
  expect(audit.text).toContain('token.delegated')
})
