# Policy language

Auctora evaluates **structured, versioned workspace policies** deterministically before any LLM is involved.
The policy engine is intentionally small and fail-closed: if no rule matches, the action is denied.

## Policy document

```json
{
  "name": "Support Safety Policy",
  "requireIntentCheck": true,
  "maxActionsPerDay": 500,
  "maxDailyAmount": 500,
  "rules": [
    {
      "id": "rule-read",
      "name": "Read-only lookups",
      "effect": "ALLOW",
      "tools": ["crm.get_customer", "billing.get_order", "kb.search_ticket"],
      "conditions": []
    },
    {
      "name": "Refund up to $100",
      "effect": "ALLOW",
      "tools": ["billing.issue_refund"],
      "conditions": ["args.amount <= 100"]
    },
    {
      "name": "Refund $100-$500 needs a human",
      "effect": "ASK",
      "tools": ["billing.issue_refund"],
      "conditions": ["args.amount > 100 && args.amount <= 500"]
    },
    {
      "name": "Refund over $500 is blocked",
      "effect": "DENY",
      "tools": ["billing.issue_refund"],
      "conditions": ["args.amount > 500"]
    }
  ]
}
```

| Field | Rules |
| --- | --- |
| `name` | Required, non-blank (trimmed) |
| `requireIntentCheck` | Boolean. When `true`, an `ALLOW` for a `WRITE` tool goes to the Intent Guard |
| `maxActionsPerDay` | Integer, `1 … 1,000,000`; enforced per agent per UTC day for executed actions |
| `maxDailyAmount` | Number, `>= 0`; `0` disables the amount limit. Sums the `amount` argument (when numeric) of executed actions per agent per UTC day; a call that would exceed the limit is denied |
| `rules` | Required, `1 … 60` rules |
| `rules[].id` | Optional. Missing/blank generates `rule-<8 hex>`. Duplicate ids are replaced with generated ids |
| `rules[].name` | Required, non-blank |
| `rules[].effect` | `ALLOW`, `ASK`, or `DENY` (case-insensitive, normalised to upper case) |
| `rules[].tools` | Tool names. Every entry must exist in the workspace's tool registry. Empty or omitted means the rule applies to **all** tools |
| `rules[].conditions` | Optional list of boolean expressions. An empty list always matches. All expressions must be true (logical AND) for the rule to match |

Invalid updates (`invalid_policy`, HTTP 400) are rejected without creating a new version. Validation checks the
name, limits, rule count, effects, tool names, and that every condition parses as a Spring expression.

## Evaluation

1. Resolve the active policy for the calling agent: an explicit agent→policy binding if present, otherwise the
   workspace's active policy. No policy at all is a DENY (`no_policy`).
2. Select rules whose `tools` is empty or contains the called tool name. (A disabled tool is denied before
   policy evaluation.)
3. For each selected rule, evaluate all `conditions` against the call context. A condition that throws during
   evaluation (for example because it references an argument that was not supplied) simply does not match; it
   never turns into an allow or a server error.
4. Combine matched rules with strict precedence:

   ```
   any DENY  → DENY   (first matching DENY rule in list order is reported)
   else any ASK  → ASK  (first matching ASK rule)
   else any ALLOW → ALLOW (first matching ALLOW rule)
   else          → DENY  ("No policy rule permits this action (default deny).")
   ```

Precedence is independent of rule order and of how many rules match. Adding a `DENY` rule can never be
overridden by an `ALLOW`. All rules are evaluated in order of appearance only to choose which rule id/name to
report for the winning effect.

The response from a decision carries: `effect`, `ruleId`, `ruleName`, `reason`, and `tool` in audit payloads.

### After policy

- `DENY` → 403, no approval, not counted toward usage.
- `ASK` → an approval request is created (202) with the policy rule id/name as the driver; the Intent Guard is
  not called.
- `ALLOW` → daily limits are checked (`limit_exceeded` → 403, not counted), then the Intent Guard runs for
  `WRITE` tools if `requireIntentCheck` is true:
  - `ALIGNED` → execute;
  - `ESCALATE` → approval request created (202), no execution until approved;
  - the guard can never change a policy `DENY` or `ASK`.

## Condition expressions

Conditions are boolean Spring Expression Language (SpEL) expressions evaluated with
`SimpleEvaluationContext.forPropertyAccessors(new MapAccessor())`. That restricted context permits property
navigation on maps and values, literals, and standard operators, but **not** method invocation on arbitrary
objects, type references (`T(...)`), constructors, or bean references. (Expressions that attempt those still
parse; they just fail evaluation, which makes the rule not match — i.e. fail closed.)

### Context root

| Expression | Value |
| --- | --- |
| `args` | Map of tool arguments, e.g. `args.amount`, `args.orderId`, `args['reason']` |
| `tool.name` | The tool being called |
| `actor.agentId` / `actor.agentName` | The calling agent |
| `principal.userId` | The user on whose behalf the agent's token was minted |

In a dry-run from the Policy page the preview actor is `{agentName: "Preview agent"}` and the chosen/first agent
id; in the Playground scripted flow the actor is the session's agent and the requesting user.

### Supported syntax (examples)

| Expression | Meaning |
| --- | --- |
| `args.amount <= 100` | Numeric comparison; tool arguments arrive as JSON numbers |
| `args.amount > 100 && args.amount <= 500` | Logical AND |
| `args.amount > 500 \|\| args.currency == 'EUR'` | Logical OR |
| `!(args.reason == null)` / `args.reason != null` | Null checks (missing argument → `null` property → evaluation error → rule not matched) |
| `args.orderId == '1042'` | String equality |
| `args.amount + 10 > 100` | Arithmetic |
| `tool.name == 'billing.issue_refund'` | Tool guard inside a catch-all rule |
| `principal.userId == '…'` or `actor.agentId == '…'` | Per-user/agent narrowing (UUIDs; rarely useful in static policy) |

Notes and pitfalls:

- A missing argument makes the property access throw and the rule **not match**. Put a permissive rule after
  (or rely on the default deny) rather than expecting an exception to be ignored.
- `args.amount` may be absent on tools that have no `amount` argument — always scope amount conditions to the
  refund/amount-bearing tool via `rules[].tools`.
- Expressions are combined with AND within a rule. To express OR, write it in one expression.
- Method calls such as `args.reason.startsWith('x')` or `args.reason.matches('...')` are not supported by the
  restricted evaluation context; such a condition fails to match. Use equality against enumerated values or
  split rules instead. (If you need richer predicates, express them as multiple rules with the same effect.)

## Versioning and atomicity

- `PUT /api/workspaces/{ws}/policy` publishes a **new immutable version** with `version = previous max + 1`.
  The previous active version is marked inactive and retained in history; agents bound to the old active
  policy are rebound to the new one in the same transaction.
- `GET /api/workspaces/{ws}/policy` returns the active version; `GET /api/workspaces/{ws}/policies` returns up
  to 50 versions newest-first with `active` flags.
- Publishing takes effect immediately for the next gateway call because each call loads the active policy.
- Publishing logs `policy.updated` to the audit chain (`policyId`, `name`, `version`, `requireIntentCheck`,
  limits, `ruleCount`).

## Dry run

`POST /api/workspaces/{ws}/policy/test` evaluates a **draft** without saving, executing, counting usage,
creating approvals, or auditing. Any omitted draft field falls back to the active policy (rules, name,
`requireIntentCheck`, limits). Request body:

```json
{
  "tool": "billing.issue_refund",
  "args": { "orderId": "1042", "amount": 90 },
  "agentId": null,
  "name": "Draft",
  "requireIntentCheck": true,
  "maxActionsPerDay": 500,
  "maxDailyAmount": 500,
  "rules": [ /* same schema as the policy document */ ]
}
```

Response:

```json
{
  "effect": "ASK",
  "ruleId": "rule-refund-ask",
  "ruleName": "Refund $100-$500 needs a human",
  "reason": "Human approval required by policy rule: Refund $100-$500 needs a human",
  "intentCheckApplies": false,
  "notes": ["Daily and per-agent limits are enforced at call time after this rule decision."]
}
```

- `intentCheckApplies` is `true` only when the draft's `requireIntentCheck` is true, the decision is `ALLOW`,
  and the tool is a known `WRITE` tool — i.e. when the Intent Guard would be consulted next. It is `false` for
  read-only tools, for ASK/DENY outcomes, and for unknown tool names.
- The dry run does **not** execute limits or the Intent Guard; the `notes` array reminds the editor of that.
- Dry-run evaluation is deliberately lenient so half-edited drafts still preview: an unknown tool name matches
  no tool-specific rule (a catch-all rule with no conditions could still permit it), an empty rule list is
  default deny, and a malformed condition expression fails evaluation and is treated as not matching.
  `400 invalid_policy` from strict draft validation is returned only by the publish endpoint (`PUT /policy`),
  which is the gate that guarantees a stored policy is complete and references only registered tools.

## Daily limits

- Counters are keyed by `(workspace_id, agent_id, UTC day)` and are incremented **only when an action executes**
  (immediate ALLOW execution or approved execution). Denied calls, ASK creations, Intent Guard escalations, and
  dry runs do not count.
- Both limits are checked for any argument map containing a numeric `amount`; amount-less tools only count
  toward `maxActionsPerDay`.
- Approval re-validation re-checks limits at execution time, so pending approvals cannot overshoot the day's
  budget after other calls have spent it.
- Limit denials are `DENY` with `ruleId` absent/null and a reason beginning `Daily action limit reached` or
  `Daily amount limit exceeded`.

## Worked examples

| Tool call | Policy outcome | Then |
| --- | --- | --- |
| `billing.get_order {orderId: "1042"}` | `ALLOW` (Read-only lookups) | Execute; broker not involved |
| `billing.issue_refund {amount: 42, …}` | `ALLOW` (Refund up to $100) | Limits → Intent Guard (`ALIGNED` if intent names $42/order 1042) → broker injects billing credential → execute |
| `billing.issue_refund {amount: 45, …}` with intent that never mentions $45 | `ALLOW` | Intent Guard `ESCALATE` → approval (202) |
| `billing.issue_refund {amount: 120, …}` | `ASK` (Refund $100-$500 needs a human) | Approval (202); Intent Guard not called |
| `billing.issue_refund {amount: 5000, …}` | `DENY` (Refund over $500 is blocked) | 403; no approval; not counted |
| `crm.get_customer` after removing the read rule | default `DENY` | 403 with `No policy rule permits this action (default deny).` |
