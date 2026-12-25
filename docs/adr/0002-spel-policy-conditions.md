# ADR-0002: SpEL-based policy conditions instead of Cedar

- Status: Accepted (alpha)
- Date: 2026-12

## Context

Auctora's policy must decide, for each proposed tool call, among `ALLOW`, `ASK`, and `DENY`, with **default
deny** and **DENY > ASK > ALLOW** precedence, and it must support conditions over tool arguments such as
`amount <= 100`. The initial design named a Cedar policy engine, but the Java Cedar binding was dropped during
implementation to avoid a low-maturity/unmaintained dependency in the core authorization path (the project
uses Java 21 + Spring Boot 3.5 and wants a small, auditable dependency surface).

Even with a policy language, Auctora needs a structured rule representation the dashboard can edit, validate,
preview, and version without hand-writing a policy DSL.

## Decision

- A policy is a **JSON document**: `name`, `requireIntentCheck`, `maxActionsPerDay`, `maxDailyAmount`, and a list
  of rules `{id?, name, effect, tools[], conditions[]}`.
- The gateway resolves tool applicability in Java, then evaluates each rule's `conditions` (a list of SpEL
  boolean expressions, ANDed) using Spring's `SpelExpressionParser` on a **`SimpleEvaluationContext` configured
  only with a `MapAccessor`**.
- Context root: `args` (tool arguments map), `tool.name`, `actor.agentId`/`actor.agentName`,
  `principal.userId`.
- If any condition throws during evaluation (missing argument, unsupported operation, type reference attempt),
  the rule **does not match**. No fallback to allow.
- Precedence is implemented in Java, not in the expression language: any matching DENY wins, then ASK, then
  ALLOW, otherwise default deny.
- Publishing validates the draft: non-empty name, `maxActionsPerDay` 1…1,000,000, `maxDailyAmount >= 0`,
  1…60 rules, every rule name non-blank, effect ∈ {ALLOW, ASK, DENY}, every tool name registered in the
  workspace, and every condition parseable. Invalid drafts are rejected with `400 invalid_policy` and no
  version is created.
- Every publish creates a new immutable version (monotonically increasing per workspace); history is retained
  and the previous version is deactivated. A dry-run endpoint evaluates an unsaved draft without side effects.

## Why this is safe enough for the alpha

- **Default deny + Java-side precedence** keep the authority decision small and easy to audit. SpEL does not
  express effect precedence; it only says whether one rule's conditions hold for a call.
- **`SimpleEvaluationContext`** is Spring's restricted evaluation mode for data binding. It disables type
  references (`T(...)`), constructors, bean references, and method invocation on arbitrary objects, closing the
  classic SpEL RCE surface. Attempts such as `T(java.lang.Runtime).getRuntime()` fail evaluation and simply do
  not match (verified in the dry-run demo).
- **Fail-closed**: any evaluation exception means the rule does not match; with no other matching rule the call
  is default-denied.
- Rules are stored as normalised JSON on the policy version; the expression parser only ever sees
  administrator-authored conditions, never tool arguments as code.

## Consequences

**Positive**

- No extra runtime dependency; reuses Spring Expression Language already on the classpath (used only as a
  parser/evaluator, not as an injection vector).
- Conditions are expressive enough for the domain: numeric comparisons, logical operators, equality, null
  checks, arithmetic, map indexing.
- Structured rules map cleanly to the dashboard editor, dry-run and versioning.

**Negative / limitations**

- SpEL is not a formally verifiable policy language; there is no static type checking of expressions against
  tool argument schemas, no policy linter, and no partial evaluation. Rule authors must scope amount
  conditions to the right tools.
- Method calls (`args.reason.startsWith(...)`, `matches(...)`) are unavailable in the restricted context;
  conditions that use them silently fail to match. Richer predicates need more rules or a future expression
  layer.
- Dry-run evaluation is lenient (unknown tool names and unparseable conditions simply don't match) so
  half-edited drafts preview; strict validation happens on publish.
- Per-agent policy binding exists in the data model (`agent_policies`) but the UI only edits the workspace
  policy in M1.

## Alternatives considered

| Option | Why not now |
| --- | --- |
| Cedar (Java bindings) | Dropped during implementation: binding maturity/maintenance and conversion cost from structured UI rules |
| OPA / Rego | Extra sidecar/service or JNI, heavier deployment for a single-image demo, Rego authoring is not friendly to dashboard editing |
| Custom condition DSL | Would require parser, evaluator, tests and docs from scratch; SpEL restricted context covers the needed operators |
| LLM-evaluated policy | Non-deterministic and inadmissible as the authority boundary; LLM is used only by the Intent Guard to escalate |
