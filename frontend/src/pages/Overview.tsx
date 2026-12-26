import { Link } from 'react-router-dom'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import {
  Activity,
  ArrowUpRight,
  Bot,
  CheckCircle2,
  FlaskConical,
  Inbox,
  KeyRound,
  RefreshCw,
  Trash2,
  ScrollText,
  ShieldAlert,
  ShieldCheck,
  Sparkles,
  SlidersHorizontal,
  Wrench,
  XCircle,
} from 'lucide-react'
import { api, errorMessage } from '../lib/api'
import { useAuth, useWorkspaceId } from '../lib/auth'
import { eventMeta, summarizeEvent } from '../lib/events'
import { money, relativeTime } from '../lib/format'
import type { Overview, VerifyResult } from '../lib/types'
import { Alert, Badge, Button, DecisionBadge, PageHeader, Panel, Skeleton, StatusBadge } from '../components/ui'

const pipeline = [
  { label: 'Agent token', hint: 'short-lived, intent-bound' },
  { label: 'Deterministic policy', hint: 'allow · ask · deny' },
  { label: 'Daily limits', hint: 'actions & spend' },
  { label: 'Intent Guard', hint: 'align or escalate' },
  { label: 'Approval', hint: 'human, single-use' },
  { label: 'Credential broker', hint: 'injected server-side' },
  { label: 'Audit chain', hint: 'hash-linked' },
]

export default function OverviewPage() {
  const ws = useWorkspaceId()
  const { workspace, isAdmin } = useAuth()
  const queryClient = useQueryClient()

  const { data, isLoading, error } = useQuery({
    queryKey: ['overview', ws],
    queryFn: () => api<Overview>(`/api/workspaces/${ws}/overview`),
    refetchInterval: 10_000,
  })

  const verify = useMutation({
    mutationFn: () => api<VerifyResult>(`/api/workspaces/${ws}/audit/verify`, { method: 'POST' }),
  })

  const demoStatus = useQuery({
    queryKey: ['demo', ws],
    queryFn: () => api<{ demoDataPresent: boolean; seededCredentialPresent: boolean }>(`/api/workspaces/${ws}/demo`),
  })

  const invalidateDemo = () => {
    void queryClient.invalidateQueries({ queryKey: ['demo', ws] })
    void queryClient.invalidateQueries({ queryKey: ['overview', ws] })
    void queryClient.invalidateQueries({ queryKey: ['audit', ws] })
    void queryClient.invalidateQueries({ queryKey: ['credentials', ws] })
    void queryClient.invalidateQueries({ queryKey: ['tools', ws] })
  }

  const resetDemo = useMutation({
    mutationFn: () => api<{ ok: boolean; message: string }>(`/api/workspaces/${ws}/demo/reset`, { method: 'POST' }),
    onSuccess: invalidateDemo,
  })
  const deleteDemo = useMutation({
    mutationFn: () => api<{ ok: boolean; message: string }>(`/api/workspaces/${ws}/demo`, { method: 'DELETE' }),
    onSuccess: invalidateDemo,
  })

  if (isLoading) {
    return (
      <div>
        <Skeleton className="mb-6 h-9 w-56" />
        <div className="mb-6 grid gap-4 sm:grid-cols-2 xl:grid-cols-4">
          {[0, 1, 2, 3].map((i) => (
            <Skeleton key={i} className="h-28" />
          ))}
        </div>
        <div className="grid gap-4 lg:grid-cols-3">
          <Skeleton className="h-80 lg:col-span-2" />
          <Skeleton className="h-80" />
        </div>
      </div>
    )
  }

  if (error || !data) {
    return <Alert tone="rose">{error ? errorMessage(error) : 'Could not load the overview.'}</Alert>
  }

  const actionLimit = data.policy.maxActionsPerDay ?? 0
  const spendLimit = data.policy.maxDailyAmount ?? 0
  const actionsUsed = Number(data.usage?.actionCount ?? 0)
  const spendUsed = Number(data.usage?.amountSum ?? 0)
  const actionsPct = actionLimit > 0 ? Math.min(100, (actionsUsed / actionLimit) * 100) : 0
  const spendPct = spendLimit > 0 ? Math.min(100, (spendUsed / spendLimit) * 100) : 0

  const stats = [
    {
      label: 'Active agents',
      value: `${data.agentsActive}`,
      sub: data.agentsTotal > data.agentsActive ? `${data.agentsTotal - data.agentsActive} disabled` : 'all healthy',
      icon: Bot,
      tint: 'text-sky-300 bg-sky-400/10 ring-sky-400/20',
      to: '/agents',
    },
    {
      label: 'Pending approvals',
      value: `${data.pendingApprovals}`,
      sub: data.pendingApprovals > 0 ? 'waiting for a human decision' : 'nothing waiting on you',
      icon: Inbox,
      tint:
        data.pendingApprovals > 0
          ? 'text-amber-300 bg-amber-400/10 ring-amber-400/25'
          : 'text-slate-300 bg-white/[0.05] ring-white/10',
      to: '/approvals',
    },
    {
      label: 'Actions today',
      value: `${actionsUsed}`,
      sub: `${money(spendUsed)} of ${money(spendLimit)} daily spend`,
      icon: Activity,
      tint: 'text-emerald-300 bg-emerald-400/10 ring-emerald-400/20',
      to: '/audit',
    },
    {
      label: 'Audit events',
      value: `${data.auditEvents}`,
      sub: 'hash-chained records',
      icon: ScrollText,
      tint: 'text-violet-300 bg-violet-400/10 ring-violet-400/20',
      to: '/audit',
    },
  ]

  return (
    <div>
      <PageHeader
        title="Overview"
        description={
          <>
            Delegated authority for <span className="font-medium text-slate-200">{workspace?.name}</span>. Every tool
            call your agents make passes through policy, limits, the Intent Guard and the audit chain.
          </>
        }
        actions={
          <>
            <Button variant="secondary" loading={verify.isPending} onClick={() => verify.mutate()}>
              <ShieldCheck className="h-4 w-4" /> Verify audit chain
            </Button>
            <Link
              to="/playground"
              className="inline-flex h-9.5 items-center gap-2 rounded-lg bg-emerald-400 px-4 text-sm font-semibold text-emerald-950 shadow-[0_8px_24px_-12px_rgba(52,211,153,0.9)] transition-colors hover:bg-emerald-300"
            >
              <FlaskConical className="h-4 w-4" /> Open Playground
            </Link>
          </>
        }
      />

      {verify.data && (
        <div className="mb-5">
          <Alert tone={verify.data.valid ? 'mint' : 'rose'}>
            <div className="flex items-start gap-2.5">
              {verify.data.valid ? (
                <CheckCircle2 className="mt-0.5 h-4 w-4 shrink-0" />
              ) : (
                <XCircle className="mt-0.5 h-4 w-4 shrink-0" />
              )}
              <div>
                <div className="font-medium">
                  {verify.data.valid ? 'Audit chain intact' : 'Audit chain verification failed'}
                </div>
                <div className="mt-0.5 text-[12.5px] opacity-80">
                  {verify.data.message} · {verify.data.count} events
                  {verify.data.headHash ? ` · head ${verify.data.headHash.slice(0, 16)}…` : ''}
                  {verify.data.firstInvalidSeq != null ? ` · first invalid seq ${verify.data.firstInvalidSeq}` : ''}
                </div>
              </div>
            </div>
          </Alert>
        </div>
      )}
      {verify.error && (
        <div className="mb-5">
          <Alert tone="rose">{errorMessage(verify.error)}</Alert>
        </div>
      )}

      <div className="mb-6 grid gap-4 sm:grid-cols-2 xl:grid-cols-4">
        {stats.map((s) => (
          <Link key={s.label} to={s.to} className="panel group block p-4.5 transition-colors hover:border-white/20">
            <div className="flex items-start justify-between">
              <div className={`flex h-9 w-9 items-center justify-center rounded-xl ring-1 ring-inset ${s.tint}`}>
                <s.icon className="h-4.5 w-4.5" strokeWidth={1.9} />
              </div>
              <ArrowUpRight className="h-4 w-4 text-slate-500 transition-colors group-hover:text-slate-300" />
            </div>
            <div className="mt-4 text-[28px] font-semibold leading-none tracking-tight text-white">{s.value}</div>
            <div className="mt-1.5 text-[13px] font-medium text-slate-300">{s.label}</div>
            <div className="mt-0.5 text-xs text-slate-500">{s.sub}</div>
          </Link>
        ))}
      </div>

      <div className="grid gap-4 lg:grid-cols-3">
        {/* Recent activity */}
        <Panel className="lg:col-span-2">
          <div className="flex items-center justify-between border-b border-white/[0.07] px-5 py-4">
            <div>
              <h2 className="text-sm font-semibold text-white">Recent activity</h2>
              <p className="mt-0.5 text-xs text-slate-500">Latest entries in the workspace audit chain</p>
            </div>
            <Link to="/audit" className="inline-flex items-center gap-1 text-xs font-medium text-emerald-300 hover:text-emerald-200">
              Full audit log <ArrowUpRight className="h-3.5 w-3.5" />
            </Link>
          </div>
          {data.recentEvents.length === 0 ? (
            <div className="px-5 py-12 text-center text-sm text-slate-500">No audit events yet.</div>
          ) : (
            <ul className="divide-y divide-white/[0.055]">
              {data.recentEvents.map((e) => {
                const meta = eventMeta(e.type)
                const summary = summarizeEvent(e.payload)
                return (
                  <li key={e.id} className="flex items-center gap-3 px-5 py-3">
                    <span className="w-10 shrink-0 font-mono text-[11px] text-slate-500">#{e.seq}</span>
                    <Badge tone={meta.tone} className="w-[164px] shrink-0 justify-center">
                      {meta.label}
                    </Badge>
                    <span className="min-w-0 flex-1 truncate text-[13px] text-slate-300">{summary || '—'}</span>
                    <span className="shrink-0 text-xs text-slate-500" title={new Date(e.occurredAt).toLocaleString()}>
                      {relativeTime(e.occurredAt)}
                    </span>
                  </li>
                )
              })}
            </ul>
          )}
        </Panel>

        {/* Right column */}
        <div className="space-y-4">
          <Panel className="p-5">
            <div className="mb-4 flex items-start justify-between gap-3">
              <div>
                <div className="flex items-center gap-2 text-sm font-semibold text-white">
                  <SlidersHorizontal className="h-4 w-4 text-violet-300" /> Active policy
                </div>
                <p className="mt-1 text-xs text-slate-500">
                  {data.policy.name ?? 'No policy'}
                  {data.policy.version ? ` · version ${data.policy.version}` : ''}
                </p>
              </div>
              <Link to="/policy" className="text-xs font-medium text-emerald-300 hover:text-emerald-200">
                Edit
              </Link>
            </div>

            <div className="space-y-3">
              <div className="flex items-center justify-between rounded-xl border border-white/[0.06] bg-white/[0.02] px-3 py-2.5">
                <span className="flex items-center gap-2 text-[13px] text-slate-300">
                  <Sparkles className="h-3.5 w-3.5 text-violet-300" /> Intent Guard
                </span>
                {data.policy.requireIntentCheck ? (
                  <Badge tone="mint">On · write tools</Badge>
                ) : (
                  <Badge tone="zinc">Off</Badge>
                )}
              </div>

              <div>
                <div className="mb-1.5 flex items-center justify-between text-xs">
                  <span className="text-slate-400">Actions today</span>
                  <span className="font-mono text-slate-300">
                    {actionsUsed} / {actionLimit}
                  </span>
                </div>
                <div className="h-1.5 overflow-hidden rounded-full bg-white/[0.06]">
                  <div
                    className={`h-full rounded-full ${actionsPct > 85 ? 'bg-rose-400' : 'bg-emerald-400'}`}
                    style={{ width: `${actionsPct}%` }}
                  />
                </div>
              </div>
              <div>
                <div className="mb-1.5 flex items-center justify-between text-xs">
                  <span className="text-slate-400">Spend today</span>
                  <span className="font-mono text-slate-300">
                    {money(spendUsed)} / {money(spendLimit)}
                  </span>
                </div>
                <div className="h-1.5 overflow-hidden rounded-full bg-white/[0.06]">
                  <div
                    className={`h-full rounded-full ${spendPct > 85 ? 'bg-rose-400' : 'bg-sky-400'}`}
                    style={{ width: `${spendPct}%` }}
                  />
                </div>
              </div>
            </div>
          </Panel>

          <Panel className="p-5">
            <div className="flex items-center justify-between">
              <div className="flex items-center gap-2 text-sm font-semibold text-white">
                <Sparkles className="h-4 w-4 text-emerald-300" /> Live LLM
              </div>
              {data.llmConfigured ? <Badge tone="mint">Configured</Badge> : <Badge tone="amber">Scripted only</Badge>}
            </div>
            <p className="mt-2 text-[13px] leading-relaxed text-slate-400">
              {data.llmConfigured
                ? 'Your BYOK key is stored encrypted. The Playground can run live tool-calling conversations in addition to the scripted scenarios.'
                : 'Add your own LLM API key in Settings to chat with a live model. Scripted scenarios run the real gateway pipeline with no key.'}
            </p>
            <Link
              to="/settings"
              className="mt-3 inline-flex items-center gap-1 text-xs font-medium text-emerald-300 hover:text-emerald-200"
            >
              {data.llmConfigured ? 'Manage LLM settings' : 'Add an LLM key'} <ArrowUpRight className="h-3.5 w-3.5" />
            </Link>
          </Panel>

          <Panel className="p-5">
            <div className="flex items-center gap-2 text-sm font-semibold text-white">
              <KeyRound className="h-4 w-4 text-sky-300" /> Demo data
            </div>
            <p className="mt-2 text-[13px] leading-relaxed text-slate-400">
              Sample SaaS records and the seeded demo credential live in PostgreSQL for this workspace.
              Delete them to start clean, or reset to restore their initial state.
            </p>
            <div className="mt-3 flex flex-wrap items-center gap-3">
              {demoStatus.data && (
                <Badge tone={demoStatus.data.demoDataPresent ? 'mint' : 'zinc'}>
                  {demoStatus.data.demoDataPresent ? 'Demo data present' : 'Demo data deleted'}
                </Badge>
              )}
              {isAdmin && (
                <Button size="sm" variant="secondary" loading={resetDemo.isPending} onClick={() => resetDemo.mutate()}>
                  <RefreshCw className="h-3.5 w-3.5" /> Reset demo data
                </Button>
              )}
              {isAdmin && demoStatus.data?.demoDataPresent && (
                <Button size="sm" variant="danger" loading={deleteDemo.isPending} onClick={() => deleteDemo.mutate()}>
                  <Trash2 className="h-3.5 w-3.5" /> Delete demo data
                </Button>
              )}
              {resetDemo.isSuccess && <span className="text-xs text-emerald-300">Reset complete</span>}
              {deleteDemo.isSuccess && <span className="text-xs text-emerald-300">Demo data deleted</span>}
              {(resetDemo.error || deleteDemo.error) && (
                <span className="text-xs text-rose-300">{errorMessage(resetDemo.error || deleteDemo.error)}</span>
              )}
            </div>
          </Panel>
        </div>
      </div>

      {/* Pipeline strip */}
      <Panel className="mt-4 p-5">
        <div className="mb-4 flex flex-wrap items-center justify-between gap-2">
          <div>
            <h2 className="flex items-center gap-2 text-sm font-semibold text-white">
              <ShieldAlert className="h-4 w-4 text-emerald-300" /> What happens on every tool call
            </h2>
            <p className="mt-1 text-xs text-slate-500">
              Deterministic checks come first. Fail closed: anything a rule doesn't allow is denied by default.
            </p>
          </div>
          <div className="flex items-center gap-2 text-[11px] text-slate-500">
            <Wrench className="h-3.5 w-3.5" /> {data?.toolsEnabled ?? 0} {data?.toolsEnabled === 1 ? 'tool' : 'tools'} enabled
            <span className="mx-1 text-slate-700">·</span>
            <DecisionBadge decision="ALLOW" /> <DecisionBadge decision="ASK" /> <DecisionBadge decision="DENY" />
            <StatusBadge status="EXECUTED" />
          </div>
        </div>
        <div className="flex flex-wrap items-stretch gap-2">
          {pipeline.map((step, i) => (
            <div key={step.label} className="flex min-w-0 flex-1 items-center gap-2">
              <div className="min-w-0 flex-1 rounded-xl border border-white/[0.07] bg-white/[0.025] px-3 py-2.5">
                <div className="flex items-center gap-1.5 text-[12.5px] font-medium text-slate-200">
                  <span className="font-mono text-[10px] text-emerald-300/80">{String(i + 1).padStart(2, '0')}</span>
                  <span className="truncate">{step.label}</span>
                </div>
                <div className="mt-0.5 truncate text-[11px] text-slate-500">{step.hint}</div>
              </div>
            </div>
          ))}
        </div>
      </Panel>
    </div>
  )
}
