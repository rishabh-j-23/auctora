# ADR-0003: The Intent Guard can only escalate

- Status: Accepted (alpha)
- Date: 2026-12

## Context

Deterministic policy can express limits ("refund up to $100") but not whether a specific call matches what the
human actually asked for. A prompt-injected agent may propose an action that is individually within policy
limits but was never requested by the user. For example, a poisoned support ticket asks for a $5,000 refund
(blocked by a deny rule) and a $45 "fallback" refund (allowed by the $100 auto-allow rule) even though the
user's request was only to "work ticket T-9001".

An LLM can help judge this intent alignment. The design question is what authority that judgement should carry.

## Decision

- The **deterministic policy remains the sole grantor of authority.** It is evaluated first.
- The Intent Guard runs **only after a deterministic `ALLOW`**, and **only for `WRITE` tools** when the active
  policy has `requireIntentCheck = true`. Policy `DENY` and `ASK` short-circuit it.
- Its output vocabulary is exactly **`ALIGNED` or `ESCALATE`**:
  - `ALIGNED` leaves the policy `ALLOW` in place (the call proceeds normally, subject to credential brokering
    and execution);
  - `ESCALATE` converts the call into an approval request (HTTP 202 `ASK`) for a workspace admin.
- The guard can never produce `ALLOW` for a policy `DENY`, can never turn a policy `ASK` into an automatic
  allow, and can never modify arguments or credentials.
- With a workspace LLM key (BYOK) and a non-scripted call, the guard asks the configured model for a strict
  JSON verdict `{verdict, confidence, reason, flags}`. Only `aligned` with confidence ≥ 0.6 is `ALIGNED`;
  `uncertain`, `misaligned`, low confidence, unparsable output, and provider/timeout errors all `ESCALATE`.
- Without a key, or in scripted Playground scenarios, a deterministic heuristic produces the verdict from
  amount/order references in the stated intent versus the proposed call.
- Every run is persisted in `ai_runs` and summarised in an `intent.evaluated` audit event; approval requests and
  gateway responses carry the verdict, reason, confidence, flags, engine (`llm`/`heuristic`) and mode
  (`live`/`no_key`/`scripted`).

## Consequences

**Positive**

- Prompt injection can at worst waste a human's time on an approval; it cannot expand authority beyond what the
  deterministic policy already allows.
- Model failures fail safe: unavailable/unparseable → human review, never auto-approval.
- The product works with zero external dependencies (heuristic fallback), while BYOK unlocks semantic
  judgement; the demo is deterministic and repeatable.
- Every escalation is explainable and auditable (reason, flags, model run id).

**Negative / accepted risks**

- More approvals when the heuristic is conservative (e.g. a user intent that omits an explicit amount, such as
  "just fix it", escalates refunds). This is by design for write tools.
- Human-approval latency for legitimate calls when no key is configured or when the LLM is uncertain.
- LLM verdicts are probabilistic; a confidently wrong "aligned" only matters for calls that deterministic
  policy already allows.
- The live LLM judge sends the intent text and tool arguments to the workspace's configured provider. Workspaces
  without a key never make external calls.

## Alternatives considered

| Option | Why not |
| --- | --- |
| LLM as the primary decision-maker | Non-deterministic, prompt-injectable, not acceptable as the authority boundary |
| LLM can grant when policy is ASK/DENY | Would let prompt injection bypass hard limits; rejected |
| LLM could "deny" directly | Not needed: `ESCALATE` already prevents execution until a human decides; keeping the vocabulary binary simplifies the state machine and audit story |
| No Intent Guard | Fails the core product theme: intent-aware delegated authority |
