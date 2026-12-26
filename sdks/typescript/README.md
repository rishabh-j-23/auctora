# @auctora/sdk

Typed TypeScript/JavaScript client for [Auctora](../../README.md)'s human API and agent gateway
(REST + MCP). Uses global `fetch` (Node 22+ or browser).

```bash
npm install
npm test        # tsc build + 3 local HTTP tests (no server needed)
```

## Quickstart

```ts
import { AuctoraClient, AuctoraError } from '@auctora/sdk'

const client = new AuctoraClient({ baseUrl: 'http://localhost:8080' })
const auth = await client.signup({ name: 'Ada', email: 'ada@example.com', password: 'correct-horse-42' })
const human = client.withHumanToken(auth.token)
const ws = auth.activeWorkspaceId

const rotated = await human.rotateAgentSecret(ws, (await human.listAgents(ws))[0].id)
const token = await client.exchangeAgentToken({
  clientId: rotated.agent.clientId,
  clientSecret: rotated.clientSecret,
  intent: 'Check order 1042',
})
const agent = human.withAgentToken(token.accessToken)

const { status, outcome } = await agent.executeAction({
  tool: 'billing.get_order',
  arguments: { orderId: '1042' },
})
// status 200 ALLOW, 202 ASK (outcome.approvalId), or 403 DENY

const child = await agent.delegate({ childAgentId: 'other-agent-id', intent: 'Check order 1042' })
await agent.revokeDelegated(child.jti)

const anchor = await human.auditAnchor(ws)
console.log(anchor.signature, (await human.verifyAudit(ws)).valid)
```

For deployments with DPoP enabled in Settings → Instance, pass `makeDpopProof(method, htu, accessToken)` returning an
ES256 RFC 9449-style `dpop+jwt` proof (with `htm`, `htu`, `ath`, `iat`, `jti`); the client attaches it as
the `DPoP` header on token exchange and gateway calls. API failures throw `AuctoraError` with `status`,
`code` and `message`.
