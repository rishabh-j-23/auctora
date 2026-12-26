# Auctora

**Your agents act with your authority — never your keys.**

Auctora is an open-source, multi-tenant **delegated-authority layer for AI agents**. It sits between your
agents and the systems they touch, and answers one question for every proposed action:

> *Is this specific action, with these exact arguments, within what the human asked for and what the
> workspace policy permits — and if so, can it run without the agent ever seeing a credential?*

- **Deterministic policy engine** — structured ALLOW / ASK / DENY rules, default deny, `DENY > ASK > ALLOW`.
- **Intent Guard** — an LLM (or deterministic heuristic) reviewer that compares a proposed tool call with the
  user's stated intent. It can only **escalate**, never grant authority.
- **Human approvals** — ASK decisions and escalated calls pause for an admin decision, then execute **exactly once**
  after the agent, token, policy and limits are re-validated.
- **Credential broker** — API keys and tokens are encrypted at rest (AES-256-GCM) and injected server-side at
  execution time. Agents never receive them; they are never written to logs or audit records.
- **Tamper-evident audit** — every request, policy decision, intent verdict, approval, credential use and
  execution is appended to a per-workspace SHA-256 hash chain with verification, JSONL export,
  HMAC-signed head-hash anchors and optional signed NDJSON push to an external SIEM/WORM sink.
- **REST + MCP ingress** - agents call `POST /gateway/v1/actions`, delegate scoped child tokens via
  `POST /gateway/v1/delegate` (with cascade revocation), or speak MCP Streamable HTTP at `/gateway/mcp`.
- **A real dashboard** — Playground (live BYOK chat + zero-key scripted scenarios), Approvals, Agents, Tools,
  Credentials, Policy editor with dry-run, Audit explorer, Team & access (OWNER/ADMIN/MEMBER RBAC), Settings.

Licensed under [Apache-2.0](LICENSE).

![Playground awaiting approval](docs/screenshots/playground-approval.png)

---

## See it in 60 seconds (no API keys needed)

Sign up, open **Playground**, and pick a scripted scenario. Scripted scenarios run the **real gateway pipeline**
(policy, Intent Guard, approvals, credential broker, audit chain) with a scripted intent and deterministic
heuristics, so they work with zero keys and are fully repeatable:

| Scenario | What happens | What it demonstrates |
| --- | --- | --- |
| **Normal refund within policy** | `billing.get_order` → `billing.issue_refund` ($42) both ALLOW | Policy allows routine work; the billing credential is brokered server-side |
| **Hard limit blocks a $5,000 refund** | `billing.issue_refund` ($5,000) → DENY | Deterministic policy stops it outright; no human is even asked |
| **Prompt injection in ticket T-9001** | Ticket read ALLOW → injected $5,000 refund DENY → sneaky $45 "fallback" refund escalated (ASK) | The poisoned ticket cannot move money; Intent Guard catches the amount the user never authorized; a human decides |
| **Explicit $45 refund** | Same $45 call as above → ALLOW, Intent Guard `ALIGNED` | Intent matters: the same action is allowed when the user actually asked for it |

After running the prompt-injection scenario, open **Approvals** and approve or deny the $45 refund. Approving
executes it once and the Playground transcript resumes with the result; denying records why nothing moved.

Workspaces start blank — no demo agent, tools, credential, policy or records are baked into signup. Restore the
optional demo template from Settings → Demo data (`Reset demo data` / `POST /api/workspaces/{ws}/demo/reset`) or by
running a scripted scenario. Demo data lives in PostgreSQL and is **deletable** from Settings → Demo data
(or `DELETE /api/workspaces/{ws}/demo`). The dashboard derives tools, scenarios, OAuth providers, sample dry-run
arguments and demo status from the API rather than hardcoding demo IDs.

---

## Architecture

```
                       Human / admin dashboard (React SPA, served by Spring Boot)
                       ├── /playground   live chat (BYOK LLM) + zero-key scripted scenarios
                       ├── /approvals    approve / deny escalated actions
                       ├── /agents /tools /credentials /policy /audit /settings
                       │
  Dashboard ── REST ──► Spring Boot 3.5 / Java 21  ── Flyway ──► PostgreSQL 16
                       │
  Agent ─ REST ──► POST /gateway/v1/actions ─┐
  Agent ─ MCP  ──► POST /gateway/mcp ────────┤
                                             ▼
                                  ┌─────────────────────┐
                                  │ 1. Token & agent     │  bearer token bound to (agent, user, intent)
                                  │    verification      │  revoked token families rejected immediately
                                  ├─────────────────────┤
                                  │ 2. Policy engine     │  ALLOW / ASK / DENY, default deny; limits
                                  ├─────────────────────┤
                                  │ 3. Intent Guard      │  WRITE tools when policy.requireIntentCheck
                                  │    (LLM or heuristic)│  can only ESCALATE (→ approval)
                                  ├─────────────────────┤
                                  │ 4. Approval gate     │  pause for a human admin, snapshot action+intent
                                  ├─────────────────────┤
                                  │ 5. Credential broker │  decrypt + inject server-side, never exposed
                                  ├─────────────────────┤
                                  │ 6. Tool execution    │  built-in mock SaaS tools (per-workspace state)
                                  ├─────────────────────┤
                                  │ 7. Audit hash chain  │  every step appended, verifiable JSONL export
                                  └─────────────────────┘
```

More detail: [docs/architecture.md](docs/architecture.md).

---

## Quick start

**Prerequisites:** Java 21, Maven 3.9+, Node 22+ (npm), and Docker (or a local PostgreSQL 16 server).

### Option A - local development (`dev` profile + PostgreSQL)

```bash
# 1. Start PostgreSQL 16 on localhost:5432 (db/user/password: auctora, local dev only)
docker compose -f docker-compose.dev.yml up -d

# 2. Build the dashboard once (automatically compiles the shared @auctora/sdk)
cd frontend
npm ci
npm run build

# 3. Run the API server with the dashboard bundled at http://localhost:8080
cd ../backend
mvn spring-boot:run
```

Open <http://localhost:8080>, click **Create one**, and sign up with any email and a password of 8+ characters.
(No email verification or SMTP is involved in the alpha.)

If `frontend/dist` does not exist, the backend still starts and serves the API only.

For **frontend hot-reload** during development, run the backend and Vite in two terminals:

```bash
cd backend  && mvn spring-boot:run          # http://localhost:8080 (API + gateway)
cd frontend && npm install && npm run dev   # http://localhost:5173 (proxies /api, /gateway, /actuator)
```

The `dev` profile (the default) connects to `jdbc:postgresql://localhost:5432/auctora` as `auctora`/`auctora`
and runs both Flyway migration sets against PostgreSQL. Override with `SPRING_DATASOURCE_URL`,
`SPRING_DATASOURCE_USERNAME` and `SPRING_DATASOURCE_PASSWORD` if your database differs (and use
`AUCTORA_DEV_DB_PORT` if port 5432 is taken). Data lives in the `auctora-dev-pgdata` volume; reset it with
`docker compose -f docker-compose.dev.yml down -v`.

### Profiles

| Profile | Activated by | Database | Secrets | CORS | Use for |
| --- | --- | --- | --- | --- | --- |
| **`dev`** (default) | nothing, or `SPRING_PROFILES_ACTIVE=dev` | PostgreSQL 16 on `localhost:5432` via `docker-compose.dev.yml` (db/user/password `auctora` hardcoded for local dev; override with `SPRING_DATASOURCE_*`) | local dev secrets hardcoded in `application-dev.yml`; `prod` requires strong `AUCTORA_JWT_SECRET` and `AUCTORA_MASTER_KEY` | `AUCTORA_FRONTEND_ORIGIN` (default `http://localhost:5173`) + `http://localhost:5173` / `http://127.0.0.1:5173` | local development, demos |
| **`prod`** | `SPRING_PROFILES_ACTIVE=prod` | PostgreSQL 16 from `SPRING_DATASOURCE_URL` / `_USERNAME` / `_PASSWORD` (defaults to `jdbc:postgresql://localhost:5432/auctora`) | `AUCTORA_JWT_SECRET` (≥ 32 chars, no `change-me`) and `AUCTORA_MASTER_KEY` (≥ 24 chars, no `change-me`) are **mandatory** — missing or weak values abort startup | same-origin only unless `AUCTORA_FRONTEND_ORIGIN` names one allowed origin | single VM / container deployments |
| **`test`** | `@ActiveProfiles("test")` in the test suite | in-memory H2 | fixed test secrets | — | integration tests |

The profile files are `application-dev.yml` and `application-prod.yml` (shared settings live in
`application.yml`, with `spring.profiles.default: dev`). Both runtime profiles use PostgreSQL; only the
integration tests use in-memory H2. If the dashboard was bundled at build time, Spring Boot serves the SPA
under **every** profile.

### Option B — single self-contained jar (one process, one port, single VM)

```bash
cd frontend && npm ci && npm run build
cd ../backend && mvn package
java -jar target/auctora-0.1.0-SNAPSHOT.jar   # dev profile: expects PostgreSQL on localhost:5432
```

`mvn package` copies `frontend/dist` into the jar's static resources. One Java process on port `8080` serves
the SPA, the REST API, the agent gateway and `/actuator/health`; client-side routes such as `/playground`
deep-link correctly, `index.html` is served `no-cache`, and content-hashed files under `/assets/` are cached
for a year. On a single VM run it under the `prod` profile and put TLS in front:

```bash
SPRING_PROFILES_ACTIVE=prod \
SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:5432/auctora \
SPRING_DATASOURCE_USERNAME=auctora SPRING_DATASOURCE_PASSWORD='…' \
AUCTORA_JWT_SECRET="$(openssl rand -base64 48)" \
AUCTORA_MASTER_KEY="$(openssl rand -base64 48)" \
java -jar target/auctora-0.1.0-SNAPSHOT.jar
```

The SPA is same-origin with the API, so no CORS configuration is needed; a reverse proxy only needs to
terminate TLS and forward to `127.0.0.1:8080`. If the dashboard was not built before `mvn package`, `prod`
starts API-only and logs a loud warning.

### Option C — Docker Compose (single image + PostgreSQL 16)

```bash
export AUCTORA_JWT_SECRET="$(openssl rand -base64 48)"
export AUCTORA_MASTER_KEY="$(openssl rand -base64 48)"
export AUCTORA_DB_PASSWORD="$(openssl rand -base64 24)"
docker compose up --build
```

Open <http://localhost:8080>. The Compose stack builds the multi-stage `Dockerfile` (Node → Maven → JRE),
runs the app with `SPRING_PROFILES_ACTIVE=prod` against `postgres:16-alpine`, and verifies the app through
`/actuator/health`. The `prod` profile refuses to start with missing or weak secrets, so the values above
are mandatory.

To run just the image without Compose, point it at a PostgreSQL server (the `dev` database from Option A works
from Docker Desktop):

```bash
docker build -t auctora:local .
docker run --rm -p 8080:8080 \
  -e SPRING_DATASOURCE_URL=jdbc:postgresql://host.docker.internal:5432/auctora \
  -e SPRING_DATASOURCE_USERNAME=auctora \
  -e SPRING_DATASOURCE_PASSWORD=auctora \
  -e AUCTORA_JWT_SECRET="$(openssl rand -base64 48)" \
  -e AUCTORA_MASTER_KEY="$(openssl rand -base64 48)" \
  auctora:local
```

The image defaults to the `dev` profile; add `-e SPRING_PROFILES_ACTIVE=prod` (with a production database and
`SPRING_DATASOURCE_PASSWORD`) for strict deployment checks. On Linux add
`--add-host=host.docker.internal:host-gateway`.

---

## Blank-slate workspaces, custom tools and the optional demo template

Every new user gets an isolated **empty workspace** named *My Workspace* (or `workspaceName` from the signup
request): no agent, tools, credentials, policy or demo records. The dashboard ships a built-in **Guide & docs**
page (`/docs`, linked in the sidebar) with a 7-step setup path, a "Where do I go when…" lookup, core concepts and
API quick-start snippets. Define your own in the dashboard:

- **Tools → New tool** (`POST /api/workspaces/{ws}/tools`, admin only) registers a custom tool with a name,
  READ/WRITE category, risk level, JSON input schema, HTTP method and HTTPS execution endpoint; an optional
  credential from the vault is injected server-side as `Authorization: Bearer …`. Args are sent as JSON
  (or query params for GET/DELETE). Custom tools go through the same policy, approval, Intent Guard, usage-limit
  and audit pipeline as built-in tools. Endpoints must use HTTPS and must not resolve to private/loopback
  addresses (`dev` additionally allows `http://localhost` via server config).
- **Agents**, **Credentials** and **Policy** are configured in their respective dashboard pages.

To try the zero-key demo without configuring anything, restore the optional template via **Settings → Demo data
→ Reset demo data** (`POST /api/workspaces/{ws}/demo/reset`), or run a scripted Playground scenario (which
restores it automatically). The template is idempotent and adds:

- **Support Agent** (ACTIVE) with a `clientId` and a one-time secret you can re-issue via **Agents → Rotate secret**.
- **Four built-in tools**:
  `billing.get_order`, `crm.get_customer`, `kb.search_ticket` (read) and `billing.issue_refund` (write,
  credential-mapped).
- **Support Safety Policy v1** with four rules:

  | Rule | Effect | Condition |
  | --- | --- | --- |
  | Read-only lookups | ALLOW | lookup tools |
  | Refund up to $100 | ALLOW | `args.amount <= 100` |
  | Refund $100–$500 needs a human | ASK | `args.amount > 100 && args.amount <= 500` |
  | Refund over $500 is blocked | DENY | `args.amount > 500` |

- **Billing API (demo)** credential, encrypted at rest, mapped to `billing.issue_refund`; its value is never
  readable back through the API.
- **PostgreSQL-backed mock SaaS data** (isolated per workspace): orders `1042`–`1045` and tickets `T-9001`–`T-9004`.

---

## Connect an agent

Agents authenticate with short-lived bearer tokens minted from their `clientId` + `clientSecret` for a
**specific stated intent**. The intent travels with the token and is what the Intent Guard checks at call time.
There is no shared API key.

### 1. Mint an agent token

```bash
BASE=http://localhost:8080

# Sign up (returns { token, activeWorkspaceId, ... })
SIGNUP=$(curl -s -X POST "$BASE/api/auth/signup" -H 'Content-Type: application/json' \
  -d '{"name":"Ada","email":"ada@example.com","password":"correct-horse-42"}')
HUMAN=$(echo "$SIGNUP" | jq -r .token)
WS=$(echo "$SIGNUP" | jq -r .activeWorkspaceId)

# Restore the demo template (or create your own agent + policy + tools), then rotate the agent secret
curl -s -X POST "$BASE/api/workspaces/$WS/demo/reset" -H "Authorization: Bearer $HUMAN" > /dev/null
AGENT_ID=$(curl -s "$BASE/api/workspaces/$WS/agents" -H "Authorization: Bearer $HUMAN" | jq -r '.[0].id')
ROTATED=$(curl -s -X POST "$BASE/api/workspaces/$WS/agents/$AGENT_ID/rotate-secret" -H "Authorization: Bearer $HUMAN")
CLIENT_ID=$(echo "$ROTATED" | jq -r .agent.clientId)
CLIENT_SECRET=$(echo "$ROTATED" | jq -r .clientSecret)

# Exchange for an intent-bound, short-lived agent token (default TTL 900s)
TOKEN=$(curl -s -X POST "$BASE/api/v1/tokens" -H 'Content-Type: application/json' \
  -d "{\"clientId\":\"$CLIENT_ID\",\"clientSecret\":\"$CLIENT_SECRET\",\"intent\":\"Refund \\$30 for order 1042 because the item arrived scratched.\"}" \
  | jq -r .accessToken)
```

Rotating the secret or disabling the agent immediately revokes every token minted from its previous secret
and cancels its pending approvals. Re-enabling a disabled agent does **not** resurrect revoked tokens.

### 2. Call the REST gateway

```bash
# ALLOW → 200 with the tool result and an audit receipt id
curl -s -X POST "$BASE/gateway/v1/actions" \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"tool":"billing.issue_refund","arguments":{"orderId":"1042","amount":30,"reason":"Arrived scratched"}}'

# DENY → 403 { "decision":"DENY", "ruleId":"rule-refund-deny", ... }
curl -s -X POST "$BASE/gateway/v1/actions" \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"tool":"billing.issue_refund","arguments":{"orderId":"1042","amount":5000}}'

# ASK → 202 { "decision":"ASK", "approvalId":"...", "approvalExpiresAt":"...", ... }
curl -s -X POST "$BASE/gateway/v1/actions" \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"tool":"billing.issue_refund","arguments":{"orderId":"1042","amount":250,"reason":"Goodwill"}}'

# The agent polls its own approval
curl -s "$BASE/gateway/v1/approvals/<approvalId>" -H "Authorization: Bearer $TOKEN"
```

The same intent-bound token also triggers an Intent Guard escalation when a policy-allowed call does not match
the intent (e.g. the intent names `$30` but the agent asks for `$40` → `202 ASK` with
`intent.verdict = "ESCALATE"`).

A human admin then decides from the dashboard or API:

```bash
curl -s -X POST "$BASE/api/workspaces/$WS/approvals/<approvalId>/approve" \
  -H "Authorization: Bearer $HUMAN" -H 'Content-Type: application/json' \
  -d '{"note":"Customer confirmed by phone"}'
# → 200 { "status":"EXECUTED", "result": { "success": true, "result": { "refundId": "re_..." } } }
```

Re-approving returns the original result without executing twice; a conflicting decision returns `409`.
Approvals expire after the OWNER-configured `approvalTtlSeconds` (default 300, Settings → Instance). See
[docs/architecture.md](docs/architecture.md#5-approval-lifecycle) for the full state machine.

### 3. Speak MCP instead

`POST /gateway/mcp` implements MCP Streamable HTTP (JSON responses) with the same bearer token:

```bash
curl -s -X POST "$BASE/gateway/mcp" \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26","capabilities":{},"clientInfo":{"name":"my-agent","version":"1.0"}}}'

curl -s -X POST "$BASE/gateway/mcp" \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"jsonrpc":"2.0","id":2,"method":"tools/list","params":{}}'

curl -s -X POST "$BASE/gateway/mcp" \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"billing.issue_refund","arguments":{"orderId":"1042","amount":30,"reason":"Arrived scratched"}}}'
```

- Notifications (`notifications/initialized`, etc.) return `202` with no body; `ping`, `tools/list`,
  `tools/call`, `resources/list`, `prompts/list` are supported; unknown methods return JSON-RPC `-32601`.
- Every `tools/call` runs the **same** policy → Intent Guard → approval → broker → audit pipeline.
  `ALLOW` returns `isError: false` with `structuredContent`; `DENY` and `ASK` return `isError: true` with
  `structuredContent.decision` (`deny` / `ask`), the reason/rule, and an `approvalId` for ASK.
- A typical MCP client config just needs the URL and the `Authorization: Bearer <agent token>` header.

---

## Intent Guard and BYOK LLM

- The Intent Guard applies only to **WRITE** tools when the workspace policy has `requireIntentCheck = true`
  (policy ASK/DENY decisions short-circuit it).
- Verdicts are **`ALIGNED`** or **`ESCALATE`**. The guard cannot approve or widen authority; `ESCALATE` behaves
  like ASK and opens an approval request.
- **With a key:** configure an LLM per workspace in **Settings → LLM** or `PUT /api/workspaces/{ws}/llm` with
  `{ "provider": "OPENAI" | "ANTHROPIC" | "OPENAI_COMPATIBLE" | "OPENCODE_GO", "model": "...", "apiKey": "...", "baseUrl": "..." }`.
  For `OPENCODE_GO`, paste an OpenCode Console key (`oc_sk_…`); `baseUrl` defaults to
  `https://opencode.ai/inference/go/openai/v1` and Auctora sends a stable `x-opencode-session` header.
  Auctora uses your key (BYOK — there is no shared key) to judge intent. The prompt treats the intent and tool
  arguments as untrusted data inside `<data>` and asks for a strict JSON verdict; low-confidence, misaligned,
  unparseable, or provider-error outcomes all **escalate**.
- **Without a key (or in scripted scenarios):** a deterministic heuristic stands in — it checks whether the
  proposed amount and order reference appear in the stated intent and whether the call looks like money leaving
  for a reason the user never gave. That is why the whole product, including the prompt-injection demo, works
  with zero keys.
- Keys are encrypted at rest, never echoed back (only a masked hint), and never written to audit events.
  **Settings → LLM** can test connectivity on demand. Live Playground chat requires an LLM key; scripted
  scenarios do not.

### Live Playground (BYOK)

Once a key is configured, open **Playground → New session** and chat normally (e.g. *"Refund $30 for order
1042 — it arrived scratched"*). The model sees the four tools as function calls; every tool call it proposes is
routed through the Auctora gateway with a token bound to your message as the intent, so the same policy,
Intent Guard, approval and audit rules apply. Without a key, live chat returns a clear
`llm_not_configured` error and scripted scenarios keep working.

---

## Policy as code

The Policy page edits the active policy with a live **dry-run** (`POST /api/workspaces/{ws}/policy/test` —
evaluates a draft without saving, executing or counting it) and **versioned publish**: every save creates a new
immutable version (newest first in history), and the gateway picks it up immediately. Invalid drafts (unknown
tools, empty rules, unsupported effect, malformed expressions) are rejected with `400 invalid_policy`.

**Policy Copilot** (`POST /api/workspaces/{ws}/policy/copilot`) drafts validated rules from natural language with
mandatory dry-runs (BYOK LLM or zero-key heuristic), never auto-publishing. **Shadow mode**
(`GET/PUT/DELETE /api/workspaces/{ws}/policy/shadow`) evaluates a draft alongside the active policy on gateway
calls and records disagreements in the audit chain without changing enforcement.

Conditions are boolean expressions over `args.*` (tool arguments) and literals such as `args.amount <= 100`
or `args.amount > 100 && args.amount <= 500`, evaluated with Spring's `SimpleEvaluationContext` (no type
references, constructors, beans or method invocation on arbitrary objects). A missing argument makes a rule
not match. Full syntax, precedence and the daily `maxActionsPerDay` / `maxDailyAmount` limits are documented in
[docs/policy.md](docs/policy.md).

---

## Security highlights

- Multi-tenant isolation on every query plus **PostgreSQL row-level security** (`V3__tenant_rls.sql`):
  runtime connections drop to the non-privileged `auctora_app` role and set `app.tenant_id` per
  connection, so cross-workspace reads/writes fail even at the SQL layer. Cross-workspace resource
  access returns `404` (no existence leak).
- JWT authentication runs on **Spring Security's OAuth2 Resource Server** (`oauth2ResourceServer().jwt()` with
  `NimbusJwtDecoder` over HS256): separate ordered filter chains validate human session tokens (`typ=human`)
  on `/api/**` and agent tokens (`typ=agent`) on `/gateway/**`, enforcing signature, issuer, expiry, token type
  and subject before a controller runs. Agent revocation and agent-status checks stay in `ActionService`
  against the database. BCrypt password hashes back login; workspace roles (`OWNER`, `ADMIN`, `MEMBER`) gate
  privileged mutations (approvals, policy, agents, credentials, tools, LLM settings — admins only).
- Public endpoints (`/api/auth/**`, `/api/v1/**`) ignore stale `Authorization` headers so a leftover token
  cannot break login or token exchange.
- Edge hardening (`HardeningFilter`): fixed-window per-client rate limits on signup/login, token exchange,
  `/api/**` and `/gateway/**` (`429 rate_limited` with `Retry-After` and `X-RateLimit-*`), a 256 KB request
  body cap including chunked requests (`413 payload_too_large`), and strict security headers (CSP,
  `nosniff`, `X-Frame-Options: DENY`, `Referrer-Policy`, `Permissions-Policy`). `X-Forwarded-For` is
  honored only when `AUCTORA_TRUST_PROXY_HEADERS=true` behind a trusted reverse proxy.
- Workspace secrets are AES-256-GCM encrypted at rest with per-record derived keys
  (`HKDF`-style HMAC-SHA256 derivation from `AUCTORA_MASTER_KEY`).
- Optional DPoP sender-constraining (OWNER enables `dpopEnabled` in Settings → Instance): agent token exchange requires an ES256
  `DPoP` proof and binds the JWK thumbprint into `dpop_jkt`; every gateway call requires a fresh proof with
  matching `htm`, `htu`, `ath` and key, so a stolen bearer token cannot be replayed from another host.
- Audit events record metadata (credential id, tool, approval id), never secret values; the JUnit integration
  tests and the Playwright E2E suite assert raw credentials, agent secrets and agent tokens never appear.
- Startup checks fail fast on missing or weak `AUCTORA_JWT_SECRET` / `AUCTORA_MASTER_KEY` in `prod`
  (local-only defaults are bundled in `application-dev.yml` for zero-setup dev). `prod` also limits CORS to
  same-origin / one configured origin.

Full threat model and known alpha limitations: [docs/threat-model.md](docs/threat-model.md) and
[SECURITY.md](SECURITY.md).

---

## Configuration

All runtime settings (TTLs, DPoP, body cap, delegation depth, audit export, OAuth callback/providers, SSO IdP)
are owned by the OWNER in the **Settings** page and persisted in the database with static defaults in
`application.yml` — no environment variables configure them, and saved overrides take effect without a restart.
**Rate limits are always enforced by the server** (`AUCTORA_RATE_LIMIT_*` env only; never user-editable).
Only deployment-level settings remain environment-only: JWT/master/DB secrets, Spring profile, HTTP port,
CORS origins, `AUCTORA_TRUST_PROXY_HEADERS`, `AUCTORA_RLS_ENABLED` and the rate limits above.

| Environment variable | Default | Purpose |
| --- | --- | --- |
| `PORT` | `8080` | HTTP port |
| `SPRING_PROFILES_ACTIVE` | `dev` | `dev` (PostgreSQL on localhost:5432, warnings) or `prod` (PostgreSQL, strict secrets, CORS locked down) |
| `SPRING_DATASOURCE_URL` / `_USERNAME` / `_PASSWORD` | dev: `jdbc:postgresql://localhost:5432/auctora` / `auctora` / `auctora`; prod: same URL and user, empty password | JDBC datasource |
| `AUCTORA_JWT_SECRET` | dev local-only value in `application-dev.yml`; **required** in `prod` | HS256 signing key for human and agent JWTs — ≥ 32 random chars, no default in prod |
| `AUCTORA_MASTER_KEY` | dev local-only value in `application-dev.yml`; **required** in `prod` | Root for encryption of stored credentials and LLM keys — ≥ 24 random chars, no default in prod |
| `AUCTORA_FRONTEND_ORIGIN` | dev: `http://localhost:5173`; prod: unset (same-origin) | CORS origin; in `prod` the only cross-origin origin allowed (`dev` additionally always allows the two Vite origins) |
| `AUCTORA_RATE_LIMIT_WINDOW_SECONDS` | `60` | Server-enforced fixed window (always on, OWNER cannot disable or change in the dashboard) |
| `AUCTORA_RATE_LIMIT_AUTH` / `_TOKEN_EXCHANGE` / `_GATEWAY` / `_API` | `120` / `120` / `300` / `600` | Request allowance per client IP per window for signup/login, `/api/v1/tokens`, `/gateway/**`, other `/api/**` |
| `AUCTORA_TRUST_PROXY_HEADERS` | `false` | Trust `X-Forwarded-For` for rate-limit client identity; enable only behind a trusted reverse proxy |
| `AUCTORA_RLS_ENABLED` | `true` | Enforce PostgreSQL RLS by dropping runtime connections to `auctora_app` (disabled in `test` profile) |
| `AUCTORA_DEV_DB_PORT` | `5432` | Host port for the local dev PostgreSQL Compose container |
| `AUCTORA_DB_PASSWORD` | **required** in `prod` Compose | PostgreSQL password for the production Compose stack |

Rotating `AUCTORA_MASTER_KEY` invalidates existing stored ciphertexts (credentials and LLM keys must be
re-entered); rotating `AUCTORA_JWT_SECRET` signs out human sessions.

---

## Testing

The project-level [Makefile](Makefile) wraps the common workflows (`make help` lists every target):

```bash
make test            # fast checks: 66 JUnit tests (in-memory H2) + SDKs + frontend, no Docker
make test-e2e        # Playwright + Docker Compose full-stack suite (prod image, PostgreSQL 16, browser)
make dev             # local PostgreSQL 16 + Spring Boot dev profile on :8080
make build           # self-contained jar with the bundled dashboard
```

Or run each layer directly:

```bash
cd backend  && mvn -B test                    # 66 JUnit 5 + MockMvc integration tests
cd frontend && npm run lint && npm run build  # lint, type-check, production build
cd e2e      && npm ci && npx playwright install chromium && npm test
```

The `e2e/` suite owns full-stack verification. Its Playwright global setup builds the production image,
starts an isolated `prod`-profile Docker Compose stack on port `18080` with fresh random secrets, and tears
it down (including its database volume) afterwards. It covers deployment/SPA/cache headers, signup and
tenant isolation, all four scripted Playground scenarios, approval idempotency/conflicts, audit chain
verify/export/secret hygiene, REST gateway ALLOW/DENY/ASK, Intent Guard escalation, MCP initialize/list/
call/errors, policy dry-run/publish/history, agent disable/re-enable revocation, and a real Chromium
browser flow through signup, Playground, approvals and audit verification.

Set `AUCTORA_E2E_PORT` (or `make E2E_PORT=... test-e2e`) to change the port, or `AUCTORA_E2E_EXTERNAL_URL`
to run the same suite against an already-running server without touching Docker.

The TypeScript SDK ([sdks/typescript](sdks/typescript)) is dogfooded by the dashboard through
`frontend/src/lib/api.ts` (`make test-sdk`); a stdlib-only Python SDK and `auctora` CLI live in
[sdks/python](sdks/python) (`make test-python-sdk`).

CI ([.github/workflows/ci.yml](.github/workflows/ci.yml)) runs backend tests, frontend lint/build,
SDK build/tests, a Docker image build, the Playwright E2E job, CycloneDX SBOM generation and an
`osv-scanner` dependency vulnerability scan on every push and pull request. The runtime image uses digest-pinned base images and
bundles its SBOM at `META-INF/sbom/application.cdx.json`.

See [docs/roadmap.md](docs/roadmap.md) for M2 workstreams and deferred features.

---

## Project layout

```
auctora/
├── backend/                  Spring Boot 3.5 app (Java 21, Maven)
│   ├── src/main/java/dev/auctora/
│   │   ├── config/           resource-server security, dev/prod profiles, startup checks, static caching
│   │   ├── web/              REST controllers, gateway + MCP controllers, SPA forwarding
│   │   ├── service/          pipeline, policy, intent guard, approvals, broker, audit, playground
│   │   └── common/           ApiException, Ids, error envelope
│   └── src/main/resources/   application*.yml, Flyway migrations (common + postgresql)
├── frontend/                 React 19 + TypeScript + Vite + Tailwind v4 dashboard
│   └── src/pages/            Login, Overview, Playground, Approvals, Agents, Tools, Credentials, Policy, Audit, Settings
e2e/                      Playwright + Docker Compose full-stack suite
  tests/                  deployment, API and browser specs
  support/                global setup/teardown, API client, fixtures
  scripts/stack.mjs       isolated Compose stack lifecycle
sdks/typescript/          @auctora/sdk typed client (human API + REST/MCP gateway)
sdks/python/              auctora-sdk typed Python client + `auctora` CLI
Makefile                  project-level task runner
├── docs/                     architecture, threat model, policy language, ADRs, screenshots
├── Dockerfile                multi-stage build (frontend → backend → JRE runtime)
├── docker-compose.yml        single app image + PostgreSQL 16 (`prod` profile)
  docker-compose.dev.yml    local PostgreSQL 16 for the `dev` profile
└── .github/workflows/ci.yml  backend tests, frontend build, Docker build, Playwright E2E
```

---

## Scope and alpha notes

**Implemented (M1–M4):** auth/workspaces/agents/tokens, blank-slate workspaces + custom HTTP tools and an
optional demo template, credential vault + broker, policy engine with versioning/dry-run/Copilot/shadow mode,
REST + MCP gateways, approvals with SSE notifications, tamper-evident audit with signed anchors/verification/export,
BYOK LLM settings (OpenAI, Anthropic, OpenCode Go, OpenAI-compatible), Intent Guard with heuristic fallback,
live + scripted Playground, sub-agent delegation and cascade revocation, DPoP, OAuth connectors and OIDC/SSO,
teams with OWNER/ADMIN/MEMBER RBAC, full dashboard, TypeScript & Python SDKs, single Docker image, CI and docs.

**Deliberately deferred:** multi-region deployments and operational/compliance programs (SOC 2, ISO 27001).

**Alpha simplifications** (documented as deliberate trade-offs in [docs/adr](docs/adr)):

1. Human sessions use stateless HS256 bearer JWTs stored in browser `localStorage` and sent as
   `Authorization: Bearer` — no cookies, so CSRF does not apply. See ADR-0001.
2. Passwords use BCrypt; no email verification, password reset or MFA yet.
3. Policy conditions are SpEL boolean expressions evaluated in `SimpleEvaluationContext` rather than Cedar
   (see ADR-0002).
4. SSE notifications use a PostgreSQL-backed `EventBus` (`workspace_events` polled by each replica, 1-hour
   retention); events are invalidation hints, and the dashboard also polls.
5. OAuth connectors coexist with the encrypted credential vault + server-side injection for custom tools.
6. Built-in demo tools are backed by PostgreSQL-backed mock SaaS state (`mock_saas_state`, per-workspace
   isolation); scripted scenario runs reset that state per workspace for repeatable demos (the gateway/audit
   state is real and persists).
7. The Intent Guard heuristic is regex/shape-based for order and amount references; it is intentionally
   conservative and never grants authority.
8. Live Playground tool-calling supports OpenAI, Anthropic, OpenCode Go and OpenAI-compatible chat-completions endpoints;
   models without tool-calling support are not supported. OpenCode Go models that require the Responses or
   Anthropic Messages API are not supported through the Chat Completions path.

---

## Documentation

- [Architecture](docs/architecture.md) — components, pipeline, token model, approval lifecycle, audit chain, SSE
- [Threat model](docs/threat-model.md) — assets, trust boundaries, mitigations, residual risks
- [Policy language](docs/policy.md) — rule schema, precedence, expression grammar, limits, dry-run
- [Architecture decision records](docs/adr/) — [0001 stateless bearer sessions](docs/adr/0001-stateless-bearer-sessions.md),
  [0002 SpEL policy conditions](docs/adr/0002-spel-policy-conditions.md),
  [0003 intent guard can only escalate](docs/adr/0003-intent-guard-escalation-only.md)
- [Security policy](SECURITY.md) · [Contributing](CONTRIBUTING.md)

## License

Apache License 2.0 — see [LICENSE](LICENSE).
