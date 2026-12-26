import { useMemo, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import {
  AlertTriangle,
  Bot,
  GitBranch,
  KeyRound,
  Play,
  Plus,
  Power,
  RefreshCw,
  ShieldCheck,
  Terminal,
} from 'lucide-react'
import { api, client, errorMessage } from '../lib/api'
import { useAuth, useWorkspaceId } from '../lib/auth'
import { relativeTime } from '../lib/format'
import type { Agent, AgentCreated } from '../lib/types'
import {
  Alert,
  Badge,
  Button,
  CopyButton,
  EmptyState,
  JsonBlock,
  Modal,
  PageHeader,
  Panel,
  Skeleton,
  StatusBadge,
} from '../components/ui'

interface RevealedSecret {
  agentName: string
  clientId: string
  clientSecret: string
  reason: 'created' | 'rotated'
}

interface MintedToken {
  accessToken: string
  tokenType: string
  expiresIn: number
  expiresAt: string
  agentId: string
  intentId: string
}

export default function AgentsPage() {
  const ws = useWorkspaceId()
  const { isAdmin } = useAuth()
  const queryClient = useQueryClient()
  const [createOpen, setCreateOpen] = useState(false)
  const [name, setName] = useState('')
  const [description, setDescription] = useState('')
  const [createError, setCreateError] = useState<string | null>(null)
  const [revealed, setRevealed] = useState<RevealedSecret | null>(null)
  const [actionError, setActionError] = useState<string | null>(null)

  const [connectAgentId, setConnectAgentId] = useState<string>('')
  const [intent, setIntent] = useState('')
  const [minted, setMinted] = useState<MintedToken | null>(null)
  const [connectError, setConnectError] = useState<string | null>(null)

  const base = typeof window !== 'undefined' ? window.location.origin : 'http://localhost:8080'

  const agentsQuery = useQuery({
    queryKey: ['agents', ws],
    queryFn: () => api<Agent[]>(`/api/workspaces/${ws}/agents`),
  })
  const agents = useMemo(() => agentsQuery.data ?? [], [agentsQuery.data])
  const connectAgent = agents.find((a) => a.id === connectAgentId) ?? agents[0] ?? null

  const invalidate = () => {
    void queryClient.invalidateQueries({ queryKey: ['agents', ws] })
    void queryClient.invalidateQueries({ queryKey: ['overview', ws] })
    void queryClient.invalidateQueries({ queryKey: ['approvals', ws] })
    void queryClient.invalidateQueries({ queryKey: ['audit', ws] })
  }

  const createMutation = useMutation({
    mutationFn: () =>
      api<AgentCreated>(`/api/workspaces/${ws}/agents`, {
        body: { name: name.trim(), description: description.trim() || undefined },
      }),
    onMutate: () => setCreateError(null),
    onSuccess: (created) => {
      setCreateOpen(false)
      setName('')
      setDescription('')
      setRevealed({
        agentName: created.agent.name,
        clientId: created.agent.clientId,
        clientSecret: created.clientSecret,
        reason: 'created',
      })
      invalidate()
    },
    onError: (err) => setCreateError(errorMessage(err)),
  })

  const rotateMutation = useMutation({
    mutationFn: (agentId: string) =>
      api<AgentCreated>(`/api/workspaces/${ws}/agents/${agentId}/rotate-secret`, { method: 'POST' }),
    onMutate: () => setActionError(null),
    onSuccess: (created) => {
      setRevealed({
        agentName: created.agent.name,
        clientId: created.agent.clientId,
        clientSecret: created.clientSecret,
        reason: 'rotated',
      })
      invalidate()
    },
    onError: (err) => setActionError(errorMessage(err)),
  })

  const toggleMutation = useMutation({
    mutationFn: (args: { agentId: string; enable: boolean }) =>
      api<Agent>(`/api/workspaces/${ws}/agents/${args.agentId}/${args.enable ? 'enable' : 'disable'}`, {
        method: 'POST',
      }),
    onMutate: () => setActionError(null),
    onSuccess: invalidate,
    onError: (err) => setActionError(errorMessage(err)),
  })

  const mintMutation = useMutation({
    mutationFn: (args: { agentId: string; intent: string }) =>
      api<MintedToken>(`/api/workspaces/${ws}/agents/${args.agentId}/token`, { body: { intent: args.intent } }),
    onMutate: () => setConnectError(null),
    onSuccess: (token) => setMinted(token),
    onError: (err) => setConnectError(errorMessage(err)),
  })

  const exchangeSnippet = `# 1) Exchange agent credentials for a short-lived, intent-bound token\ncurl -s -X POST ${base}/api/v1/tokens \\\n  -H 'Content-Type: application/json' \\\n  -d '{"clientId":"${revealed?.clientId ?? '<CLIENT_ID>'}","clientSecret":"<CLIENT_SECRET>","intent":"<HUMAN_INTENT>"}'`

  const gatewaySnippet = `# 2) Call a tool through the gateway (ALLOW = 200, ASK = 202, DENY = 403)\ncurl -s -X POST ${base}/gateway/v1/actions \\\n  -H "Authorization: Bearer ${minted?.accessToken ?? '$AGENT_TOKEN'}" \\\n  -H 'Content-Type: application/json' \\\n  -d '{"tool":"<TOOL_NAME>","arguments":{}}'`

  const mcpSnippet = JSON.stringify(
    {
      mcpServers: {
        auctora: {
          type: 'http',
          url: `${base}/gateway/mcp`,
          headers: { Authorization: `Bearer ${minted?.accessToken ?? '<AGENT_TOKEN>'}` },
        },
      },
    },
    null,
    2,
  )

  return (
    <div>
      <PageHeader
        title="Agents"
        description="Each agent gets its own client id and secret. Agents never hold your SaaS keys — they exchange their credentials for a short-lived token bound to the human's stated intent, then every tool call is brokered by Auctora."
        actions={
          isAdmin ? (
            <Button
              variant="primary"
              onClick={() => {
                setCreateError(null)
                setCreateOpen(true)
              }}
            >
              <Plus className="h-4 w-4" /> New agent
            </Button>
          ) : (
            <Badge tone="zinc">Read-only · admins manage agents</Badge>
          )
        }
      />

      {actionError && (
        <div className="mb-4">
          <Alert tone="rose">{actionError}</Alert>
        </div>
      )}

      {agentsQuery.isLoading && (
        <div className="grid gap-4 lg:grid-cols-2">
          <Skeleton className="h-56" />
          <Skeleton className="h-56" />
        </div>
      )}
      {agentsQuery.error && <Alert tone="rose">{errorMessage(agentsQuery.error)}</Alert>}

      {!agentsQuery.isLoading && agents.length === 0 && (
        <Panel>
          <EmptyState
            icon={<Bot className="h-5 w-5" />}
            title="No agents yet"
            description="Create an agent to get a client id and secret that can request short-lived tokens at /api/v1/tokens."
          />
        </Panel>
      )}

      <div className="grid gap-4 xl:grid-cols-2">
        {agents.map((agent) => {
          const rotating = rotateMutation.isPending && rotateMutation.variables === agent.id
          const toggling = toggleMutation.isPending && toggleMutation.variables?.agentId === agent.id
          return (
            <Panel key={agent.id} className="p-5">
              <div className="flex items-start gap-3">
                <div
                  className={`flex h-10 w-10 shrink-0 items-center justify-center rounded-xl ring-1 ring-inset ${
                    agent.status === 'ACTIVE'
                      ? 'bg-emerald-400/[0.08] text-emerald-300 ring-emerald-400/20'
                      : 'bg-white/[0.03] text-slate-500 ring-white/10'
                  }`}
                >
                  <Bot className="h-5 w-5" strokeWidth={1.9} />
                </div>
                <div className="min-w-0 flex-1">
                  <div className="flex flex-wrap items-center gap-2">
                    <h3 className="text-[15px] font-semibold text-white">{agent.name}</h3>
                    <StatusBadge status={agent.status} />
                  </div>
                  <p className="mt-1 text-[13px] leading-relaxed text-slate-400">
                    {agent.description || 'No description.'}
                  </p>
                </div>
              </div>

              <div className="mt-4 space-y-2 rounded-xl border border-white/[0.06] bg-black/20 p-3">
                <div className="flex items-center gap-2">
                  <span className="w-24 shrink-0 text-[11px] font-semibold uppercase tracking-[0.08em] text-slate-500">
                    Client ID
                  </span>
                  <code className="min-w-0 flex-1 truncate font-mono text-[12px] text-slate-200">{agent.clientId}</code>
                  <CopyButton text={agent.clientId} variant="ghost" size="sm" />
                </div>
                <div className="flex items-center gap-2">
                  <span className="w-24 shrink-0 text-[11px] font-semibold uppercase tracking-[0.08em] text-slate-500">
                    Secret
                  </span>
                  <code className="min-w-0 flex-1 truncate font-mono text-[12px] text-slate-400">
                    {agent.secretPrefix}
                    ••••••••••••••••
                  </code>
                  <Badge tone="zinc">hash only</Badge>
                </div>
                <div className="flex items-center gap-2">
                  <span className="w-24 shrink-0 text-[11px] font-semibold uppercase tracking-[0.08em] text-slate-500">
                    Created
                  </span>
                  <span className="text-[12px] text-slate-400">{relativeTime(agent.createdAt)}</span>
                </div>
              </div>

              {isAdmin && (
                <div className="mt-4 flex flex-wrap items-center gap-2">
                  <Button
                    size="sm"
                    variant="secondary"
                    loading={rotating}
                    disabled={rotateMutation.isPending || toggleMutation.isPending}
                    onClick={() => rotateMutation.mutate(agent.id)}
                  >
                    <KeyRound className="h-3.5 w-3.5" /> Rotate secret
                  </Button>
                  {agent.status === 'ACTIVE' ? (
                    <Button
                      size="sm"
                      variant="danger"
                      loading={toggling}
                      disabled={rotateMutation.isPending || toggleMutation.isPending}
                      onClick={() => toggleMutation.mutate({ agentId: agent.id, enable: false })}
                    >
                      <Power className="h-3.5 w-3.5" /> Disable
                    </Button>
                  ) : (
                    <Button
                      size="sm"
                      variant="success"
                      loading={toggling}
                      disabled={rotateMutation.isPending || toggleMutation.isPending}
                      onClick={() => toggleMutation.mutate({ agentId: agent.id, enable: true })}
                    >
                      <Power className="h-3.5 w-3.5" /> Enable
                    </Button>
                  )}
                  <span className="text-[11.5px] text-slate-500">
                    Disabling revokes every token this agent holds and cancels its pending approvals.
                  </span>
                </div>
              )}
            </Panel>
          )
        })}
      </div>

      {/* Connect panel */}
      {agents.length > 0 && (
        <Panel className="mt-6 p-5">
          <div className="mb-1 flex items-center gap-2">
            <Terminal className="h-4 w-4 text-emerald-300" />
            <h2 className="text-sm font-semibold text-white">Connect an agent</h2>
          </div>
          <p className="mb-4 max-w-3xl text-[13px] leading-relaxed text-slate-400">
            External agents use the REST gateway or the MCP endpoint with an agent token minted at{' '}
            <code className="font-mono text-[12px] text-slate-300">POST /api/v1/tokens</code>. For a quick manual test,
            mint a token here bound to a human intent — it expires in 15 minutes by default.
          </p>

          {agents.some((a) => a.status === 'ACTIVE') ? (
            <div className="flex flex-col gap-3 lg:flex-row lg:items-end">
              <div className="lg:w-56">
                <label className="label" htmlFor="connect-agent">
                  Agent
                </label>
                <select
                  id="connect-agent"
                  className="input"
                  value={connectAgent?.id ?? ''}
                  onChange={(e) => setConnectAgentId(e.target.value)}
                >
                  {agents.map((a) => (
                    <option key={a.id} value={a.id} disabled={a.status !== 'ACTIVE'}>
                      {a.name}
                      {a.status !== 'ACTIVE' ? ' (disabled)' : ''}
                    </option>
                  ))}
                </select>
              </div>
              <div className="min-w-0 flex-1">
                <label className="label" htmlFor="connect-intent">
                  Intent text (what the human asked for)
                </label>
                <input
                  id="connect-intent"
                  className="input"
                  value={intent}
                  onChange={(e) => setIntent(e.target.value)}
                  maxLength={500}
                />
              </div>
              <Button
                variant="primary"
                loading={mintMutation.isPending}
                disabled={!connectAgent || connectAgent.status !== 'ACTIVE' || !isAdmin}
                onClick={() => {
                  if (connectAgent) mintMutation.mutate({ agentId: connectAgent.id, intent })
                }}
              >
                <Play className="h-4 w-4" /> Mint test token
              </Button>
            </div>
          ) : (
            <Alert tone="amber">All agents are disabled. Enable one to mint a test token.</Alert>
          )}

          {connectError && (
            <div className="mt-3">
              <Alert tone="rose">{connectError}</Alert>
            </div>
          )}

          {minted && (
            <div className="mt-4 space-y-4">
              <div className="rounded-xl border border-emerald-400/20 bg-emerald-400/[0.05] p-3.5">
                <div className="flex flex-wrap items-center gap-2">
                  <ShieldCheck className="h-4 w-4 text-emerald-300" />
                  <span className="text-[13px] font-medium text-emerald-100">Short-lived agent token minted</span>
                  <Badge tone="mint">expires in {Math.max(0, Math.round((new Date(minted.expiresAt).getTime() - Date.now()) / 60000))} min</Badge>
                  <span className="text-[11.5px] text-slate-400">intent id {minted.intentId}</span>
                </div>
                <div className="mt-2.5 flex items-center gap-2 rounded-lg bg-black/30 px-3 py-2 ring-1 ring-inset ring-white/[0.06]">
                  <code className="min-w-0 flex-1 break-all font-mono text-[11.5px] leading-relaxed text-slate-300">
                    {minted.accessToken}
                  </code>
                  <CopyButton text={minted.accessToken} label="Copy" size="sm" variant="secondary" />
                </div>
                <p className="mt-2 text-[11.5px] leading-relaxed text-slate-500">
                  The token is scoped to this workspace, this agent and this intent. It cannot be used to change policy,
                  approve its own requests, or read credentials.
                </p>
              </div>

              <div className="grid gap-4 lg:grid-cols-2">
                <div>
                  <div className="mb-1.5 flex items-center justify-between">
                    <span className="label mb-0">REST gateway call (with your minted token)</span>
                    <CopyButton text={gatewaySnippet} label="Copy" size="sm" variant="ghost" />
                  </div>
                  <JsonBlock value={gatewaySnippet} maxHeight="max-h-56" className="whitespace-pre-wrap break-words" />
                </div>
                <div>
                  <div className="mb-1.5 flex items-center justify-between">
                    <span className="label mb-0">MCP client config</span>
                    <CopyButton text={mcpSnippet} label="Copy" size="sm" variant="ghost" />
                  </div>
                  <JsonBlock value={mcpSnippet} maxHeight="max-h-56" />
                </div>
              </div>
              <p className="text-[12px] leading-relaxed text-slate-500">
                MCP clients call <code className="font-mono text-slate-400">POST /gateway/mcp</code> (Streamable HTTP,
                JSON responses) with the same bearer token. <code className="font-mono text-slate-400">tools/call</code>{' '}
                responses mirror the gateway: <code className="font-mono text-slate-400">ALLOW</code> returns the result,{' '}
                <code className="font-mono text-slate-400">ASK</code> returns an approval id, and{' '}
                <code className="font-mono text-slate-400">DENY</code> returns a tool error with the reason.
              </p>
            </div>
          )}
        </Panel>
      )}

      <DelegationPanel ws={ws} agents={agents} isAdmin={isAdmin} />

      {/* Create modal */}
      <Modal
        open={createOpen}
        onClose={() => setCreateOpen(false)}
        title="Create an agent"
        subtitle="Agents authenticate with a client id and secret. The secret is shown once — store it safely."
      >
        <form
          onSubmit={(e) => {
            e.preventDefault()
            if (!name.trim()) return
            createMutation.mutate()
          }}
          className="space-y-4"
        >
          <div>
            <label className="label" htmlFor="agent-name">
              Name
            </label>
            <input
              id="agent-name"
              className="input"
              placeholder="e.g. Support Triage Agent"
              value={name}
              onChange={(e) => setName(e.target.value)}
              autoFocus
              maxLength={80}
            />
          </div>
          <div>
            <label className="label" htmlFor="agent-desc">
              Description (optional)
            </label>
            <textarea
              id="agent-desc"
              className="input min-h-20"
              placeholder="What is this agent responsible for?"
              value={description}
              onChange={(e) => setDescription(e.target.value)}
              maxLength={300}
            />
          </div>
          {createError && <Alert tone="rose">{createError}</Alert>}
          <div className="flex justify-end gap-2">
            <Button type="button" variant="ghost" onClick={() => setCreateOpen(false)}>
              Cancel
            </Button>
            <Button type="submit" variant="primary" loading={createMutation.isPending} disabled={!name.trim()}>
              Create agent
            </Button>
          </div>
        </form>
      </Modal>

      {/* One-time secret modal */}
      <Modal
        open={Boolean(revealed)}
        onClose={() => setRevealed(null)}
        title={revealed?.reason === 'created' ? 'Agent created' : 'Secret rotated'}
        subtitle="Copy the client secret now. Auctora stores only a hash — you will not be able to see it again."
        wide
      >
        {revealed && (
          <div className="space-y-4">
            <Alert tone="amber">
              <div className="flex items-start gap-2">
                <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0" />
                <span>
                  Existing {revealed.reason === 'rotated' ? 'tokens and pending approvals for this agent were revoked. ' : ''}
                  If you lose this secret you must rotate it to get a new one.
                </span>
              </div>
            </Alert>
            <div>
              <div className="label">Agent</div>
              <div className="text-sm font-medium text-white">{revealed.agentName}</div>
            </div>
            <div>
              <div className="mb-1.5 flex items-center justify-between">
                <span className="label mb-0">Client ID</span>
                <CopyButton text={revealed.clientId} label="Copy" size="sm" variant="ghost" />
              </div>
              <JsonBlock value={revealed.clientId} maxHeight="" className="whitespace-pre-wrap break-all" />
            </div>
            <div>
              <div className="mb-1.5 flex items-center justify-between">
                <span className="label mb-0">Client secret (shown once)</span>
                <CopyButton text={revealed.clientSecret} label="Copy secret" size="sm" variant="primary" />
              </div>
              <JsonBlock
                value={revealed.clientSecret}
                maxHeight=""
                className="whitespace-pre-wrap break-all border-amber-400/25 text-amber-100"
              />
            </div>
            <div>
              <div className="mb-1.5 flex items-center justify-between">
                <span className="label mb-0">Exchange for a token</span>
                <CopyButton text={exchangeSnippet} label="Copy" size="sm" variant="ghost" />
              </div>
              <JsonBlock value={exchangeSnippet} maxHeight="" className="whitespace-pre-wrap break-words" />
            </div>
            <div className="flex justify-end">
              <Button variant="primary" onClick={() => setRevealed(null)}>
                I&apos;ve stored the secret
              </Button>
            </div>
          </div>
        )}
      </Modal>

      {rotateMutation.isPending && revealed == null ? (
        <div className="pointer-events-none fixed inset-x-0 top-3 z-50 flex justify-center">
          <div className="flex items-center gap-2 rounded-full border border-white/10 bg-[#11151e] px-3.5 py-1.5 text-xs text-slate-300 shadow-xl">
            <RefreshCw className="h-3.5 w-3.5 animate-spin text-emerald-300" /> Rotating secret…
          </div>
        </div>
      ) : null}
    </div>
  )
}

interface DelegatedTokenView {
  jti: string
  parentJti: string
  depth: number
  expiresAt: string
  accessToken: string
}

function DelegationPanel({ ws, agents, isAdmin }: {
  ws: string
  agents: Agent[]
  isAdmin: boolean
}) {
  const queryClient = useQueryClient()
  const [parentId, setParentId] = useState('')
  const [childId, setChildId] = useState('')
  const [intent, setIntent] = useState('')
  const [error, setError] = useState<string | null>(null)
  const [delegated, setDelegated] = useState<DelegatedTokenView | null>(null)
  const [parentToken, setParentToken] = useState<string>('')
  const [revoked, setRevoked] = useState<string | null>(null)

  const parent = agents.find((a) => a.id === parentId) ?? agents[0] ?? null
  const child = agents.find((a) => a.id === childId) ?? agents.find((a) => a.id !== parent?.id) ?? null
  const active = agents.filter((a) => a.status === 'ACTIVE')

  const delegate = useMutation({
    mutationFn: async () => {
      if (!parent || !child || parent.id === child.id) {
        throw new Error('Choose two distinct active agents (a parent and a child).')
      }
      const minted = await api<{ accessToken: string }>(`/api/workspaces/${ws}/agents/${parent.id}/token`, {
        body: { intent: intent.trim() || 'Delegate a scoped task' },
      })
      const result = await client().withAgentToken(minted.accessToken)
        .delegate({ childAgentId: child.id, intent: intent.trim() || 'Delegate a scoped task' })
      return { result, parentToken: minted.accessToken }
    },
    onMutate: () => { setError(null); setRevoked(null); setDelegated(null) },
    onSuccess: ({ result, parentToken }) => {
      setDelegated(result)
      setParentToken(parentToken)
      void queryClient.invalidateQueries({ queryKey: ['audit', ws] })
    },
    onError: (err) => setError(errorMessage(err)),
  })

  const revoke = useMutation({
    mutationFn: () =>
      client().withAgentToken(parentToken).request<{ revoked: number }>(
        'POST', '/gateway/v1/tokens/revoke', { body: { jti: delegated?.jti } },
      ),
    onMutate: () => setError(null),
    onSuccess: (out) => {
      setRevoked(`Revoked ${out.revoked} token(s) in the subtree.`)
      setDelegated(null)
      void queryClient.invalidateQueries({ queryKey: ['audit', ws] })
    },
    onError: (err) => setError(errorMessage(err)),
  })

  return (
    <Panel className="mt-4 p-5">
      <div className="mb-1 flex items-center gap-2">
        <GitBranch className="h-4 w-4 text-violet-300" />
        <h2 className="text-sm font-semibold text-white">Sub-agent delegation</h2>
      </div>
      <p className="mb-4 max-w-3xl text-[12.5px] leading-relaxed text-slate-400">
        Mint a scoped child token for another active agent in this workspace. The child inherits the token family
        and stated intent, cannot outlive the parent, and can be cascade-revoked through the gateway.
      </p>
      {active.length < 2 ? (
        <Alert tone="zinc">Create at least two active agents to delegate between them.</Alert>
      ) : (
        <form className="space-y-3" onSubmit={(e) => { e.preventDefault(); delegate.mutate() }}>
          <div className="grid gap-3 sm:grid-cols-3">
            <div>
              <label className="label" htmlFor="delegate-parent">Parent agent</label>
              <select id="delegate-parent" className="input" value={parent?.id ?? ''}
                disabled={!isAdmin || delegate.isPending} onChange={(e) => setParentId(e.target.value)}>
                {active.map((a) => <option key={a.id} value={a.id}>{a.name}</option>)}
              </select>
            </div>
            <div>
              <label className="label" htmlFor="delegate-child">Child agent</label>
              <select id="delegate-child" className="input" value={child?.id ?? ''}
                disabled={!isAdmin || delegate.isPending} onChange={(e) => setChildId(e.target.value)}>
                {active.map((a) => <option key={a.id} value={a.id}>{a.name}</option>)}
              </select>
            </div>
            <div>
              <label className="label" htmlFor="delegate-intent">Stated intent</label>
              <input id="delegate-intent" className="input" placeholder="Check order 1042 status"
                value={intent} disabled={!isAdmin || delegate.isPending} onChange={(e) => setIntent(e.target.value)} />
            </div>
          </div>
          <div className="flex justify-end">
            <Button type="submit" variant="secondary" size="sm" loading={delegate.isPending}
              disabled={!isAdmin || !parent || !child || parent.id === child.id}>
              <GitBranch className="h-3.5 w-3.5" /> Delegate scoped token
            </Button>
          </div>
        </form>
      )}
      {error && <div className="mt-3"><Alert tone="rose">{error}</Alert></div>}
      {revoked && <div className="mt-3"><Alert tone="mint">{revoked}</Alert></div>}
      {delegated && (
        <div className="mt-4 rounded-xl border border-white/[0.07] bg-white/[0.02] p-3.5 text-[12px]">
          <div className="mb-2 flex flex-wrap items-center gap-2">
            <Badge tone="violet">depth {delegated.depth}</Badge>
            <span className="text-slate-400">expires {relativeTime(delegated.expiresAt)}</span>
            <div className="ml-auto flex items-center gap-2">
              <CopyButton text={delegated.accessToken} label="Copy token" size="sm" />
              <Button size="sm" variant="danger" loading={revoke.isPending}
                onClick={() => revoke.mutate()}>Revoke subtree</Button>
            </div>
          </div>
          <div className="space-y-1 font-mono text-[11px] text-slate-400">
            <div className="break-all">jti: {delegated.jti}</div>
            <div className="break-all">parent: {delegated.parentJti}</div>
          </div>
        </div>
      )}
    </Panel>
  )
}
