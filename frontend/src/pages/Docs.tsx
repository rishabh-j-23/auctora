import { Link } from 'react-router-dom'
import { ArrowUpRight, BookOpen, Terminal } from 'lucide-react'
import { CopyButton, PageHeader, Panel, Badge } from '../components/ui'

const REPO = 'https://github.com/rishabh-j-23/auctora/blob/main'

const SETUP_STEPS = [
  { step: '1', to: '/tools', title: 'Define a tool', body: 'Tools → New tool registers an HTTPS endpoint your agents may call. Pick READ or WRITE, a JSON input schema, and an optional credential from the vault. No coding required.' },
  { step: '2', to: '/credentials', title: 'Store a credential (optional)', body: 'Credentials → Store credential. Secrets are encrypted with AES-256-GCM, shown only as a masked hint, and injected server-side as a Bearer token on authorized calls.' },
  { step: '3', to: '/agents', title: 'Create an agent', body: 'Agents → New agent gives you a client ID and one-time secret. Agents exchange these for short-lived tokens bound to the human’s stated intent.' },
  { step: '4', to: '/policy', title: 'Write a policy', body: 'Policy → edit rules (ALLOW / ASK / DENY, DENY wins, default deny). Use dry-run to test expressions before publishing a new immutable version.' },
  { step: '5', to: '/settings', title: 'Add an LLM key (optional)', body: 'Settings → LLM provider supports OpenAI, Anthropic, OpenCode Go, and OpenAI-compatible endpoints. It powers live Playground chat, Intent Guard and Policy Copilot.' },
  { step: '6', to: '/playground', title: 'Test the pipeline', body: 'Playground → run a scripted scenario (works with no key) or chat with a live model. Every call goes through the real gateway; escalations land in Approvals.' },
  { step: '7', to: '/audit', title: 'Verify & anchor the audit chain', body: 'Audit log → Verify chain recomputes every hash; Issue anchor stores a signed head hash for offsite tamper detection; Export JSONL streams events to your SIEM.' },
]

const WHERE_TO_GO = [
  { question: 'I just signed up and see nothing. What now?', to: '/docs', action: 'Follow the 7-step setup above, or Settings → Demo data → Reset demo data to load a working sample.' },
  { question: 'I want to try the product without configuring anything', to: '/settings', action: 'Settings → Demo data → Reset demo data, then Playground → Run the prompt-injection demo.' },
  { question: 'An agent call was denied', to: '/audit', action: 'Audit log shows the exact rule and reason; Policy → dry-run lets you test a change before publishing.' },
  { question: 'An action needs my approval', to: '/approvals', action: 'Approvals → expand a row to inspect exact arguments and human intent, then Approve & execute or Deny.' },
  { question: 'Rotate a leaked agent secret', to: '/agents', action: 'Agents → Rotate secret (shown once) — this revokes existing tokens and cancels pending approvals.' },
  { question: 'Give a teammate access', to: '/team', action: 'Team → Add member with OWNER (global admin), ADMIN (team admin), or MEMBER (read-only).' },
  { question: 'Enable SSO / OIDC or connect OAuth', to: '/settings', action: 'Settings → OIDC/SSO (OWNER) or OAuth connectors; no environment variables are needed.' },
  { question: 'Change token TTL, DPoP, body cap or SIEM export', to: '/settings', action: 'Settings → Instance configuration (OWNER). Rate limits stay server-enforced via env.' },
  { question: 'Delegate a scoped task to another agent', to: '/agents', action: 'Agents → Sub-agent delegation → Delegate scoped token, then Revoke subtree when done.' },
  { question: 'Check audit integrity or produce a signed snapshot', to: '/audit', action: 'Audit log → Verify chain / Issue anchor / Verify anchor / Export JSONL.' },
]

const CONCEPTS = [
  { title: 'Blank-slate by default', body: 'Signup creates only your user, workspace and membership. No agent, tool, credential, policy or sample records are seeded. Demo data is restored explicitly or by running a scripted scenario.' },
  { title: 'Delegated authority pipeline', body: 'Every gateway call (REST or MCP) verifies the agent token and stated intent, loads the active policy, evaluates DENY > ASK > ALLOW, runs the Intent Guard on WRITE tools, brokers credentials, executes once, and appends to the hash-chained audit log.' },
  { title: 'Approvals', body: 'ASK decisions and Intent Guard escalations pause execution with an action hash bound to exact tool + arguments + policy version. Approval re-validates the action, expiry, delegation chain and limits before executing exactly once.' },
  { title: 'Credential brokering', body: 'Credentials and BYOK LLM keys are encrypted at rest with per-record derived keys, never returned to agents or models, and only decrypted in memory for an authorized call.' },
  { title: 'Roles', body: 'OWNER manages global settings, OAuth providers and OIDC IdP and can grant OWNER. ADMIN manages their workspace’s agents, tools, credentials, policy, team and demo data. MEMBER is read-only.' },
  { title: 'Server-enforced limits', body: 'Rate limits, TLS/security headers, body size, RLS and secrets are deployment-level configuration; TTLs, DPoP, delegation depth and audit export are OWNER-managed in the dashboard.' },
]

const SNIPPETS = [
  {
    title: 'Sign up & get a human token',
    code: `curl -s -X POST http://localhost:8080/api/auth/signup \\
  -H 'Content-Type: application/json' \\
  -d '{"name":"Ada","email":"ada@example.com","password":"correct-horse-42","workspaceName":"Support"}'`,
  },
  {
    title: 'Configure a BYOK LLM key (ADMIN)',
    code: `curl -s -X PUT http://localhost:8080/api/workspaces/$WS/llm \\
  -H "Authorization: Bearer $HUMAN" -H 'Content-Type: application/json' \\
  -d '{"provider":"OPENCODE_GO","model":"glm-5.2","apiKey":"oc_sk_..."}'`,
  },
  {
    title: 'Exchange an agent token & call the gateway',
    code: `TOKEN=$(curl -s -X POST http://localhost:8080/api/v1/tokens \\
  -H 'Content-Type: application/json' \\
  -d "{\\"clientId\\":\\"$CLIENT_ID\\",\\"clientSecret\\":\\"$CLIENT_SECRET\\",\\"intent\\":\\"Check order 1042\\"}" | jq -r .accessToken)

curl -s -X POST http://localhost:8080/gateway/v1/actions \\
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \\
  -d '{"tool":"billing.get_order","arguments":{"orderId":"1042"}}'`,
  },
]

const REFERENCES = [
  { label: 'README — setup, API walkthrough, configuration', path: '/README.md' },
  { label: 'Architecture — pipeline, tokens, approvals, audit', path: '/docs/architecture.md' },
  { label: 'Policy language — rules, precedence, expressions', path: '/docs/policy.md' },
  { label: 'Threat model — trust boundaries & mitigations', path: '/docs/threat-model.md' },
  { label: 'Roadmap — M1–M4 feature inventory', path: '/docs/roadmap.md' },
  { label: 'Design system — tokens, cards, tables', path: '/DESIGN.md' },
]

export default function DocsPage() {
  return (
    <div>
      <PageHeader
        title="Guide & documentation"
        description="Everything you need to go from an empty workspace to a governed agent deployment — and exactly where to go when you need to change something."
        actions={<Badge tone="mint" dot>Built in</Badge>}
      />

      <div className="space-y-4">
        <Panel>
          <div className="card-header">
            <div className="flex items-center gap-2">
              <BookOpen className="h-4 w-4 text-emerald-300" />
              <h2 className="text-sm font-semibold text-white">Start here — 7 steps to a working workspace</h2>
            </div>
            <Link to="/settings" className="text-xs font-medium text-emerald-300 hover:text-emerald-200">Or load demo data</Link>
          </div>
          <div className="table-wrap">
            <table className="data-table">
              <thead>
                <tr><th className="num">Step</th><th>Go to</th><th>What you'll configure</th><th className="actions">Open</th></tr>
              </thead>
              <tbody>
                {SETUP_STEPS.map((s) => (
                  <tr key={s.step}>
                    <td className="num font-mono text-slate-500">{s.step}</td>
                    <td className="font-medium text-white">{s.title}</td>
                    <td className="max-w-2xl leading-relaxed">{s.body}</td>
                    <td className="actions"><Link to={s.to} className="inline-flex items-center gap-1 text-xs font-medium text-emerald-300 hover:text-emerald-200">Open <ArrowUpRight className="h-3.5 w-3.5" /></Link></td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </Panel>

        <div className="grid gap-4 lg:grid-cols-2">
          <Panel>
            <div className="card-header"><h2 className="text-sm font-semibold text-white">Where do I go when…</h2></div>
            <div className="table-wrap">
              <table className="data-table">
                <thead><tr><th>Question</th><th>Go to</th></tr></thead>
                <tbody>
                  {WHERE_TO_GO.map((item) => (
                    <tr key={item.question}>
                      <td className="font-medium text-slate-300">{item.question}</td>
                      <td><Link to={item.to} className="font-medium text-emerald-300 hover:text-emerald-200">{item.action}</Link></td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </Panel>

          <Panel>
            <div className="card-header"><h2 className="text-sm font-semibold text-white">Core concepts</h2></div>
            <div className="card-body space-y-4">
              {CONCEPTS.map((c) => (
                <div key={c.title} className="border-b border-white/[0.07] pb-3 last:border-none last:pb-0">
                  <div className="text-[13px] font-semibold text-white">{c.title}</div>
                  <p className="mt-1 text-[12.5px] leading-relaxed text-slate-400">{c.body}</p>
                </div>
              ))}
            </div>
          </Panel>
        </div>

        <Panel>
          <div className="card-header">
            <div className="flex items-center gap-2">
              <Terminal className="h-4 w-4 text-sky-300" />
              <h2 className="text-sm font-semibold text-white">API quick start</h2>
            </div>
            <span className="text-xs text-slate-500">TypeScript &amp; Python SDKs available</span>
          </div>
          <div className="card-body grid gap-4 lg:grid-cols-3">
            {SNIPPETS.map((s) => (
              <div key={s.title}>
                <div className="mb-1.5 flex items-center justify-between gap-2">
                  <span className="label mb-0">{s.title}</span>
                  <CopyButton text={s.code} size="sm" variant="ghost" />
                </div>
                <pre className="code-block max-h-56 overflow-auto text-[11px]">{s.code}</pre>
              </div>
            ))}
          </div>
        </Panel>

        <Panel>
          <div className="card-header"><h2 className="text-sm font-semibold text-white">Repository reference</h2></div>
          <div className="card-body grid gap-2 sm:grid-cols-2">
            {REFERENCES.map((r) => (
              <a key={r.path} href={`${REPO}${r.path}`} target="_blank" rel="noreferrer"
                className="flex items-center justify-between gap-2 rounded-lg border border-white/[0.07] px-3 py-2 text-[13px] text-slate-300 transition-colors hover:bg-white/[0.03] hover:text-white">
                <span>{r.label}</span><ArrowUpRight className="h-3.5 w-3.5 shrink-0 text-slate-500" />
              </a>
            ))}
          </div>
        </Panel>
      </div>
    </div>
  )
}
