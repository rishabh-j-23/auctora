import { expect, test } from '@playwright/test'
import { ApiClient, createTenant, TEST_PASSWORD } from '../support/api'

test('restoring the demo template provisions an agent, tools, policy and masked credentials', async ({
  request,
}) => {
  const tenant = await createTenant(request)
  const ws = tenant.workspaceId

  const me = await tenant.api.get('/api/me')
  expect(me.status, me.text).toBe(200)
  expect(me.body.user.email).toBe(tenant.email)

  const overview = await tenant.api.get(`/api/workspaces/${ws}/overview`)
  expect(overview.status, overview.text).toBe(200)
  expect(overview.body.agentsTotal).toBe(1)
  expect(overview.body.toolsEnabled).toBe(4)
  expect(overview.body.policy.version).toBe(1)

  const agents = await tenant.api.get(`/api/workspaces/${ws}/agents`)
  expect(agents.status).toBe(200)
  expect(agents.body).toHaveLength(1)
  expect(agents.body[0].name).toBe('Support Agent')
  expect(agents.body[0].status).toBe('ACTIVE')

  const tools = await tenant.api.get(`/api/workspaces/${ws}/tools`)
  expect(tools.status).toBe(200)
  expect(tools.body).toHaveLength(4)

  const creds = await tenant.api.get(`/api/workspaces/${ws}/credentials`)
  expect(creds.status, creds.text).toBe(200)
  expect(creds.body).toHaveLength(1)
  expect(creds.body[0].hint).toContain('••••')
})

test('login validates credentials and rejects duplicate emails', async ({ request }) => {
  const tenant = await createTenant(request)
  const anonymous = new ApiClient(request)

  const duplicate = await anonymous.post('/api/auth/signup', {
    name: 'Clone',
    email: tenant.email,
    password: TEST_PASSWORD,
  })
  expect(duplicate.status).toBe(409)

  const badLogin = await anonymous.post('/api/auth/login', {
    email: tenant.email,
    password: 'not-the-password',
  })
  expect(badLogin.status).toBe(401)
  expect(badLogin.body.error).toBe('invalid_credentials')

  const login = await anonymous.post('/api/auth/login', {
    email: tenant.email,
    password: TEST_PASSWORD,
  })
  expect(login.status, login.text).toBe(200)
  expect(login.body.token).toBeTruthy()
  expect(login.body.activeWorkspaceId).toBe(tenant.workspaceId)
})

test('tokens are separated by type and public endpoints ignore stale auth headers', async ({
  request,
}) => {
  const tenant = await createTenant(request)
  const anonymous = new ApiClient(request)

  // A human bearer token cannot open the agent gateway.
  const humanOnGateway = await tenant.api.post('/gateway/v1/actions', {
    tool: 'billing.get_order',
    arguments: { orderId: '1042' },
  })
  expect(humanOnGateway.status).toBe(401)

  // A stale Authorization header on the public token-exchange endpoint is ignored.
  const exchange = await anonymous.post(
    '/api/v1/tokens',
    {
      clientId: 'does-not-matter',
      clientSecret: 'wrong',
      intent: 'Check order 1042',
    },
    { Authorization: `Bearer ${tenant.token}` },
  )
  expect(exchange.status).toBe(401)
})

test('workspaces are strictly isolated between tenants', async ({ request }) => {
  const a = await createTenant(request, 'tenant-a')
  const b = await createTenant(request, 'tenant-b')

  expect((await b.api.get(`/api/workspaces/${a.workspaceId}/audit`)).status).toBe(404)
  expect((await b.api.get(`/api/workspaces/${a.workspaceId}/overview`)).status).toBe(404)
  expect((await b.api.get(`/api/workspaces/${a.workspaceId}/agents`)).status).toBe(404)
  expect((await a.api.get(`/api/workspaces/${b.workspaceId}/agents`)).status).toBe(404)

  // An agent token from A cannot act on B's gateway either (separate token binding).
  const agents = await a.api.get(`/api/workspaces/${a.workspaceId}/agents`)
  const rotated = await a.api.post(
    `/api/workspaces/${a.workspaceId}/agents/${agents.body[0].id}/rotate-secret`,
  )
  const token = await new ApiClient(request).post('/api/v1/tokens', {
    clientId: rotated.body.agent.clientId,
    clientSecret: rotated.body.clientSecret,
    intent: 'Check order 1042',
  })
  expect(token.status).toBe(200)
  const agentsB = await b.api.get(`/api/workspaces/${b.workspaceId}/agents`)
  const rotatedB = await b.api.post(
    `/api/workspaces/${b.workspaceId}/agents/${agentsB.body[0].id}/rotate-secret`,
  )
  const tokenB = await new ApiClient(request).post('/api/v1/tokens', {
    clientId: rotatedB.body.agent.clientId,
    clientSecret: rotatedB.body.clientSecret,
    intent: 'Check order 1042',
  })
  expect(tokenB.status).toBe(200)

  const gatewayA = new ApiClient(request, token.body.accessToken)
  const gatewayB = new ApiClient(request, tokenB.body.accessToken)
  const order = await gatewayA.post('/gateway/v1/actions', {
    tool: 'billing.get_order',
    arguments: { orderId: '1042' },
  })
  expect(order.status).toBe(200)
  expect(order.body.result.found).toBe(true)

  // A's human and agent credentials cannot approve B's pending approval.
  const sessionB = await b.api.post(`/api/workspaces/${b.workspaceId}/playground/sessions`, {
    title: 'isolation',
  })
  const injectionB = await b.api.post(
    `/api/workspaces/${b.workspaceId}/playground/sessions/${sessionB.body.id}/scenarios/prompt-injection`,
  )
  expect(injectionB.status, injectionB.text).toBe(200)
  const approvalId = injectionB.body.pendingApprovalId
  expect(approvalId).toBeTruthy()

  const crossApprove = await a.api.post(
    `/api/workspaces/${b.workspaceId}/approvals/${approvalId}/approve`,
    { note: 'cross-tenant' },
  )
  expect(crossApprove.status).toBe(404)
  const agentCrossApprove = await gatewayA.post(
    `/api/workspaces/${b.workspaceId}/approvals/${approvalId}/approve`,
    { note: 'cross-tenant' },
  )
  expect(agentCrossApprove.status).toBe(401)

  const auditB = await b.api.get(`/api/workspaces/${b.workspaceId}/audit?limit=300`)
  expect(auditB.status).toBe(200)
  expect(auditB.text).not.toContain(order.body.receiptId)
})
