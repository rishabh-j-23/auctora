import assert from 'node:assert/strict'
import { after, before, describe, it } from 'node:test'
import { createServer } from 'node:http'
import { AuctoraClient, AuctoraError } from '../dist/index.js'

const seen = []
let server
let baseUrl
let llmSettings = {
  provider: null, model: null, baseUrl: null, configured: false, keyHint: null, updatedAt: null,
}

function send(res, status, body, contentType = 'application/json') {
  res.writeHead(status, { 'Content-Type': contentType })
  res.end(typeof body === 'string' ? body : JSON.stringify(body))
}

function empty(res, status = 204) {
  res.writeHead(status)
  res.end()
}

const toolRow = (id, overrides = {}) => ({
  id, workspaceId: 'ws1', name: 'billing.get_order', title: 'Get order', description: '',
  category: 'READ', riskLevel: 'LOW', inputSchema: { type: 'object' }, credentialId: null,
  enabled: true, builtin: false, targetUrl: null, httpMethod: null, ...overrides,
})

const sessionView = (id, overrides = {}) => ({
  id, workspaceId: 'ws1', agentId: 'agent1', agentName: 'Support Agent', title: 'Support run',
  status: 'ACTIVE', pendingApprovalId: 'ap1', scenario: null, entries: [],
  createdAt: '2026-12-26T00:00:00Z', updatedAt: '2026-12-26T00:00:00Z', ...overrides,
})

function assertCall(method, url, body) {
  const call = seen.find((c) => c.method === method && c.url === url)
  assert.ok(call, `Expected ${method} ${url} to be called`)
  if (body !== undefined) assert.deepEqual(call.body, body)
  return call
}

before(async () => {
  server = createServer((req, res) => {
    let raw = ''
    req.on('data', (chunk) => { raw += chunk })
    req.on('end', () => {
      const body = raw ? JSON.parse(raw) : null
      seen.push({ method: req.method, url: req.url, headers: req.headers, body })
      const auth = req.headers.authorization ?? ''

      if (req.url === '/api/auth/signup' && req.method === 'POST') {
        return send(res, 200, {
          token: 'human-jwt',
          user: { id: 'u1', email: body.email, name: body.name },
          workspaces: [{ id: 'ws1', name: 'Acme Support', slug: 'acme', role: 'OWNER', createdAt: '2026-01-01T00:00:00Z' }],
          activeWorkspaceId: 'ws1',
        })
      }
      if (req.url === '/api/me') {
        if (auth !== 'Bearer human-jwt') return send(res, 401, { error: 'unauthorized', message: 'Sign in to continue.' })
        return send(res, 200, { user: { id: 'u1', email: 'a@b.com', name: 'A' }, workspaces: [] })
      }
      if (req.url === '/api/workspaces/ws1/agents' && req.method === 'GET') {
        return send(res, 200, [{ id: 'agent1', name: 'Support Agent', status: 'ACTIVE', clientId: 'agt_1' }])
      }
      if (req.url === '/api/workspaces/ws1/agents/agent1/rotate-secret') {
        return send(res, 200, { agent: { id: 'agent1', clientId: 'agt_1' }, clientSecret: 'auc_sk_secret' })
      }
      if (req.url === '/api/v1/tokens' && req.method === 'POST') {
        if (body.clientSecret !== 'auc_sk_secret') return send(res, 401, { error: 'invalid_client', message: 'Invalid agent credentials.' })
        return send(res, 200, {
          accessToken: 'agent-jwt', tokenType: 'Bearer', expiresIn: 900,
          agentId: 'agent1', workspaceId: 'ws1', intentId: 'intent1',
        })
      }
      if (req.url === '/gateway/v1/actions') {
        if (auth !== 'Bearer agent-jwt') return send(res, 401, { error: 'missing_token', message: 'An agent bearer token is required.' })
        if (body.tool === 'billing.get_order') return send(res, 200, { decision: 'ALLOW', receiptId: 'r1', result: { found: true } })
        if (body.arguments?.amount === 250) return send(res, 202, { decision: 'ASK', approvalId: 'ap1' })
        return send(res, 403, { decision: 'DENY', ruleId: 'rule-refund-deny' })
      }
      if (req.url === '/gateway/v1/delegate') {
        return send(res, 200, {
          accessToken: 'child-jwt', tokenType: 'Bearer', expiresIn: 600,
          agentId: body.childAgentId, workspaceId: 'ws1', intentId: 'intent2',
          familyId: 'fam1', jti: 'jti2', parentJti: 'jti1', depth: 2, expiresAt: '2026-12-31T00:00:00Z',
        })
      }
      if (req.url === '/gateway/v1/tokens/revoke') return send(res, 200, { jti: body.jti, revoked: 2 })
      if (req.url === '/gateway/mcp') {
        return send(res, 200, { jsonrpc: '2.0', id: body.id, result: { tools: [{ name: 'billing.get_order' }] } })
      }
      if (req.url === '/api/workspaces/ws1/policy' && req.method === 'GET') {
        return send(res, 200, { id: 'p1', name: 'Support Safety Policy', version: 1, active: true, rules: [] })
      }
      if (req.url === '/api/workspaces/ws1/policy/copilot') {
        return send(res, 200, { engine: 'heuristic', draft: { name: 'Draft', rules: [] }, dryRun: [], notes: ['Draft only'] })
      }
      if (req.url === '/api/workspaces/ws1/policy/shadow' && req.method === 'DELETE') {
        return send(res, 200, { cleared: true })
      }
      if (req.url === '/api/workspaces/ws1/audit/verify') {
        return send(res, 200, { valid: true, count: 3, headHash: 'a'.repeat(64), message: 'All 3 events verified.' })
      }
      if (req.url === '/api/workspaces/ws1/audit/anchor') {
        return send(res, 200, {
          workspaceId: 'ws1', sequence: 3, headHash: 'a'.repeat(64),
          signedAt: '2026-12-25T00:00:00Z', algorithm: 'HMAC-SHA256', signature: 'sig',
        })
      }
      if (req.url === '/api/workspaces/ws1/audit/export') {
        return send(res, 200, '{"seq":1}\n{"seq":2}\n', 'application/x-ndjson')
      }

      // Extended API routes
      if (req.url === '/api/auth/logout' && req.method === 'POST') {
        return send(res, 200, { ok: true })
      }
      if (req.url === '/api/workspaces' && req.method === 'GET') {
        return send(res, 200, [{ id: 'ws1', name: 'Acme Support', slug: 'acme', role: 'OWNER', createdAt: '2026-01-01T00:00:00Z' }])
      }
      if (req.url === '/api/workspaces' && req.method === 'POST') {
        return send(res, 201, { id: 'ws2', name: body.name, slug: 'ws2', role: 'OWNER', createdAt: '2026-01-01T00:00:00Z' })
      }
      if (req.url === '/api/workspaces/ws1' && req.method === 'GET') {
        return send(res, 200, {
          workspace: { id: 'ws1', name: 'Acme Support', slug: 'acme', role: 'OWNER', createdAt: '2026-01-01T00:00:00Z' },
          role: 'OWNER',
          members: [{ id: 'u1', email: 'a@b.com', name: 'A', role: 'OWNER', createdAt: '2026-01-01T00:00:00Z' }],
        })
      }
      if (req.url === '/api/workspaces/ws1' && req.method === 'PATCH') {
        return send(res, 200, { workspace: { id: 'ws1', name: body.name, slug: 'acme', role: 'OWNER', createdAt: '2026-01-01T00:00:00Z' } })
      }
      if (req.url === '/api/workspaces/ws1/members') {
        return send(res, 200, [{ id: 'u1', email: 'a@b.com', name: 'A', role: 'OWNER', createdAt: '2026-01-01T00:00:00Z' }])
      }
      if (req.url === '/api/workspaces/ws1/overview') {
        return send(res, 200, {
          agentsTotal: 1, agentsActive: 1, pendingApprovals: 1, toolsEnabled: 1, auditEvents: 3,
          llmConfigured: llmSettings.configured, usage: {}, policy: { id: 'p1', version: 1 },
          recentEvents: [], workspace: { id: 'ws1', name: 'Acme Support', slug: 'acme', createdAt: '2026-01-01T00:00:00Z' },
          role: 'OWNER',
        })
      }
      if (req.url === '/api/workspaces/ws1/demo' && req.method === 'GET') {
        return send(res, 200, { demoDataPresent: true, seededCredentialPresent: true })
      }
      if (req.url === '/api/workspaces/ws1/demo' && req.method === 'DELETE') {
        return send(res, 200, { ok: true, message: 'Demo data cleared.' })
      }
      if (req.url === '/api/workspaces/ws1/demo/reset') {
        return send(res, 200, { ok: true, message: 'Demo data reset.' })
      }

      if (req.url === '/api/workspaces/ws1/tools' && req.method === 'GET') {
        return send(res, 200, [toolRow('tool1')])
      }
      if (req.url === '/api/workspaces/ws1/tools' && req.method === 'POST') {
        return send(res, 200, toolRow('tool2', body))
      }
      if (req.url === '/api/workspaces/ws1/tools/tool2' && req.method === 'PUT') {
        return send(res, 200, toolRow('tool2', body))
      }
      if (req.url === '/api/workspaces/ws1/tools/tool2' && req.method === 'PATCH') {
        return send(res, 200, toolRow('tool2', { enabled: body.enabled }))
      }
      if (req.url === '/api/workspaces/ws1/tools/tool2' && req.method === 'DELETE') {
        return send(res, 200, { ok: true })
      }

      if (req.url === '/api/workspaces/ws1/credentials' && req.method === 'GET') {
        return send(res, 200, [{ id: 'cred1', name: 'Stripe', kind: 'API_KEY', hint: '••••4242', createdAt: '2026-01-01T00:00:00Z', rotatedAt: null }])
      }
      if (req.url === '/api/workspaces/ws1/credentials' && req.method === 'POST') {
        return send(res, 201, { id: 'cred2', name: body.name, kind: body.kind, hint: `••••${String(body.value).slice(-4)}`, createdAt: '2026-01-01T00:00:00Z', rotatedAt: null })
      }
      if (req.url === '/api/workspaces/ws1/credentials/cred2' && req.method === 'DELETE') {
        return empty(res)
      }

      if (req.url === '/api/workspaces/ws1/llm' && req.method === 'GET') {
        return send(res, 200, llmSettings)
      }
      if (req.url === '/api/workspaces/ws1/llm' && req.method === 'PUT') {
        llmSettings = {
          provider: body.provider, model: body.model, baseUrl: body.baseUrl ?? null, configured: true,
          keyHint: body.apiKey ? `••••${body.apiKey.slice(-4)}` : llmSettings.keyHint,
          updatedAt: '2026-12-26T00:00:00Z',
        }
        return send(res, 200, llmSettings)
      }
      if (req.url === '/api/workspaces/ws1/llm' && req.method === 'DELETE') {
        llmSettings = { provider: null, model: null, baseUrl: null, configured: false, keyHint: null, updatedAt: null }
        return send(res, 200, { ok: true })
      }
      if (req.url === '/api/workspaces/ws1/llm/test' && req.method === 'POST') {
        return send(res, 200, { ok: true, reply: 'pong' })
      }

      if (req.url === '/api/workspaces/ws1/playground/scenarios') {
        return send(res, 200, {
          scenarios: [{ id: 'sc1', title: 'Refund request', description: 'Issue a refund', prompt: 'Refund order 1042', requiresApproval: true }],
          llmConfigured: true,
        })
      }
      if (req.url === '/api/workspaces/ws1/playground/sessions' && req.method === 'GET') {
        return send(res, 200, [sessionView('sess1')])
      }
      if (req.url === '/api/workspaces/ws1/playground/sessions' && req.method === 'POST') {
        return send(res, 201, sessionView('sess1', { title: body.title ?? 'New session', agentId: body.agentId ?? 'agent1' }))
      }
      if (req.url === '/api/workspaces/ws1/playground/sessions/sess1' && req.method === 'GET') {
        return send(res, 200, sessionView('sess1'))
      }
      if (req.url === '/api/workspaces/ws1/playground/sessions/sess1' && req.method === 'DELETE') {
        return empty(res)
      }
      if (req.url === '/api/workspaces/ws1/playground/sessions/sess1/scenarios/sc1') {
        return send(res, 200, sessionView('sess1', { scenario: 'sc1' }))
      }
      if (req.url === '/api/workspaces/ws1/playground/sessions/sess1/messages') {
        return send(res, 200, sessionView('sess1', { entries: [{ role: 'user', content: body.content }] }))
      }
      if (req.url === '/api/workspaces/ws1/playground/sessions/sess1/decision') {
        return send(res, 200, sessionView('sess1', { status: body.approve ? 'APPROVED' : 'DENIED', entries: [{ note: body.note ?? null }] }))
      }
      if (req.url === '/api/workspaces/ws1/playground/sessions/sess1/resume') {
        return send(res, 200, sessionView('sess1', { status: 'RESUMED' }))
      }

      if (req.url === '/api/workspaces/ws1/policies') {
        return send(res, 200, [
          { id: 'p1', name: 'Support Safety Policy', version: 2, active: true, requireIntentCheck: true, maxActionsPerDay: 500, maxDailyAmount: 1000, rules: [] },
          { id: 'p0', name: 'Initial Policy', version: 1, active: false, requireIntentCheck: false, maxActionsPerDay: 500, maxDailyAmount: 1000, rules: [] },
        ])
      }
      if (req.url === '/api/workspaces/ws1/policy/test') {
        return send(res, 200, {
          effect: body.args?.amount > 100 ? 'ASK' : 'ALLOW', ruleId: 'rule-refund', ruleName: 'Refund guard',
          reason: 'Amount above threshold', intentCheckApplies: false, notes: [],
        })
      }
      if (req.url === '/api/workspaces/ws1/policy/shadow' && req.method === 'GET') {
        return send(res, 200, {
          name: 'Shadow draft', requireIntentCheck: true, maxActionsPerDay: 500, maxDailyAmount: 1000,
          rules: [], createdBy: 'u1', createdAt: '2026-12-25T00:00:00Z',
        })
      }
      if (req.url === '/api/workspaces/ws1/approvals/ap1/deny' && req.method === 'POST') {
        return send(res, 200, { id: 'ap1', status: 'DENIED', note: body.note ?? null })
      }
      if (req.url === '/gateway/v1/approvals/ap1' && req.method === 'GET') {
        return send(res, 200, { approvalId: 'ap1', status: 'DENIED', decision: 'DENY', note: 'too large' })
      }

      return send(res, 404, { error: 'not_found', message: 'Unknown mock route' })
    })
  })
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve))
  baseUrl = `http://127.0.0.1:${server.address().port}`
})

after(async () => {
  await new Promise((resolve) => server.close(resolve))
})

describe('@auctora/sdk', () => {
  it('completes signup, agent exchange, gateway ALLOW/ASK/DENY, delegation and MCP', async () => {
    const anonymous = new AuctoraClient({ baseUrl })
    const auth = await anonymous.signup({ name: 'A', email: 'a@b.com', password: 'correct-horse-42' })
    assert.equal(auth.token, 'human-jwt')
    const human = anonymous.withHumanToken(auth.token)

    assert.equal((await human.me()).user.email, 'a@b.com')
    const rotated = await human.rotateAgentSecret('ws1', 'agent1')
    assert.equal(rotated.clientSecret, 'auc_sk_secret')

    const agent = human.withAgentToken(
      (await anonymous.exchangeAgentToken({
        clientId: rotated.agent.clientId,
        clientSecret: rotated.clientSecret,
        intent: 'Check order 1042',
      })).accessToken,
    )
    const allow = await agent.executeAction({ tool: 'billing.get_order', arguments: { orderId: '1042' } })
    assert.equal(allow.status, 200)
    assert.equal(allow.outcome.decision, 'ALLOW')
    const ask = await agent.executeAction({ tool: 'billing.issue_refund', arguments: { amount: 250 } })
    assert.equal(ask.status, 202)
    assert.equal(ask.outcome.approvalId, 'ap1')
    const deny = await agent.executeAction({ tool: 'billing.issue_refund', arguments: { amount: 5000 } })
    assert.equal(deny.status, 403)
    assert.equal(deny.outcome.ruleId, 'rule-refund-deny')

    const delegated = await agent.delegate({ childAgentId: 'agent2', intent: 'Check order 1042' })
    assert.equal(delegated.depth, 2)
    assert.equal(delegated.parentJti, 'jti1')
    assert.equal((await agent.revokeDelegated('jti2')).revoked, 2)
    assert.equal((await agent.mcp('tools/list')).result.tools[0].name, 'billing.get_order')
  })

  it('covers policy, copilot, shadow, audit verification and raw JSONL export', async () => {
    const client = new AuctoraClient({ baseUrl, humanToken: 'human-jwt' })
    assert.equal((await client.getPolicy('ws1')).version, 1)
    assert.equal((await client.copilot('ws1', 'allow reads')).engine, 'heuristic')
    assert.equal((await client.clearShadow('ws1')).cleared, true)
    assert.equal((await client.verifyAudit('ws1')).valid, true)
    const anchor = await client.auditAnchor('ws1')
    assert.equal(anchor.algorithm, 'HMAC-SHA256')
    assert.equal((await client.exportAudit('ws1')).trim().split('\n').length, 2)
  })

  it('maps structured API errors to AuctoraError and injects DPoP proofs', async () => {
    const client = new AuctoraClient({ baseUrl, makeDpopProof: () => 'mock-dpop-proof' })
    await assert.rejects(
      () => client.me(),
      (err) => err instanceof AuctoraError && err.status === 401 && err.code === 'unauthorized',
    )
    const last = seen.at(-1)
    assert.equal(last.headers.dpop, 'mock-dpop-proof')
  })

  it('covers tools CRUD, credentials CRUD and LLM settings', async () => {
    seen.length = 0
    const client = new AuctoraClient({ baseUrl, humanToken: 'human-jwt' })

    assert.equal((await client.getTools('ws1')).length, 1)
    const created = await client.createTool('ws1', { name: 'billing.refund', title: 'Refund', category: 'WRITE' })
    assert.equal(created.id, 'tool2')
    assert.equal(created.title, 'Refund')
    const updated = await client.updateTool('ws1', 'tool2', { name: 'billing.refund', title: 'Refund v2' })
    assert.equal(updated.title, 'Refund v2')
    const toggled = await client.setToolEnabled('ws1', 'tool2', false)
    assert.equal(toggled.enabled, false)
    assert.deepEqual(await client.deleteTool('ws1', 'tool2'), { ok: true })

    assertCall('GET', '/api/workspaces/ws1/tools')
    assertCall('POST', '/api/workspaces/ws1/tools', { name: 'billing.refund', title: 'Refund', category: 'WRITE' })
    assertCall('PUT', '/api/workspaces/ws1/tools/tool2', { name: 'billing.refund', title: 'Refund v2' })
    assertCall('PATCH', '/api/workspaces/ws1/tools/tool2', { enabled: false })
    assertCall('DELETE', '/api/workspaces/ws1/tools/tool2')

    assert.equal((await client.getCredentials('ws1'))[0].hint, '••••4242')
    const cred = await client.createCredential('ws1', { name: 'Stripe', kind: 'API_KEY', value: 'sk_test_4242' })
    assert.equal(cred.hint, '••••4242')
    assert.equal(await client.deleteCredential('ws1', 'cred2'), undefined)
    assertCall('POST', '/api/workspaces/ws1/credentials', { name: 'Stripe', kind: 'API_KEY', value: 'sk_test_4242' })
    assertCall('DELETE', '/api/workspaces/ws1/credentials/cred2')

    assert.equal((await client.getLlmSettings('ws1')).configured, false)
    const saved = await client.saveLlmSettings('ws1', { provider: 'openai', model: 'gpt-4o', apiKey: 'sk-9999' })
    assert.equal(saved.configured, true)
    assert.equal(saved.keyHint, '••••9999')
    assert.equal((await client.getLlmSettings('ws1')).model, 'gpt-4o')
    assert.deepEqual(await client.testLlmSettings('ws1'), { ok: true, reply: 'pong' })
    assert.deepEqual(await client.deleteLlmSettings('ws1'), { ok: true })
    assert.equal((await client.getLlmSettings('ws1')).configured, false)
    assertCall('PUT', '/api/workspaces/ws1/llm', { provider: 'openai', model: 'gpt-4o', apiKey: 'sk-9999' })
    assertCall('POST', '/api/workspaces/ws1/llm/test', {})
    assertCall('DELETE', '/api/workspaces/ws1/llm')
  })

  it('covers playground sessions, scenarios, messages, decisions and resume', async () => {
    seen.length = 0
    const client = new AuctoraClient({ baseUrl, humanToken: 'human-jwt' })

    const catalog = await client.getPlaygroundScenarios('ws1')
    assert.equal(catalog.scenarios[0].id, 'sc1')
    assert.equal(catalog.llmConfigured, true)
    assert.equal((await client.getPlaygroundSessions('ws1'))[0].id, 'sess1')
    const session = await client.createPlaygroundSession('ws1', { agentId: 'agent1', title: 'Demo run' })
    assert.equal(session.title, 'Demo run')
    assert.equal((await client.getPlaygroundSession('ws1', 'sess1')).status, 'ACTIVE')
    assert.equal((await client.runPlaygroundScenario('ws1', 'sess1', 'sc1')).scenario, 'sc1')
    const messaged = await client.sendPlaygroundMessage('ws1', 'sess1', 'Refund order 1042')
    assert.equal(messaged.entries[0].content, 'Refund order 1042')
    const decided = await client.decidePlaygroundSession('ws1', 'sess1', { approve: false, note: 'Too large' })
    assert.equal(decided.status, 'DENIED')
    assert.equal((await client.resumePlaygroundSession('ws1', 'sess1')).status, 'RESUMED')
    assert.equal(await client.deletePlaygroundSession('ws1', 'sess1'), undefined)

    assertCall('GET', '/api/workspaces/ws1/playground/scenarios')
    assertCall('GET', '/api/workspaces/ws1/playground/sessions')
    assertCall('POST', '/api/workspaces/ws1/playground/sessions', { agentId: 'agent1', title: 'Demo run' })
    assertCall('GET', '/api/workspaces/ws1/playground/sessions/sess1')
    assertCall('POST', '/api/workspaces/ws1/playground/sessions/sess1/scenarios/sc1', {})
    assertCall('POST', '/api/workspaces/ws1/playground/sessions/sess1/messages', { content: 'Refund order 1042' })
    assertCall('POST', '/api/workspaces/ws1/playground/sessions/sess1/decision', { approve: false, note: 'Too large' })
    assertCall('POST', '/api/workspaces/ws1/playground/sessions/sess1/resume', {})
    assertCall('DELETE', '/api/workspaces/ws1/playground/sessions/sess1')
  })

  it('covers workspaces, overview, demo, policy versions/test, shadow, logout and approvals', async () => {
    seen.length = 0
    const client = new AuctoraClient({ baseUrl, humanToken: 'human-jwt' })

    assert.equal((await client.getWorkspaces())[0].id, 'ws1')
    assert.equal((await client.createWorkspace('New WS')).name, 'New WS')
    assert.equal((await client.getWorkspace('ws1')).role, 'OWNER')
    assert.equal((await client.renameWorkspace('ws1', 'Acme')).workspace.name, 'Acme')
    assert.equal((await client.getWorkspaceMembers('ws1'))[0].email, 'a@b.com')
    assert.equal((await client.getOverview('ws1')).agentsActive, 1)
    assert.equal((await client.demoStatus('ws1')).demoDataPresent, true)
    assert.equal((await client.resetDemoData('ws1')).ok, true)
    assert.equal((await client.deleteDemoData('ws1')).ok, true)
    assert.deepEqual(await client.logout(), { ok: true })

    assertCall('POST', '/api/workspaces', { name: 'New WS' })
    assertCall('PATCH', '/api/workspaces/ws1', { name: 'Acme' })
    assertCall('GET', '/api/workspaces/ws1/members')
    assertCall('GET', '/api/workspaces/ws1/overview')
    assertCall('GET', '/api/workspaces/ws1/demo')
    assertCall('DELETE', '/api/workspaces/ws1/demo')
    assertCall('POST', '/api/workspaces/ws1/demo/reset', {})
    assertCall('POST', '/api/auth/logout', {})

    const versions = await client.getPolicyVersions('ws1')
    assert.equal(versions.length, 2)
    assert.equal(versions[0].version, 2)
    const testResult = await client.testPolicy('ws1', { tool: 'billing.issue_refund', args: { amount: 250 } })
    assert.equal(testResult.effect, 'ASK')
    assertCall('GET', '/api/workspaces/ws1/policies')
    assertCall('POST', '/api/workspaces/ws1/policy/test', { tool: 'billing.issue_refund', args: { amount: 250 } })
    const shadow = await client.getShadow('ws1')
    assert.equal(shadow.createdBy, 'u1')
    assert.ok(shadow.createdAt)
    assertCall('GET', '/api/workspaces/ws1/policy/shadow')

    assert.equal((await client.deny('ws1', 'ap1', 'Too large')).status, 'DENIED')
    assertCall('POST', '/api/workspaces/ws1/approvals/ap1/deny', { note: 'Too large' })
    const polled = await client.withAgentToken('agent-jwt').pollApproval('ap1')
    assert.equal(polled.status, 'DENIED')
    assertCall('GET', '/gateway/v1/approvals/ap1')
  })
})
