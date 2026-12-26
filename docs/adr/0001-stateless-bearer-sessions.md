# ADR-0001: Stateless bearer sessions for the alpha

- Status: Accepted (alpha)
- Date: 2026-12

## Context

Auctora has two kinds of callers:

1. **Agents** calling the gateway (`POST /gateway/v1/actions`, `POST /gateway/mcp`) with a bearer token that is
   minted per intent and meant to be short-lived and revocable.
2. **Humans** using the React dashboard, which calls the `/api/**` management API.

The M1 scope explicitly excludes OIDC/SSO and asks for a deployable, multi-tenant demo with a small, reviewable
security surface. We needed a human-session mechanism that works from the SPA and from curl, avoids a stateful
session store, and keeps the backend horizontal-scaling-friendly for the future.

## Decision

- Human authentication uses **stateless HS256 JWTs** (`typ=human`, 12-hour expiry, issuer `auctora`) issued on
  signup/login after BCrypt password verification.
- The SPA stores the token in `localStorage` (`auctora.token`) and sends it as `Authorization: Bearer …` on
  every request. No cookies are used.
- JWT validation is delegated to **Spring Security's OAuth2 Resource Server** (`http.oauth2ResourceServer().jwt()`
  with `NimbusJwtDecoder` over HS256; see `SecurityConfig` and `docs/architecture.md` §3). Two ordered stateless
  resource-server filter chains validate the token and build the principal: `/api/**` requires a human token
  (`typ=human`) and converts it to an `AuthUser`; `/gateway/**` requires an agent token (`typ=agent`). There is no
  hand-written JWT servlet filter. `POST /api/auth/logout` is a no-op placeholder because the server keeps no
  session state.
- Agent tokens are a separate HS256 token type (`typ=agent`) signed with the same secret but minted only by
  `/api/v1/tokens`, with a shorter TTL (OWNER-configured `tokenTtlSeconds`, default 15 minutes), a `jti` recorded in
  `issued_tokens`, and a `token_families` row that supports revocation. The decoders enforce the token-type claim,
  so the two token types are rejected on each other's endpoints; revocation and agent status are still checked in
  `ActionService` against the database.
- CORS is limited to the configured `auctora.frontend-origin`, plus the local Vite dev origins
  (`http://localhost:5173`, `http://127.0.0.1:5173`) only when the `dev` profile is active (`auctora.dev-cors`).
  Under `prod` the default is same-origin, which is all the bundled SPA needs.

## Consequences

**Positive**

- No server-side session store, no sticky sessions; the API scales statelessly.
- No cookies → no CSRF surface for the API; simple to call from curl, tests, and the SPA.
- Logout and expiry semantics are easy to reason about; agent revocation is immediate through the database
  lookup on every agent call.

**Negative / accepted risks**

- Logout does not invalidate the JWT server-side; a stolen human token is usable until its 12-hour expiry.
  Production hardening should add a short-lived access token + refresh/rotation or move to OIDC (out of M1
  scope).
- Tokens stored in `localStorage` are readable by any XSS on the origin. React's default escaping is relied on,
  and CSP headers should be added at the reverse proxy for hosted deployments.
- Symmetric HS256 means any holder of `AUCTORA_JWT_SECRET` can mint tokens. It must be provisioned as a strong
  random secret (`openssl rand -base64 48`). `StartupChecks` warns on the development default and fails fast
  under the `prod` profile or `AUCTORA_REQUIRE_SECRETS=true`.
- There is no refresh-token flow; users re-authenticate when the 12-hour token expires.

## Alternatives considered

| Option | Why not (for M1) |
| --- | --- |
| HttpOnly session cookies | Needs CSRF protection and state (or an opaque session store); conflicts with the "stateless demo" goal and the bearer-token API style |
| Server-side opaque sessions | Extra table, cleanup and lookup on every request; little benefit before OIDC |
| RS256/EdDSA JWTs with JWKS | More key management without a concrete multi-service consumer yet; easy to add behind `JwtService` later |
| OIDC / SSO | Explicitly out of M1 scope |
| DPoP / sender-constrained tokens | Out of M1 scope; agent tokens are short-lived and revocable by family |
