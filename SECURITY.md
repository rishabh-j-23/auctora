# Security policy

Auctora is an authorization layer for AI agents, so security reports are taken seriously even in the alpha.

## Supported versions

| Version | Status | Security fixes |
| --- | --- | --- |
| `main` (0.1.x alpha) | Supported | Yes, best effort |
| Older snapshots / forks | Unsupported | No |

The project is pre-1.0; APIs and storage schemas may change between releases with migration notes.

## Reporting a vulnerability

**Please do not open a public GitHub issue for security vulnerabilities.**

Report privately through GitHub's **Security → Report a vulnerability** flow (Security Advisories) on the
repository, or contact the maintainers through a private channel listed in the repository profile. If the
repository has not been published yet, send the report directly to the person who shared the code with you.

Please include:

- a description of the vulnerability and its impact,
- the affected component (backend endpoint, policy engine, Intent Guard, credential broker, MCP ingress,
  frontend, Docker image),
- reproduction steps or a proof-of-concept (a failing test or `curl` transcript is ideal),
- any preconditions (role, workspace state, configuration),
- whether you would like to be credited, and under what name.

We will acknowledge receipt, investigate, and keep you informed of the fix and disclosure timeline. Please give
us a reasonable window to ship a fix before publishing details. We do not currently run a paid bounty program.

## Scope

**In scope**

- Authentication, session handling, and authorization/tenant isolation bypasses
- Policy engine escapes or ways to get an action allowed that policy should deny
- Ways to bypass approvals, replay an approval, execute an approved action more than once, or execute after
  revocation
- Intent Guard weaknesses that expand authority rather than escalate
- Credential or LLM key disclosure (through APIs, logs, audit records, Playground transcripts, errors, or
  ciphertext extraction without the master key)
- Audit log tampering or secret leakage within the documented threat model
- MCP / gateway ingress issues (token confusion, cross-agent approval access)
- Prompt-injection paths that cause an unauthorized action without human involvement
- Remote code execution, SSRF, or injection in the backend or bundled dashboard
- Container/deployment misconfiguration in the supplied `Dockerfile` / `docker-compose.yml`

**Out of scope (known limitations documented in [docs/threat-model.md](docs/threat-model.md))**

- Attacks requiring the host, database, `AUCTORA_JWT_SECRET`, or `AUCTORA_MASTER_KEY` (trusted by design)
- Stolen human JWTs remaining valid until their 12-hour expiry (stateless sessions; see ADR-0001)
- Missing rate limiting / CAPTCHA / email verification / MFA / password reset (not in M1)
- Lack of PostgreSQL row-level security or external audit anchoring
- Mock SaaS tools not being real third-party connectors
- Missing security headers (CSP, HSTS) unless paired with an application vulnerability
- Reports from automated scanners without a demonstrated exploit against a current build
- Self-XSS or social engineering of a workspace admin (admins can configure an OpenAI-compatible base URL,
  rotate secrets, etc.)

## Security model in one minute

- Authority = deterministic versioned policy (`DENY > ASK > ALLOW`, default deny), bounded by per-agent daily
  limits. The LLM-based Intent Guard can only turn an `ALLOW` into a human approval.
- Approvals require a workspace admin, are bound to an exact action hash and token family, expire, re-validate
  agent/token/tool/policy/limits immediately before execution, and execute at most once.
- Credentials and LLM keys are encrypted at rest with AES-256-GCM and per-record keys derived from
  `AUCTORA_MASTER_KEY`; plaintext is injected only server-side at tool egress and never returned or audited.
- Agent tokens are short-lived, intent-bound, revocable by agent and token family; disabling an agent or rotating
  its secret revokes both and cancels pending approvals.
- Audit events form a per-workspace SHA-256 hash chain with verification and append-ordered JSONL export.

Read [docs/threat-model.md](docs/threat-model.md) for the full analysis and residual risks.

## Hardening checklist for hosted deployments

- [ ] Generate strong unique secrets: `AUCTORA_JWT_SECRET` (≥ 32 random chars, e.g. `openssl rand -base64 48`),
      `AUCTORA_MASTER_KEY` (≥ 24 random chars; rotate only with a plan to re-enter stored credentials/keys),
      and the PostgreSQL password.
- [ ] Run with `SPRING_PROFILES_ACTIVE=prod` and a reachable PostgreSQL database (`SPRING_DATASOURCE_URL`,
      `_USERNAME`, `_PASSWORD`, or Compose's defaults). The `prod` profile refuses to start with missing/weak JWT
      or master-key secrets and limits CORS to same-origin (or `AUCTORA_FRONTEND_ORIGIN`). Terminate TLS at a
      reverse proxy and forward only HTTPS.
- [ ] Serve the bundled SPA from the same Spring Boot process (single VM/port) unless you deliberately set
      `AUCTORA_FRONTEND_ORIGIN` for a separately hosted frontend.
- [ ] Put rate limiting and request-size limits in front of `/api/auth/*`, `/api/v1/tokens`, `/gateway/*`, and
      `/api/workspaces/*`.
- [ ] Restrict outbound network egress from the app container (especially if `OPENAI_COMPATIBLE` providers are
      allowed) and restrict inbound access to the database.
- [ ] Back up PostgreSQL and periodically export audit JSONL / `headHash` to append-only storage outside the
      database to strengthen tamper evidence.
- [ ] Add security headers (CSP, HSTS, X-Content-Type-Options, Referrer-Policy) at the reverse proxy.
- [ ] Monitor audit events, approvals, failed token exchanges, and `demo.reset` usage; keep dependencies patched
      and rebuild the image regularly.
- [ ] Treat the public demo as untrusted: signup is open in M1, so isolate it from any sensitive network or data.
