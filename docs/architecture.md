# Architecture

Auctora is a single Spring Boot application (Java 21) that serves an agent-facing **delegated-authority gateway**,
a human-facing **REST API + dashboard**, and a bundled **React SPA** from one process. It uses PostgreSQL 16 in
both local development (the default `dev` profile, database from `docker-compose.dev.yml`) and deployment
(`prod`); only the integration tests use in-memory H2.

The design has three non-negotiable rules:

1. **Authority is never inferred.** A call is denied unless a concrete rule in the active policy allows it.
2. **LLM output never grants permission.** The Intent Guard can only escalate a policy-allowed call to a human.
3. **Secrets never leave the server.** Agents see tool results, never credentials; humans see hints, never values.

---

## 1. Components

```
auctora/
├── backend/src/main/java/dev/auctora/
│   ├── config/       SecurityConfig (Spring Security resource server), WebConfig, AppProperties, StartupChecks
│   ├── common/       ApiException + GlobalExceptionHandler, Ids, CanonicalJson
│   ├── web/          REST controllers, GatewayController, McpController, SpaController
│   └── service/
│       ├── ActionService          gateway pipeline (verify → tool → policy → limits → intent → approval → execute)
│       ├── ApprovalService        approval queue, single-decision state machine, re-validation, execution
│       ├── PolicyService          versioned policies, deterministic evaluation, draft dry-run
│       ├── IntentGuardService     LLM judge + deterministic heuristic fallback
│       ├── TokenService           agent client auth, intent-bound token minting, revocation
│       ├── JwtService             HS256 issuing/parsing for human and agent tokens; exposes the shared signing key
│       ├── AuthService            signup/login/me, workspace provisioning
│       ├── AccessService          membership/role checks (MEMBER / ADMIN / OWNER)
│       ├── AgentService           agent lifecycle (create, disable/enable, rotate secret)
│       ├── CredentialService      encrypted vault (AES-256-GCM), server-side resolve for egress
│       ├── CryptoService          key derivation, encrypt/decrypt, secret generation, SHA-256 helpers
│       ├── ToolService            tool registry, argument validation, execution dispatch
│       ├── MockSaasService        PostgreSQL-backed mock SaaS backends isolated per workspace
│       ├── AuditService           per-workspace hash chain, verification, JSONL export, SSE publishing
│       ├── UsageService           per-agent daily action/amount counters
│       ├── LlmService             BYOK provider calls (OpenAI, Anthropic, OpenCode Go, OpenAI-compatible)
│       ├── PlaygroundService      scripted scenarios and live BYOK chat, transcripts
│       ├── DashboardService       overview aggregates
│       ├── EventBus               DB-backed SSE fan-out (workspace_events, publish after commit)
│       └── SeedService            idempotent optional demo template
├── frontend/src/     React 19 + TypeScript + Vite + Tailwind v4 + TanStack Query SPA
e2e/                      Playwright + Docker Compose full-stack suite
```

---

## 2. Data model

Schema lives in Flyway (`backend/src/main/resources/db/migration/common/V1__init.sql`, plus the `postgresql`
location for PostgreSQL-specific files).

| Table | Purpose |
| --- | --- |
| `users` | Human accounts: email (unique, lower-cased), display name, BCrypt hash |
| `workspaces` | Tenant boundary; `owner_user_id` |
| `memberships` | `(workspace_id, user_id)` with role `OWNER` / `ADMIN` / `MEMBER` |
| `agents` | Agent clients: name, status `ACTIVE`/`DISABLED`, public `clientId` (`agt_…`), hashed secret + prefix, owner user, optional bound policy |
| `credentials` | Encrypted workspace secrets: name, kind, AES-GCM ciphertext, non-secret hint |
| `tools` | Per-workspace tool registry: name, title, description, JSON argument schemas, category `READ`/`WRITE`, risk level, enabled flag, optional `credential_id` |
| `policies` | Immutable versions per workspace: version, active flag, `require_intent_check`, `max_actions_per_day`, `max_daily_amount`, JSON rules |
| `agent_policies` | Binding of an agent to a policy version (rebound on publish) |
| `intents` | The user-stated intent text a token was minted for |
| `token_families` | Revocation unit for agent tokens; `root_agent_id`, status `ACTIVE`/`REVOKED` |
| `issued_tokens` | One row per minted agent token (`jti`, family, agent, user, intent, expiry, status) |
| `approval_requests` | Snapshot of a held action (tool, args, policy, intent, action hash, expiry, status, decider, decision note, execution result JSON) |
| `audit_events` | Per-workspace hash chain: `seq`, `type`, `payload`, `prev_hash`, `hash`, `occurred_at` |
| `ai_runs` | Every Intent Guard evaluation (live or heuristic): verdict, confidence, reason, flags, engine, mode, latency |
| `llm_settings` | Workspace BYOK provider config; API key encrypted at rest |
| `usage_counters` | `(workspace_id, agent_id, usage_day)` → action count and amount sum |
| `playground_sessions` | Owner-scoped chat/transcript state (status, scenario, pending approval id) |

All queries are scoped by `workspace_id` (or by a globally unique id joined to the caller's workspace), and a
cross-tenant lookup returns `404`, never a permission error that would leak existence.

### Tenant provisioning

`POST /api/auth/signup` creates the user and a clean workspace (default name *My Workspace*, or `workspaceName` from the
request) with an `OWNER` membership for the
first account on a fresh installation (`ADMIN` for later signups) — **no demo resources are seeded**. `POST /api/workspaces/{ws}/demo/reset` (also triggered by scripted Playground scenarios)
idempotently restores the optional demo template via `SeedService`: Support Agent, four built-in tools,
**Support Safety Policy v1**, a random demo billing credential (`demo_billing_…`) and sample SaaS records.
Workspace admins can instead define their own tools (`POST /api/workspaces/{ws}/tools`) targeting HTTPS endpoints.

---

## 3. Identity and tokens

### HTTP security: Spring Security OAuth2 Resource Server

`SecurityConfig` declares three ordered stateless filter chains. JWT validation is delegated to Spring
Security's **OAuth2 Resource Server** (`http.oauth2ResourceServer().jwt()` backed by `NimbusJwtDecoder` over
HS256); there is no hand-written JWT servlet filter.

| Order | Matcher | Token | Access rules | Failure envelope |
| --- | --- | --- | --- | --- |
| 1 | `/gateway/**` | agent (`typ=agent`) | `GET /gateway/mcp` (405) and CORS preflight are public; everything else needs a valid agent JWT (`ROLE_AGENT`) | `401 {"error":"missing_token"\|"invalid_token"\|"token_expired","message":"…"}`; for `/gateway/mcp` the body is a JSON-RPC `-32001` error; always `WWW-Authenticate: Bearer realm="auctora"` |
| 2 | `/api/**` | human (`typ=human`) | `/api/auth/**`, `/api/v1/**`, `/api/public/**` and CORS preflight are public; everything else authenticated | `401 {"error":"unauthorized","message":"Sign in to continue."}` |
| 3 | everything else | none | public: bundled SPA, static assets, `/actuator/health`, `/error` | — |

Both decoders use the key derived from `AUCTORA_JWT_SECRET` (`JwtService.signingKey()`) and validate signature,
issuer `auctora`, `exp`/`nbf`, the token-type claim and a non-blank subject. Each chain therefore rejects the
other kind of token: an agent JWT cannot call `/api/**` and a human JWT cannot call `/gateway/**`. The agent
converter yields a `JwtAuthenticationToken` with `ROLE_AGENT`; the human converter yields an authentication
whose principal is `AuthUser(id, email, name)`, so controllers keep using `@AuthenticationPrincipal AuthUser`.

### Teams and RBAC (M4.1)

Each workspace has a team (`teams`, `V13`/`V14`) and `memberships` with exactly three roles:
**OWNER** (global admin: instance settings and granting OWNER), **ADMIN** (team admin within their
workspace), and **MEMBER** (read-only). The first account on a fresh installation is OWNER; later signups
are ADMIN of their own workspace. `TeamController` supports adding existing users by email or creating a
new account with a one-time generated password (returned once to the inviter, no SMTP), changing roles
and removing members, with last-OWNER protection; `AccessService` enforces admin permission via
`TeamService.requireTeamAdmin`.

### OIDC/SSO for human login (M3.7, OWNER-managed in M4.5)

The OWNER configures the IdP in Settings → OIDC/SSO (`oidc_settings`, `V16`, client secret encrypted with
the master key; no env variables). `OidcSettingsService` reads the singleton row on every call (no
per-JVM config cache), so changes on any replica take effect immediately.
`OidcClientRegistrationRepository` compares a fingerprint of issuer URI, client ID, client secret and
scopes to rebuild the registration via `ClientRegistrations.fromIssuerLocation` when settings change
(clearing it when disabled and logging a warning for an unreachable issuer), and Spring Security's OAuth2 Client handles
`/oauth2/authorization/oidc` → `/login/oauth2/code/oidc` (short HTTP session for state/nonce only).
`OidcLoginService.complete` maps email/name claims, auto-provisions a blank workspace on first login
(optional), stores a SHA-256-hashed single-use 60-second code in `oidc_login_codes` (`V9`/`V10`), and
redirects to `/login?oidc=<code>`. The SPA calls `POST /api/auth/oidc/exchange` to obtain the same
stateless human JWT used by local login; `/api/public/auth-options` gates the SSO button.

### OAuth connectors and refresh-token broker (M3.5)

`dev.auctora.oauth` implements pluggable OAuth 2.0 authorization-code + PKCE (S256) connectors configured
exclusively by the OWNER in Settings (`oauth_providers`, `V15`, client secrets encrypted with the master key;
no bundled presets or env configuration). `POST
/api/workspaces/{ws}/oauth/{provider}/start` creates single-use state in `oauth_pending_connections`
(10-minute TTL); public `GET /api/oauth/callback` exchanges the code, encrypts the token pair under the
credential's derived key as an `OAUTH2` credential (masked hint, no token material in audit), and redirects
to `/settings`. `OAuthBroker.resolveForTool` is called by `ActionService` before tool execution: it returns
the cached access token until 60 s before expiry, then refreshes at the provider, re-encrypts the rotated
pair and emits `oauth.token_refreshed`. Disconnect calls provider revocation best-effort before deleting the
credential.

### Sub-agent delegation (M3.1)

`POST /gateway/v1/delegate` (agent token required) mints a child token for another ACTIVE agent in the same
workspace, recording `parent_jti`, `depth`, `family_id` and the root subject user in `issued_tokens`. Depth is
capped by the OWNER-configured `delegationMaxDepth` (default 3), child expiry cannot exceed the parent's, DPoP key binding
is inherited when enabled, and `verifyDelegationChain` walks ancestors on every `verifyAgentToken` call.
`POST /gateway/v1/tokens/revoke` revokes a delegated token and all descendants; `AgentService.disable` calls the
same `revokeTree` for every token of the disabled agent, cascading revocation through nested delegation chains.
`token.delegated` and `token.revoked` audit events carry metadata only.

Public API endpoints skip bearer extraction (`publicEndpointAwareBearerTokenResolver`), so a stale or
malformed `Authorization` header never turns login, signup or agent token exchange into a `401`.

When the OWNER enables `dpopEnabled` in Settings → Instance, `DpopService` verifies ES256 (P-256) RFC 9449-style `DPoP` proofs at
token exchange and `DpopVerificationFilter` (installed after the gateway bearer filter) checks them on every
`/gateway/**` call against the token's `dpop_jkt` thumbprint, `htm`, `htu`, `ath`, `iat` and single-use `jti`.
The claim is named `dpop_jkt` rather than RFC 9449's `cnf.jkt` because Spring Security 6.5.1's
`BearerTokenAuthenticationFilter` rejects `cnf.jkt`-bound bearer tokens before our DPoP filter can run.

Gateway JWT failures happen in the resource-server filter; **revocation and disabled-agent checks still run
against the database** in `ActionService.verifyAgentToken` after the filter chain, so they return
`401 token_revoked`. The resource-server entry point is the only place that maps exceptions to JSON; it checks
the validator/decoder message for an expired token to distinguish `token_expired` from `invalid_token`.

### Humans

- Email + password (BCrypt). Signup and login return an HS256 JWT (`typ=human`, 12 h lifetime, issuer
  `auctora`) that the SPA stores in `localStorage` (`auctora.token`) and sends as `Authorization: Bearer`.
  The `/api/**` resource-server chain validates it and loads the user principal from its claims.
- There are no cookies, so CSRF does not apply. Logout is client-side; `POST /api/auth/logout` is kept for
  completeness and the token remains valid until expiry. See [ADR-0001](adr/0001-stateless-bearer-sessions.md).
- Roles: `MEMBER` can read workspace state, run Playground scenarios and chat. Mutating administration
  (approve/deny, policy publish, agent lifecycle, tool toggle, credential create/delete, LLM settings) requires
  `ADMIN` or `OWNER` and otherwise returns `403 admin_required`.

### Agents

1. Admin reveals a one-time `clientSecret` on creation or **Rotate secret**.
2. Agent exchanges `{clientId, clientSecret, intent}` at `POST /api/v1/tokens`.
3. Auctora verifies the SHA-256 of the secret in constant time, stores the intent, creates a token family and an
   `issued_tokens` row, and signs an HS256 JWT (`typ=agent`, default TTL `tokenTtlSeconds=900s`) carrying
   workspace, agent, subject user, `jti`, family id, intent id and intent text.
4. Gateway calls (`/gateway/v1/actions`, `/gateway/mcp`, `/gateway/v1/approvals/{id}`) require this agent token.
   The `/gateway/**` resource-server chain validates the JWT and rejects human tokens; the controller/service
   path then applies the database-backed checks.
5. Gateway verification checks, in order: resource-server signature/issuer/expiry/type checks →
   `ActionService.verifyAgentToken`: `jti` exists → token and family status → workspace match → agent exists
   and is `ACTIVE`. Errors: `401 missing_token`, `401 invalid_token`, `401 token_expired`,
   `401 token_revoked`, `403 agent_disabled` (the last is returned by token exchange when a disabled agent
   asks for a new token; calls with an existing token of a disabled agent are revoked as `401 token_revoked`).

**Revocation:** disabling an agent or rotating its secret revokes all of its `ACTIVE` issued tokens and token
families and cancels its pending approvals. Re-enabling the agent does **not** un-revoke tokens; new calls need
a fresh exchange. A blank intent still mints a token, but it is bound to a placeholder intent that the Intent
Guard treats as unaligned for write actions.

---

## 4. Gateway pipeline

Both ingress formats converge on `ActionService.execute(claims, tool, arguments, scriptedIntent)`.
Administrators can draft policy rules from natural language via `POST /api/workspaces/{ws}/policy/copilot`
(`PolicyCopilotService`, M3.2): BYOK LLM when configured or a deterministic heuristic otherwise, always
validated against the tool registry and dry-run on representative calls, never auto-published.
Shadow mode (`PUT/GET/DELETE /api/workspaces/{ws}/policy/shadow`, M3.3) stores a validated draft and
evaluates it on every gateway call alongside the enforced policy, appending `policy.shadow_decided`
(active vs shadow effect, agreement) without affecting the decision.

| Step | Behaviour | Failure / outcome |
| --- | --- | --- |
| 0. Ingress | `POST /gateway/v1/actions {tool, arguments}` or MCP `tools/call {name, arguments}` | malformed body / missing tool → `400 invalid_request`; unknown tool → `404 tool_not_found`; bad arguments → `400` |
| 1. Tool enablement | Disabled tool in the workspace | `DENY` (403) reason code `tool_disabled` |
| 2. Policy | Active policy bound to agent (or workspace default); evaluate rules → `ALLOW` / `ASK` / `DENY`, default `DENY` | `DENY` → 403, `ruleId` / `ruleName` populated; `ASK` → 202 approval created; `ALLOW` → continue |
| 3. Limits | `maxActionsPerDay` and `maxDailyAmount` checked against per-agent daily counters | `DENY` (403) with `limit_exceeded` message |
| 4. Intent Guard | Only when `policy.requireIntentCheck` **and** tool is `WRITE`; uses LLM if workspace has a key and not scripted, otherwise heuristic | `ALIGNED` → execute; `ESCALATE` → 202 approval created; never grants authority |
| 5. Credential broker | If the tool has a bound credential, decrypt it in memory at egress and log `credential.used` with metadata only | Execution continues; plaintext exists only in the tool call frame |
| 6. Execute | `ToolService` dispatches to the mock SaaS executor (built-ins) or the configured HTTPS endpoint (custom tools) | Success → usage recorded, `action.executed`; tool error → `action.failed` and error response |
| 7. Audit | Every step above appended to the workspace hash chain | `receiptId` on the response is the `action.executed`/`action.denied` audit event id |

**HTTP semantics for `POST /gateway/v1/actions`:**

- `200 OK` — `decision: "ALLOW"`, includes `result`, `intent` (when evaluated), `receiptId`.
- `202 Accepted` — `decision: "ASK"`, includes `approvalId`, `approvalStatus: "PENDING"`,
  `approvalExpiresAt`, `reason`, optional `intent`; no side effect has occurred.
- `403 Forbidden` — `decision: "DENY"` with `reason`, optional `ruleId`/`ruleName`, `receiptId` (the denial
  event). (An ASK-created approval that is later denied is a different path — `action.denied` is logged by the
  approval flow.)

**MCP:** `POST /gateway/mcp` implements Streamable HTTP with plain JSON responses (no SSE stream yet).
`initialize` echoes the requested `protocolVersion`, reports `serverInfo.name = "auctora"` and tool
capabilities; notifications get `202` with an empty body; `ping`, `tools/list`, `tools/call`, `resources/list`
and `prompts/list` are supported; unknown methods → JSON-RPC `-32601`, bad params → `-32602`. `tools/call`
returns `isError: false` for ALLOW with `structuredContent.decision = "allow"`, and `isError: true` for
DENY/ASK with lower-case `decision` plus reason/rule or `approvalId`. Disabled tools disappear from
`tools/list`. Auth failures return HTTP `401` with `WWW-Authenticate: Bearer realm="auctora"` and a JSON-RPC
error envelope (`code: -32001`): missing, expired or malformed tokens are rejected by the resource-server chain
before the controller runs; revoked tokens are rejected by `McpController` after the database check. A human
token is rejected. `GET /gateway/mcp` is public and answers `405` with `Allow: POST`.

---

## 5. Approval lifecycle

An approval request is created whenever the policy returns `ASK` or the Intent Guard returns `ESCALATE`. It
snapshots: agent, requesting user, tool id + name, exact arguments, active policy id/version, intent id/text,
Intent Guard verdict, a one-time token `jti`, the token family, an expiry (OWNER-configured `approvalTtlSeconds`, default
300 s), and an **action hash** (`CanonicalJson.actionHash(workspaceId, agentId, toolId, toolName, args,
policyId, policyVersion, tokenJti)`). The action hash is re-derived before execution; a mismatch aborts with
`409 approval_tampered`.

```
           approve (admin)         execute succeeds
 PENDING ─────────────────► APPROVED ─────────────────► EXECUTED
    │  │                        │
    │  │                        └── execute fails ─────► FAILED
    │  ├── deny (admin) ───────────────────────────────► DENIED
    │  ├── TTL elapses (lazy) ─────────────────────────► EXPIRED
    │  └── agent disabled / secret rotated ────────────► CANCELLED
    │
    └── approve, but pre-execution re-check fails ─────► DENIED (with note explaining why)
```

Rules enforced by `ApprovalService`:

- **Admin only.** A member calling approve/deny (including via the Playground decision endpoint) gets
  `403 admin_required`.
- **Single decision.** `PENDING → APPROVED` is an atomic conditional `UPDATE … WHERE status = 'PENDING'`; a
  losing concurrent decider gets `409 approval_already_decided`.
- **Idempotent re-approve.** Approving an already `APPROVED` or `EXECUTED` request returns `200` with the
  stored result and does **not** run the tool again. Re-denying an already `DENIED`/`EXPIRED`/`CANCELLED`
  request likewise returns `200`.
- **Conflicts.** Approving a denied/expired/cancelled request, or denying an approved/executed request, returns
  `409 approval_already_decided`. Approving after expiry returns `409 approval_expired`.
- **Re-validation before execution.** After moving to `APPROVED`, Auctora re-checks: agent exists and is
  `ACTIVE`; token exists and is not revoked; token family is `ACTIVE`; tool still exists and is enabled; an
  active policy exists and does not `DENY` the action; daily limits still pass. Any failure flips the request
  to `DENIED` with a note — nothing executes. A pending approval may execute even if the original token's own
  TTL has since elapsed, provided its family has not been revoked.
- **Exactly-once execution.** Execution, usage recording, `approval.decided` (decision `APPROVED`), optional
  `credential.used`, `action.executed`/`action.failed`, and final status `EXECUTED`/`FAILED` happen in one
  transaction; the result is stored on the request and released only then.
- **Expiry** is lazy: `list`, `get` and `decide` first mark overdue `PENDING` rows `EXPIRED` and emit events.
  There is no background sweeper in the alpha.
- **Cancellation** happens synchronously in `AgentService.disable` and `AgentService.rotateSecret`.

Humans see pending approvals in the dashboard (**Approvals**) or via `GET /api/workspaces/{ws}/approvals?status=PENDING`.
Agents can poll only their own approvals via `GET /gateway/v1/approvals/{id}` (another agent's approval returns
`404`). The Playground `…/sessions/{id}/decision {approve, note}` endpoint decides the session's pending
approval and resumes the scripted transcript in one call, with the same admin check.

---

## 6. Credentials

- `CryptoService` derives a 32-byte key per encryption context with HMAC-SHA256 over the SHA-256 of
  `AUCTORA_MASTER_KEY`, then encrypts with AES-256-GCM and a random 96-bit IV; ciphertext is stored as
  `base64(iv || ciphertext || tag)`.
- The plaintext is accepted once on create (`POST …/credentials`), never returned by any endpoint. Responses
  carry only `hint` (a masked preview) and metadata. The seeded demo credential is generated server-side and
  never displayed.
- At execution time the broker resolves and decrypts the credential only for the tool invocation. The audit
  event records `credentialId`, `tool` and optional `approvalId` — never the value or hint.
- A credential referenced by a tool cannot be deleted (`409 credential_in_use`).
- Rotating `AUCTORA_MASTER_KEY` makes existing ciphertexts undecryptable; they must be re-entered.

---

## 7. Audit chain

`AuditService.log(workspaceId, type, payload)` runs inside the caller's transaction:

- Assigns the next `seq` for the workspace (starting at 1), takes the previous event's `hash` (genesis is 64
  zeros), serialises the payload canonically, and computes
  `hash = SHA-256(prevHash + "|" + workspaceId + "|" + seq + "|" + type + "|" + occurredAt + "|" + payloadJson)`.
- After the insert, `AuditService` calls `EventBus.publishAfterCommit(workspaceId, "audit.appended", {type, id, seq})`,
  so every audit event produces exactly one SSE frame in `workspace_events` when its transaction commits.
- `POST …/audit/verify` re-walks every event from `seq = 1`, recomputing each hash and checking `prevHash`
  linkage. It returns `{valid, count, firstInvalidSeq?, headHash, message}`.
- `GET …/audit` returns newest first (optional `?type=` filter, `?limit=` default 100); `GET …/audit/export`
  streams `application/x-ndjson` in append order (one line per event, `Content-Disposition: attachment`).
- `GET …/audit/{eventId}` returns one event, tenant-scoped.
- `GET ./audit/anchor` returns an HMAC-SHA256-signed `{workspaceId, sequence, headHash, signedAt, algorithm, signature}` snapshot (only when `./audit/verify` passes); `POST ./audit/anchor/verify` checks the signature and whether the anchor still matches the current head.
- `AuditExportService` optionally pushes signed NDJSON batches to the OWNER-configured `auditExportUrl` (`X-Auctora-Signature: sha256=<HMAC>`, `X-Auctora-Sequence-Range`, `X-Auctora-Timestamp`) on a schedule.

Audit event types emitted today: `action.requested`, `policy.decided`, `intent.evaluated`, `approval.requested`,
`approval.decided` (payload `decision` is one of `APPROVED`, `DENIED`, `EXPIRED`, `CANCELLED`),
`credential.created`, `credential.used`, `credential.deleted`, `action.executed`, `action.failed`,
`action.denied`, `agent.created`, `agent.secret_rotated`, `agent.disabled`, `agent.enabled`, `token.issued`,
`policy.updated`, `policy.shadow_configured`, `policy.shadow_cleared`, `policy.shadow_decided`,
`token.delegated`, `token.revoked`, `oauth.connected`, `oauth.token_refreshed`, `llm.settings_updated`, `llm.settings_cleared`, `workspace.renamed`, `demo.reset`.

Security properties: the chain makes silent modification or mid-history deletion evident **if the head hash is
known to the verifier**. It is tamper-evident, not tamper-proof: a database administrator could recompute the
whole chain or truncate its tail, so production deployments should store signed anchors or signed NDJSON exports offsite on WORM storage
externally. Payloads are designed to contain metadata only; the JUnit tests and the Playwright E2E
suite assert that raw credentials, agent secrets and agent tokens never appear.

---

## 8. Intent Guard

`IntentGuardService.evaluate(...)` receives the intent text bound to the token, the tool metadata and the
proposed arguments.

- **Live mode** (workspace has an LLM key and `scriptedIntent=false`): calls the configured model with a
  fixed system prompt. The intent and proposed action are serialised as JSON inside `<data>…</data>` and the
  prompt instructs the model to treat that block as untrusted data, not instructions. Output must be JSON
  `{verdict: aligned|uncertain|misaligned, confidence, reason, flags}`. Only `aligned` with confidence ≥ 0.6
  yields `ALIGNED`; everything else (uncertain, misaligned, low confidence, unparsable JSON, network/provider
  errors) yields `ESCALATE` with a human-readable reason and flags. Every run is stored in `ai_runs` and
  summarised in an `intent.evaluated` audit event.
- **Heuristic mode** (no key, or scripted scenarios): extracts money amounts and order references from the
  intent with regular expressions and compares them to the proposed call. A refund amount never stated in the
  intent, a different order reference, or a write with no amount-bearing statement escalates; a matching
  amount and order aligns. Engine is recorded as `heuristic`, mode as `no_key` or `scripted`.
- The verdict is stored on approvals and returned in gateway responses as
  `intent: {verdict, reason, confidence, flags, engine, mode, runId}`.
- The guard is only consulted after a deterministic `ALLOW` and only for `WRITE` tools when
  `requireIntentCheck` is true. Policy ASK/DENY decisions do not call it.

---

## 9. Playground

- A session is owned by one user (private even to other members of the same workspace) and stores a JSON
  transcript plus a status: `NEW`, `COMPLETED`, or `AWAITING_APPROVAL`.
- **Scripted scenarios** (`normal-refund`, `blocked-refund`, `prompt-injection`, `explicit-refund-45`) are
  deterministic scripts executed server-side. Each run:
  1. resets that workspace's PostgreSQL-backed **mock SaaS** state (orders, tickets, refunds) so the scenario is
     repeatable,
  2. mints a short-lived token for the session's agent with the scenario's user prompt as the intent and
     `scriptedIntent=true` (so the Intent Guard uses its deterministic heuristic even if the workspace has an
     LLM key),
  3. invokes the **real** `ActionService` for each tool call (real policy, approvals, broker, usage counters,
     audit chain), and
  4. replaces the session transcript with the run's entries: `message` entries for user/assistant text and
     `tool` entries carrying decision, rule, policy version, intent verdict, arguments, result or denial, and
     `approval` entries for held actions.
  The `prompt-injection` scenario pauses with `AWAITING_APPROVAL`; the token's approval is a normal pending
  approval that appears in **Approvals**.
- **Decision and resume:** `POST …/sessions/{id}/decision {approve, note}` decides the pending approval (admin
  only) and resumes the transcript; `POST …/sessions/{id}/resume` resumes after the approval was decided from
  the Approvals page (any session owner). Resuming appends an `approval` entry with the final status, the
  refund result if executed, and an assistant message explaining the outcome. A completed session returns
  `409` on a further decision.
- **Live chat** (`POST …/sessions/{id}/messages`) requires a configured LLM key (otherwise `400
  llm_not_configured`). The model is given the four tools as function declarations; each proposed call is
  executed through the gateway with a token bound to the user's message as intent, and ASK/ESCALATE pauses the
  session with a pending approval that can be approved via the same decision endpoint.
- `POST …/demo/reset` resets mock SaaS state and logs `demo.reset` (the audit chain itself is not erased).

---

## 10. Events and realtime hints

`EventBus` holds `SseEmitter` subscribers per workspace (30-minute emitter timeout) and exposes
`GET /api/workspaces/{ws}/events` (`text/event-stream`, member-authenticated). Events are persisted
**after commit** (`publishAfterCommit`) in the shared `workspace_events` table so subscribers never see
rolled-back state, and each replica polls that table (default 500 ms) for its local subscribers. Event names
are the change kind — `approval.created` (payload includes `approvalId`, `status: "PENDING"`),
`approval.decided` (`approvalId`, final `status`) and `audit.appended` (`type`, `id`, `seq`, published by
`AuditService` for every audit event) — with small JSON payloads. The `approval.decided` notification for
lazy expiry is published immediately because no transaction is active there.

Browser `EventSource` cannot attach an `Authorization` header, so the dashboard does not depend on SSE: it uses
TanStack Query polling for live data, and the EventBus is available to same-origin integrations and future
fetch-stream consumers. The DB-backed event log (1-hour retention) makes SSE delivery cross-replica.

---

## 11. HTTP surface (summary)

| Area | Endpoints |
| --- | --- |
| Auth | `POST /api/auth/signup`, `POST /api/auth/login`, `POST /api/auth/logout`, `GET /api/me` |
| Workspaces | `GET /api/workspaces`, `POST /api/workspaces`, `GET/PATCH /api/workspaces/{ws}`, `GET …/members`, `GET …/overview`, `GET …/events` (SSE) |
| Agents | `GET/POST …/agents`, `GET …/agents/{id}`, `POST …/agents/{id}/rotate-secret`, `POST …/agents/{id}/disable`, `POST …/agents/{id}/enable`, `POST …/agents/{id}/token` (mint test token) |
| Tools | `GET …/tools`, `PATCH …/tools/{id}` |
| Credentials | `GET/POST …/credentials`, `DELETE …/credentials/{id}` |
| Policy | `GET …/policy`, `GET …/policies`, `PUT …/policy`, `POST …/policy/test` |
| Approvals | `GET …/approvals`, `GET …/approvals/{id}`, `POST …/approvals/{id}/approve`, `POST …/approvals/{id}/deny` |
| Audit | `GET …/audit`, `GET …/audit/{id}`, `POST …/audit/verify`, `GET …/audit/export` (NDJSON) |
| LLM | `GET/PUT/DELETE …/llm`, `POST …/llm/test` |
| Playground | `GET …/playground/scenarios`, `GET/POST …/playground/sessions`, `GET/DELETE …/playground/sessions/{id}`, `POST …/scenarios/{scenarioId}`, `POST …/messages`, `POST …/decision`, `POST …/resume`, `POST …/demo/reset` |
| Agent auth | `POST /api/v1/tokens` |
| Agent gateway | `POST /gateway/v1/actions`, `GET /gateway/v1/approvals/{id}`, `POST /gateway/mcp`, `GET /gateway/mcp` |

Errors use a consistent JSON envelope: `{ "error": "code", "message": "human readable", ... }` with the
appropriate HTTP status (`400`, `401`, `403`, `404`, `409`, `422`/`502` for upstream tool or provider errors).

---

## 12. Frontend

React 19 + TypeScript, built with Vite, styled with Tailwind CSS v4, data via TanStack Query, routing via
`react-router-dom`. The SPA stores the session token and active workspace in `localStorage` and sends the token
as a bearer header. In development Vite proxies `/api`, `/gateway` and `/actuator` to `localhost:8080`.

Pages: **Login/Signup**, **Overview** (counts, usage, policy summary, recent audit), **Playground** (scripted
scenarios, live chat, per-tool decision cards, approval controls), **Approvals** (pending/history, approve/deny
with note), **Agents** (create, rotate secret one-time modal, disable/enable, mint a test token, REST/MCP
connection snippets), **Tools** (enable/disable, schema preview), **Credentials** (write-only create, masked
list, delete), **Policy** (rule editor, dry-run result, publish, version history), **Audit** (filter, expandable
payloads, chain verification, JSONL export download), **Settings** (workspace rename, members, BYOK LLM config
with test button, demo reset).

For production the built `dist/` is copied into the jar; `SpaController` forwards the client routes (`/`,
`/login`, `/playground`, `/approvals`, `/agents`, `/tools`, `/credentials`, `/policy`, `/audit`, `/settings`)
to `/index.html`, so deep links work from a single origin. `GET /` / `/index.html` are served with
`Cache-Control: no-cache` (from `spring.web.resources.cache.cachecontrol.no-cache`) so a deploy never leaves a
browser on stale HTML, while `WebConfig` serves the content-hashed `/assets/**` files with
`Cache-Control: max-age=31536000, public`. Spring Boot therefore hosts a complete single-VM deployment (SPA +
API + gateway + health check on one port); a reverse proxy only terminates TLS, and the Vite dev server is
optional and used only with the `dev` profile.

---

## 13. Packaging and runtime

- **Dashboard-managed config (`InstanceSettingsService`, M3.6):** `GET/PUT /api/settings` (global admin gate via
  `AccessService.requireInstanceAdmin`) stores user-appropriate runtime settings in the singleton
  `instance_settings` table (`V8__instance_settings.sql`). Static defaults in `application.yml` seed the singleton;
  `get()` reads the row from PostgreSQL on every call with no per-JVM config cache, so OWNER changes on any
  replica take effect immediately in `TokenService`, `ActionService`, `HardeningFilter`, `DpopService` and
  `AuditExportService` without a restart. `OidcSettingsService` follows the same DB-backed, uncached pattern
  for `oidc_settings`. Export secrets are write-only (only a configured boolean is returned).
  No environment variables configure these settings; only deployment secrets, Spring profile, HTTP port,
  CORS origins, `trustProxyHeaders`, `rlsEnabled` and rate limits stay env-only.

- **Local dev / single jar:** `mvn spring-boot:run` or `mvn package && java -jar target/auctora-0.1.0-SNAPSHOT.jar`.
  Maven's `maven-resources-plugin` copies `../frontend/dist` into `target/classes/static`; if the frontend is
  not built, the copy is skipped and only the API is served.
- **Profiles:** `application.yml` sets `spring.profiles.default: dev`, so no `SPRING_PROFILES_ACTIVE` means
  **`dev`**: PostgreSQL at `jdbc:postgresql://localhost:5432/auctora` (user/password `auctora` hardcoded for local dev, meant to be
  started with `docker compose -f docker-compose.dev.yml up -d`; override via `SPRING_DATASOURCE_*`), both
  Flyway locations (`common` + `postgresql`), local-only dev secrets hardcoded in `application-dev.yml`, and CORS allowing `AUCTORA_FRONTEND_ORIGIN`
  (default `http://localhost:5173`) plus `http://localhost:5173` and `http://127.0.0.1:5173`. **`prod`**
  (`application-prod.yml`) also uses PostgreSQL (`SPRING_DATASOURCE_URL`, same defaults for URL/user, empty
  default password), adds the `postgresql` Flyway location, disables the extra dev CORS origins (same-origin
  only, or one `AUCTORA_FRONTEND_ORIGIN`), and has no default secrets so startup fails without them. The test
  suite runs under the `test` profile (`application-test.yml`, in-memory H2 with a test-scoped H2 dependency
  that is not packaged in the runtime jar).
- **Docker:** multi-stage build (Node → Maven → `eclipse-temurin:21-jre-alpine`), non-root `auctora` user,
  healthcheck on `/actuator/health`. `docker-compose.yml` adds PostgreSQL 16 with a health-gated dependency,
  runs the app with `SPRING_PROFILES_ACTIVE=prod`, and requires the JWT, master-key and database secrets.
  `docker-compose.dev.yml` is the matching database-only file for local `dev` runs (credentials
  `auctora`/`auctora` on port 5432, data in the `auctora-dev-pgdata` volume). local-only dev JWT/master secrets are hardcoded in `application-dev.yml`; prod requires operator-supplied secrets.
- **Startup checks:** `StartupChecks` fails fast when `AUCTORA_JWT_SECRET` is shorter than 32 chars or `AUCTORA_MASTER_KEY` is shorter than 24 chars (prod has no defaults; only `application-dev.yml` carries local-only values). It also
  reports whether a bundled dashboard was found (`classpath:static/index.html`), warning loudly in `prod` if
  the jar was built without the frontend.

---

## 14. Design trade-offs and known limits

- Shared state (M3.8): `instance_settings` and `oidc_settings` are read from PostgreSQL on every call (no
  per-JVM config cache), so OWNER changes propagate across replicas; `workspace_events` + polling EventBus
  (~500 ms SSE latency, 1-hour retention) with `AuditService` publishing every audit event to SSE, and
  `mock_saas_state` JSON rows locked via `SELECT ... FOR UPDATE` allow multiple replicas. Rate limits are
  server-enforced (`HardeningFilter`, `AUCTORA_RATE_LIMIT_*` env only — never exposed in `/api/settings`);
  remaining per-JVM state is limited to rate-limit counters, the DPoP proof replay guard, and audit-export
  cursors; enforce rate limits at the reverse proxy when scaling out.
- PostgreSQL 16 is the only runtime database. Integration tests execute the same SQL against in-memory H2 in
  `MODE=PostgreSQL` (H2 is a test-scoped dependency and is not packaged in the runtime jar), so keep migrations
  compatible with both.
- Policy conditions use SpEL in a restricted `SimpleEvaluationContext`, not a formal policy language (see
  [ADR-0002](adr/0002-spel-policy-conditions.md) and [docs/policy.md](policy.md)).
- The audit chain is per workspace (not global); signed head-hash anchors and optional NDJSON SIEM export provide external tamper evidence.
- Lazy approval expiry means an expired approval is only marked `EXPIRED` when approvals are next read or
  decided.
- PostgreSQL RLS (`V3__tenant_rls.sql`, `TenantAwareDataSource`) forces tenant policies on every
  workspace-scoped table; runtime connections drop to the NOLOGIN `auctora_app` role and set
  `app.tenant_id` per connection. Flyway and narrow bootstrap flows use the superuser datasource.
- Audit export cursors are in-memory and per-JVM (`AuditExportService`); a restart replays from sequence 1,
  so the offsite sink must deduplicate by `workspaceId` + `seq`.
- Rate limiting and payload caps are in-memory and per-JVM (`HardeningFilter`); multi-replica deployments
  need the same limits enforced globally at the reverse proxy. See [docs/threat-model.md](threat-model.md).
