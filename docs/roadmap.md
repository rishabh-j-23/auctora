# Auctora roadmap

M1 (shipped) delivered the core delegated-authority layer: deterministic policy, Intent Guard, human
approvals, credential broker, audit hash chain, REST + MCP gateway, React dashboard, multi-tenant
PostgreSQL deployment, and automated JUnit + Playwright verification.

M2's goal is to make Auctora **safe to expose to real agents and real tenants**, closing the residual
risks recorded in [threat-model.md](threat-model.md) §4 and [architecture.md](architecture.md) §14.
Workstreams are ordered by dependency; each one ships with JUnit tests, E2E coverage where applicable,
and documentation updates.

## M2 workstreams

### M2.1 — Edge hardening (rate limits, payload limits, security headers) ✅ done
- Per-client fixed-window rate limits on `/api/auth/**`, `/api/v1/tokens` and `/gateway/**`, returning
  `429 rate_limited` with `Retry-After` and `X-RateLimit-*` headers.
- Request body size cap on mutating API/gateway requests, returning `413 payload_too_large`.
- Strict security response headers (`X-Content-Type-Options`, `X-Frame-Options`, `Referrer-Policy`,
  `Content-Security-Policy`, `Permissions-Policy`) for the bundled SPA and API.
- Document reverse-proxy expectations (TLS, trusted proxy headers, body-size and rate limits).

### M2.2 — Database-level tenant isolation (PostgreSQL RLS) ✅ done
- `FORCE ROW LEVEL SECURITY` and tenant policies on every workspace-scoped table.
- `app.tenant_id` set per transaction from the authenticated context, with an explicit narrow
  bootstrap path for signup/login; no application query can read another workspace even with a bug.
- Migration V3 for PostgreSQL (creates the NOLOGIN `auctora_app` role and FORCE-protects every
  workspace-scoped table plus membership-gated `users`); H2 test profile keeps application-level
  isolation checks.
- Runtime connections drop to `auctora_app` and set `app.tenant_id` per borrowed connection; Flyway
  and three narrow bootstrap flows (signup, login, unscoped agent client lookup) use the superuser
  datasource explicitly.
- `e2e/tests/rls.spec.ts` queries PostgreSQL directly as `auctora_app` and proves cross-tenant reads,
  updates and inserts fail.

### M2.3 — External audit anchoring and SIEM export ✅ done
- `GET /api/workspaces/{ws}/audit/anchor` returns an HMAC-SHA256-signed head-hash snapshot
  (`sequence`, `headHash`, `signedAt`, `signature`); `POST .../anchor/verify` checks both signature and
  whether the anchor still matches the current chain head, detecting truncation or recomputation.
- Optional scheduled signed NDJSON webhook push (`auditExportUrl` in Settings → Instance, HTTPS required outside
  loopback) with `X-Auctora-Signature`, sequence range headers, batching and cursor retry on failure.
- Exporter cursors are in-memory (single JVM); restarting replays from sequence 1 so an idempotent offsite
  sink can reconstruct the full trail.

### M2.4 — Sender-constrained agent tokens (DPoP) ✅ done
- `dpopEnabled=true` in Settings → Instance requires an RFC 9449-style ES256 (P-256) `DPoP` proof on
  `POST /api/v1/tokens` and on every `/gateway/**` call; the JWK thumbprint is bound into the agent
  token's `dpop_jkt` claim and checked alongside `htm`, `htu`, `ath`, `iat` and single-use `jti`.
- Named `dpop_jkt` instead of RFC 9449's `cnf.jkt` because Spring Security 6.5.1's
  `BearerTokenAuthenticationFilter` rejects `cnf.jkt`-bound bearer tokens before the DPoP filter runs;
  the sender-constraint semantics are otherwise identical.
- Opt-in (default false) for backwards compatibility; proof `jti` replay guard is in-memory (single JVM).

### M2.5 — Supply-chain hardening ✅ done
- CycloneDX 1.6 SBOM generated on every `mvn package` (`backend/target/bom.json`, attached artifact,
  embedded at `META-INF/sbom/application.cdx.json` in the jar) and uploaded by CI.
- CI `supply-chain` job runs `osv-scanner` across `backend/pom.xml`, `frontend/package-lock.json` and
  `e2e/package-lock.json`.
- All three Dockerfile base images are SHA256-digest pinned; refresh deliberately with
  `docker buildx imagetools inspect <tag>`.

## M3 — Feature expansion

### M3.1 — Sub-agent delegation and cascade revocation ✅ done
- `POST /gateway/v1/delegate` mints a scoped child token for another agent in the same workspace, inheriting
  the token family and subject user while recording `parent_jti` and `depth` (max OWNER-configured `delegationMaxDepth`,
  default 3); a child token can never outlive its parent, and DPoP key binding is inherited when enabled.
- `POST /gateway/v1/tokens/revoke` revokes a delegated token and its entire subtree; disabling an agent cascades
  revocation through all token families it owns. Every gateway call validates the ancestor chain and emits
  `token.delegated` / `token.revoked` audit events (metadata only).

### M3.2 — Policy Copilot (draft-only) ✅ done
- `POST /api/workspaces/{ws}/policy/copilot` drafts a validated policy from natural language using the
  workspace's BYOK LLM when configured or a deterministic heuristic otherwise (zero-key mode), dry-runs
  representative tool calls and returns `{engine, description, draft, dryRun, notes}`.
- Never writes to the database or emits audit events; a human reviews the dry-run and publishes deliberately
  via `PUT /api/workspaces/{ws}/policy` (new immutable version).

### M3.3 — Policy shadow mode ✅ done
- `PUT /api/workspaces/{ws}/policy/shadow` stores a validated draft policy; `GET` reads it and `DELETE` clears it.
- Every gateway call evaluates the shadow policy alongside the enforced one and appends `policy.shadow_decided`
  with active/shadow effects and agreement — observational only, never changes enforcement.
- `V4__policy_shadow.sql` (common) + `V5__policy_shadow_rls.sql` (PostgreSQL FORCE RLS).

### M3.4 — TypeScript SDK ✅ done
- `sdks/typescript/` (`@auctora/sdk`): typed client for signup/login, agents, agent token exchange,
  gateway ALLOW/ASK/DENY, delegation/revocation, MCP calls, Policy Copilot/shadow, approvals and audit
  verification/anchoring/JSONL export; structured `AuctoraError` and optional DPoP proof hook.
- Build + 3 Node HTTP tests in CI (`sdk` job), SBOM/OSV scan includes the SDK lockfile.
- The bundled dashboard itself consumes `@auctora/sdk` through a thin `frontend/src/lib/api.ts`
  adapter, so API contract changes break our own UI build/tests immediately (dogfooding).

### M3.5 — Real OAuth connectors with encrypted refresh-token brokering ✅ done
- Pluggable authorization-code + PKCE (S256) connectors driven by BYO OAuth app config (GitHub and
  Google presets; `AUCTORA_OAUTH_<PROVIDER>_CLIENT_ID` / `_CLIENT_SECRET` activate a provider).
- `POST /api/workspaces/{ws}/oauth/{provider}/start` + public `GET /api/oauth/callback` (single-use state,
  10-minute TTL) store the token pair encrypted in the credential vault (`OAUTH2` kind, masked hint).
- `OAuthBroker.resolveForTool` refreshes access tokens proactively 60 s before expiry, rotates the
  ciphertext in place and emits metadata-only `oauth.connected` / `oauth.token_refreshed` audit events;
  `DELETE /api/workspaces/{ws}/oauth/{provider}` revokes remotely and removes the credential.
- `V6__oauth_pending.sql` (common) + `V7__oauth_pending_rls.sql` (PostgreSQL FORCE RLS); verified against
  a local mock OAuth provider in JUnit and prod-stack endpoint checks in Playwright.

### M3.6 — Dashboard-managed configuration ✅ done
- `GET/PUT /api/settings` (global admin gate) persists user-appropriate runtime configuration in
  `instance_settings` (`V8__instance_settings.sql`); static defaults in `application.yml` seed the singleton and
  `InstanceSettingsService.get()` reads the row from PostgreSQL on every call with no per-JVM config cache, so a
  saved dashboard override takes effect immediately across replicas without a restart.
- Exposed in Settings: agent/approval TTLs, delegation max depth, DPoP toggle, max body size,
  audit-export endpoint/secret (write-only)/interval/batch size. Deployment secrets, Spring profile,
  CORS origins and RLS stay environment-only.
- Settings page also manages OAuth connectors (`/api/oauth/providers`, connect/disconnect); Policy page
  exposes Policy Copilot and shadow mode; typed methods added to `@auctora/sdk` (dogfooded by the UI).

### M3.7 — OIDC/SSO for human login ✅ done
- Opt-in BYO OIDC provider via issuer discovery (superseded by M4.5: OWNER-managed IdP via
  `/api/oidc/settings`, no `AUCTORA_OIDC_*` env vars).
- Spring Security OAuth2 Client authorization-code flow redirects back with a one-time, SHA-256-hashed,
  60-second code (`V9__oidc_login_codes.sql` + `V10__oidc_no_rls.sql`); the SPA exchanges it via
  `POST /api/auth/oidc/exchange` for Auctora's stateless human JWT. First-time SSO users get a seeded
  workspace and an unusable local password.
- `/api/public/auth-options` lets the Login page render the SSO button only when configured.

### M3.8 — Horizontal scaling foundations ✅ done
- `EventBus` now persists events in `workspace_events` (`V11` + `V12` PostgreSQL RLS) and each instance
  polls for its local SSE subscribers (default 500 ms, 1-hour retention), so browsers connected to any
  replica receive the same events. `AuditService` publishes every audit event as `audit.appended`
  (`type`, `id`, `seq`) via `publishAfterCommit`, so each event produces exactly one SSE frame.
- `instance_settings` and `oidc_settings` are DB-backed with no per-JVM config cache: OWNER changes on
  any replica propagate immediately to every other replica without a restart.
- `MockSaasService` state moved from in-memory maps to `mock_saas_state` JSON rows locked with
  `SELECT ... FOR UPDATE` inside a transaction, giving every replica the same customers/orders/tickets
  and preventing concurrent refund overspend.
- Remaining per-JVM state is limited to rate-limit counters, the DPoP proof replay guard, and
  audit-export cursors; proxy-level limits are required across replicas.

### M3.9 — Python SDK + CLI ✅ done
- `sdks/python/` (`auctora-sdk`): stdlib-only typed Python client mirroring the TypeScript SDK
  (auth/SSO options, agents, token exchange, gateway ALLOW/ASK/DENY, delegation, MCP, policy copilot/shadow,
  audit verify/anchor/export, instance settings, OAuth connectors) plus `AuctoraError` and optional DPoP hook.
- `auctora` CLI with JSON output for signup/login/me, settings, agents/secret rotation, token exchange,
  gateway actions, delegation, MCP, copilot, audit verification and anchors.
- `make test-python-sdk` and CI `python-sdk` job run 5 local HTTP tests (no external deps).

## M4 — Multi-user teams and zero baked-in configuration

### M4.1 — Teams, multiple users per workspace and simple RBAC ✅ done
- `teams` table (`V13` + `V14` PostgreSQL RLS) and `TeamService`/`TeamController`: add existing users by email
  or auto-create new accounts (one-time generated password returned to the inviting admin), change roles,
  remove members, last-OWNER protection.
- Exactly three roles: **OWNER** (global admin: instance settings, can grant OWNER), **ADMIN** (team admin:
  manage members and resources in their workspace), **MEMBER** (read-only). First account is OWNER;
  subsequent signups are ADMIN of their own workspace.
- Settings → Team & access UI, typed TS/Python SDK methods, JUnit + Playwright coverage.

### M4.2a — Remove baked-in secrets and provider presets ✅ done
- Initially removed all default secrets from every profile; later relaxed for zero-setup `dev` only
  (`application-dev.yml` carries local-only JWT/master/DB defaults; `prod` still requires operator secrets).
- No bundled OAuth provider presets (GitHub/Google URLs/scopes removed): initially registered by operators via
  `AUCTORA_OAUTH_<NAME>_*` variables (superseded by M4.3 OWNER-managed providers).

### M4.5 — OWNER-managed OIDC/SSO IdP ✅ done
- Removed all `AUCTORA_OIDC_*` env configuration. IdP settings (enabled, issuer, client ID, encrypted client
  secret, scopes, claim mapping, auto-provision, button label) are managed by the OWNER via
  `GET/PUT /api/oidc/settings` backed by `oidc_settings` (`V16`).
- `OidcSettingsService` reads `oidc_settings` from PostgreSQL on every call (no per-JVM config cache),
  and `OidcClientRegistrationRepository` compares a fingerprint of issuer URI, client ID, client secret
  and scopes to rediscover the issuer dynamically on settings change (clearing the registration when
  disabled, warning on an invalid issuer); no restart needed and changes propagate across replicas.
  Login page SSO button reads `/api/public/auth-options` live; non-OWNERs get 403 on IdP settings.

### M4.4 — Server-enforced rate limits ✅ done
- Removed rate-limit enable/window/bucket fields from `/api/settings`, the dashboard, and both SDKs.
  `HardeningFilter` always enforces fixed-window per-client limits from server-level `AUCTORA_RATE_LIMIT_*`
  configuration (no user-facing toggle).

### M4.3 — OWNER-managed OAuth providers ✅ done
- Removed remaining `AUCTORA_OAUTH_*` environment configuration; OAuth providers (client ID, encrypted
  client secret, authorize/token/user-info/revoke URLs, scopes) and the callback URL/state TTL are stored
  in `oauth_providers` (`V15`) / `instance_settings` and managed by the OWNER in Settings → OAuth connectors.
- No bundled provider presets; non-OWNERs get 403 on provider configuration.

### M4.2b — Blank-slate workspaces and user-defined tools ✅ done
- Signup creates an empty workspace: no demo agent, tools, credential, policy or SaaS records.
  `POST /api/workspaces/{ws}/demo/reset` idempotently restores the optional demo template (also triggered by
  scripted Playground scenarios); `DELETE /api/workspaces/{ws}/demo` removes demo records/credential.
  Java and Playwright fixtures now seed explicitly.
- Admin-only `POST/PUT/DELETE /api/workspaces/{ws}/tools` plus a **New tool** form in Tools page: custom
  tools declare name, category, risk, JSON input schema and an HTTPS execution endpoint (method GET/POST/PUT/
  PATCH/DELETE), with optional brokered credential injection. `ToolService.execute` calls the endpoint through
  the existing gateway policy/approval/Intent Guard/audit pipeline, with SSRF/private-address checks and
  `http://localhost` allowed only in `dev`.
- Removed all OWNER-setting env placeholders (`AUCTORA_TOKEN_TTL`, `AUCTORA_APPROVAL_TTL`,
  `AUCTORA_DPOP_ENABLED`, `AUCTORA_DELEGATION_MAX_DEPTH`, `AUCTORA_MAX_BODY_BYTES`, `AUCTORA_AUDIT_EXPORT_*`)
  from `application.yml` and `docker-compose.yml`; those settings are now static defaults overridden in the dashboard.

### Deferred (not scheduled)
Multi-region deployments and operational/compliance programs (SOC 2, ISO 27001) are intentionally
skipped for now. All code-deliverable M1, M2 and M3 milestones are complete; see README for running
and deploying Auctora.
