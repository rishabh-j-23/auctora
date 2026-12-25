# Contributing to Auctora

Thanks for your interest! Auctora is an Apache-2.0 project and contributions of all sizes are welcome — bug
reports, docs fixes, integration tests, UI polish, and features from the roadmap.

## Ground rules

- Be respectful and constructive. Harassment or discrimination is not tolerated.
- By contributing, you agree that your contributions are licensed under the [Apache License 2.0](LICENSE)
  (no separate CLA is required).
- Never include real secrets, production credentials, or personal data in issues, commits, tests, or fixtures.
- For security issues, follow [SECURITY.md](SECURITY.md) instead of opening a public issue.

## Development setup

**Prerequisites:** Java 21, Maven 3.9+, Node 22+ (npm), and Docker (or a local PostgreSQL 16 server).

```bash
# Provide your own secrets (no defaults are bundled in any profile)
export AUCTORA_DEV_DB_PASSWORD="$(openssl rand -base64 24)"
export AUCTORA_JWT_SECRET="$(openssl rand -base64 48)"
export AUCTORA_MASTER_KEY="$(openssl rand -base64 48)"
export SPRING_DATASOURCE_PASSWORD="$AUCTORA_DEV_DB_PASSWORD"

# Local database (PostgreSQL 16 on localhost:5432, user auctora + your password)
docker compose -f docker-compose.dev.yml up -d

# Backend (`dev` profile, PostgreSQL on localhost:5432)
cd backend
mvn spring-boot:run            # http://localhost:8080

# Frontend dev server (proxies /api, /gateway, /actuator to :8080)
cd frontend
npm install
npm run dev                    # http://localhost:5173

# Or build the dashboard into the jar and run one process
cd frontend && npm run build
cd ../backend && mvn package && java -jar target/auctora-0.1.0-SNAPSHOT.jar
```

No API keys are needed for development: scripted Playground scenarios and the heuristic Intent Guard cover the
entire pipeline. Live Playground chat and the LLM Intent Guard are BYOK features.

## Before you open a pull request

Run the same checks as CI (or use the project-level `Makefile`, `make help` lists all targets):

```bash
make test            # 51 backend ITs (H2) + TS/Python SDK tests + frontend lint/build
make test-e2e        # full-stack Playwright + Docker Compose suite (prod image, PostgreSQL, browser)
```

`make test-e2e` builds the production image, starts an isolated `prod`-profile Compose stack on port
`18080` with fresh random secrets, and tears it down afterwards. Run `make test-e2e-ui` for just the
browser flow or `make test-e2e-api` for just the API/deployment specs. To target an existing server,
set `AUCTORA_E2E_EXTERNAL_URL` (or `make E2E_PORT=... test-e2e` to pick another port).

If you touched `Dockerfile`, `docker-compose.yml`, or dependencies that affect packaging:
refresh digest pins deliberately (`docker buildx imagetools inspect <tag>`) and confirm `mvn -B package`
regenerates `backend/target/bom.json` (CycloneDX SBOM):

```bash
docker build -t auctora:dev .
```

## Code style

**Backend (Java 21 / Spring Boot 3.5)**

- Follow the existing package layout (`config`, `web`, `service`, `common`) and constructor injection.
- Use `JdbcClient` with named parameters (`:ws`, `:id`, …) and always scope queries by `workspace_id` (or via a
  workspace-scoped join). New tenant-facing resources must return `404` for foreign ids, matching the existing
  controllers.
- New domain failures should throw `ApiException` with a machine-readable lower_snake `code` and a concise human
  `message`; the global handler maps it to `{error, message}`. Keep existing codes stable — tests and the
  frontend depend on them.
- Every new mutating flow should emit an audit event using metadata only (ids, names, tool, decision, reason).
  Never put credentials, ciphertexts, password hashes, or raw tokens into audit payloads, responses, logs, or
  Playground transcripts.
- Anything that grants authority must be deterministic and fail closed; anything LLM-driven must be able to
  escalate only (see [ADR-0003](docs/adr/0003-intent-guard-escalation-only.md)).
- New policies or schema changes go through a new Flyway migration; do not edit released migrations. Keep SQL
  compatible with both PostgreSQL 16 and the test suite's H2 `MODE=PostgreSQL` (H2 is test-scoped only).
  PostgreSQL-only files go under `db/migration/postgresql/`. When adding a table with `workspace_id`,
  enable `FORCE ROW LEVEL SECURITY` and a `tenant_isolation` policy in the same migration (see
  `V3__tenant_rls.sql`); runtime queries run as `auctora_app` with `app.tenant_id` set.
- Add or update integration tests under `backend/src/test/java/dev/auctora/` using `ApiTestSupport`. Each test
  should sign up its own tenant so tests stay order-independent. Assert both the success path and at least one
  denial/validation path for new endpoints.

**Frontend (React 19 / TypeScript / Vite / Tailwind v4)**

- Keep API calls in `src/lib/api.ts` / typed helpers in `src/lib/types.ts`; use TanStack Query for server state
  and invalidate the relevant query keys after mutations.
- Use the existing UI primitives in `src/components/ui.tsx` and patterns in `src/pages/` (loading, empty and
  error states) rather than introducing a new component library.
- The dashboard must remain usable at mobile widths (~390 px) and keyboard accessible.
- Do not add client-side secret storage or render untrusted HTML (`dangerouslySetInnerHTML`).

**Docs and scripts**

- If you change config env vars, endpoints, error codes, policy fields, or the approval state machine, update
  `README.md` and the relevant `docs/` page in the same PR.
- `e2e/tests/` is the contract for the deployed demo; add or extend a Playwright spec when you add a
  user-visible flow (prefer exercising it in the browser for UI changes and via the API client for
  gateway/policy/backend changes).

## Adding a built-in tool

1. Register the tool in `SeedService` (name, schemas, `READ`/`WRITE` category, risk level, optional credential).
2. Implement execution in `MockSaasService` (workspace-isolated state) and dispatch it in `ToolService`.
3. Decide its default policy treatment and update the seeded Support Safety Policy if it is a write tool.
4. Add integration tests: ALLOW path, DENY/ASK path, Intent Guard applicability, tenant isolation, and audit
   records without secrets.

## Commit and PR guidelines

- Keep commits focused and write imperative, descriptive messages ("Add approval expiry re-check test").
- Describe in the PR: what changed and why, how it was tested, and any user-visible or security-relevant
  impact. Link related issues.
- Call out deviations from the threat model or new residual risks explicitly; update `docs/threat-model.md`
  when a change alters the trust boundaries.
- Small, reviewable PRs get merged fastest. Draft PRs are welcome for early feedback.

## Where to start

- Issues labelled `good first issue` / `help wanted`.
- Items listed as deferred in [docs/roadmap.md](docs/roadmap.md) are good larger discussions - open an
  issue to align on the design before writing code.
- Docs improvements (examples, diagrams, clearer policy recipes) are always appreciated.
