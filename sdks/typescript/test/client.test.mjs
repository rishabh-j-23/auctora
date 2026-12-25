import assert from 'node:assert/strict'
import { after, before, describe, it } from 'node:test'
import { createServer } from 'node:http'
import { AuctoraClient, AuctoraError } from '../dist/index.js'

const seen = []
let server
let baseUrl

function send(res, status, body, contentType = 'application/json') {
  res.writeHead(status, { 'Content-Type': contentType })
  res.end(typeof body === 'string' ? body : JSON.stringify(body))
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
})
