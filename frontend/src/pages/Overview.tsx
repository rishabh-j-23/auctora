import { useState } from 'react'
import { Link, useNavigate } from 'react-router-dom'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import {
  Activity,
  CheckCircle2,
  FlaskConical,
  KeyRound,
  RefreshCw,
  ShieldCheck,
  Trash2,
  XCircle,
} from 'lucide-react'
import { api, errorMessage } from '../lib/api'
import { useAuth, useWorkspaceId } from '../lib/auth'
import { relativeTime } from '../lib/format'
import { eventMeta, summarizeEvent } from '../lib/events'
import type { AuditEvent, VerifyResult } from '../lib/types'
import { Alert, Badge, Button, PageHeader, Panel, Skeleton } from '../components/ui'

interface OverviewData {
  agentsActive: number
  agentsTotal: number
  pendingApprovals: number
  toolsEnabled: number
  auditEvents: number
  llmConfigured: boolean
  policy: {
    name: string | null
    version: number | null
    requireIntentCheck: boolean
    maxActionsPerDay: number
    maxDailyAmount: number
  }
  usage: { actionCount: number; amountSum: number } | null
  recentEvents: AuditEvent[]
}

function money(n: number) {
  return `$${n.toFixed(2)}`
}

export default function OverviewPage() {
  const ws = useWorkspaceId()
  const navigate = useNavigate()
  const { workspace, isAdmin } = useAuth()
  const queryClient = useQueryClient()
  const [actionMessage, setActionMessage] = useState<string | null>(null)

  const query = useQuery({
    queryKey: ['overview', ws],
    queryFn: () => api<OverviewData>(`/api/workspaces/${ws}/overview`),
    refetchInterval: 10_000,
  })
  const verify = useMutation({
    mutationFn: () => api<VerifyResult>(`/api/workspaces/${ws}/audit/verify`, { method: 'POST' }),
  })
  const demoStatus = useQuery({
    queryKey: ['demo', ws],
    queryFn: () => api<{ demoDataPresent: boolean; seededCredentialPresent: boolean }>(`/api/workspaces/${ws}/demo`),
  })
  const invalidate = () => {
    void queryClient.invalidateQueries({ queryKey: ['demo', ws] })
    void queryClient.invalidateQueries({ queryKey: ['overview', ws] })
    void queryClient.invalidateQueries({ queryKey: ['audit', ws] })
    void queryClient.invalidateQueries({ queryKey: ['credentials', ws] })
    void queryClient.invalidateQueries({ queryKey: ['tools', ws] })
  }
  const resetDemo = useMutation({
    mutationFn: () => api<{ ok: boolean }>(`/api/workspaces/${ws}/demo/reset`, { method: 'POST' }),
    onSuccess: () => { setActionMessage('Demo template restored.'); invalidate() },
    onError: (err) => setActionMessage(errorMessage(err)),
  })
  const deleteDemo = useMutation({
    mutationFn: () => api<{ ok: boolean }>(`/api/workspaces/${ws}/demo`, { method: 'DELETE' }),
    onSuccess: () => { setActionMessage('Demo data deleted.'); invalidate() },
    onError: (err) => setActionMessage(errorMessage(err)),
  })

  const data = query.data
  const actionLimit = data?.policy.maxActionsPerDay ?? 0
  const spendLimit = data?.policy.maxDailyAmount ?? 0
  const actionsUsed = Number(data?.usage?.actionCount ?? 0)
  const spendUsed = Number(data?.usage?.amountSum ?? 0)
  const actionsPct = actionLimit > 0 ? Math.min(100, (actionsUsed / actionLimit) * 100) : 0
  const spendPct = spendLimit > 0 ? Math.min(100, (spendUsed / spendLimit) * 100) : 0

  const rows = data ? [
    { label: 'Active agents', value: `${data.agentsActive}`, detail: data.agentsTotal > data.agentsActive ? `${data.agentsTotal - data.agentsActive} disabled` : 'All healthy', to: '/agents' },
    { label: 'Enabled tools', value: `${data.toolsEnabled}`, detail: 'Registered in this workspace', to: '/tools' },
    { label: 'Pending approvals', value: `${data.pendingApprovals}`, detail: data.pendingApprovals > 0 ? 'Waiting for a human decision' : 'Nothing waiting', to: '/approvals' },
    { label: 'Actions today', value: `${actionsUsed}`, detail: `${money(spendUsed)} of ${money(spendLimit)} daily spend`, to: '/audit' },
    { label: 'Audit events', value: `${data.auditEvents}`, detail: 'Hash-chained records', to: '/audit' },
  ] : []

  return (
    <div>
      <PageHeader
        title="Overview"
        description={
          <>
            Delegated authority for <span className="font-medium text-slate-200">{workspace?.name}</span>. Every tool
            call passes policy, limits, the Intent Guard and the audit chain.
          </>
        }
        actions={
          <>
            <Button variant="secondary" loading={verify.isPending} onClick={() => verify.mutate()}>
              <ShieldCheck className="h-4 w-4" /> Verify chain
            </Button>
            <Link to="/playground" className="inline-flex h-9.5 items-center gap-2 rounded-lg bg-emerald-400 px-4 text-sm font-semibold text-emerald-950 transition-colors hover:bg-emerald-300">
              <FlaskConical className="h-4 w-4" /> Open Playground
            </Link>
          </>
        }
      />

      {(verify.data || verify.error) && (
        <div className="mb-4">
          {verify.data ? (
            <Alert tone={verify.data.valid ? 'mint' : 'rose'}>
              <div className="flex items-start gap-2.5">
                {verify.data.valid ? <CheckCircle2 className="mt-0.5 h-4 w-4 shrink-0" /> : <XCircle className="mt-0.5 h-4 w-4 shrink-0" />}
                <div>
                  <div className="font-medium">{verify.data.valid ? 'Audit chain intact' : 'Audit chain verification failed'}</div>
                  <div className="mt-0.5 text-[12.5px] opacity-80">
                    {verify.data.message} · {verify.data.count} events
                    {verify.data.firstInvalidSeq != null ? ` · first invalid seq ${verify.data.firstInvalidSeq}` : ''}
                  </div>
                </div>
              </div>
            </Alert>
          ) : <Alert tone="rose">{errorMessage(verify.error)}</Alert>}
        </div>
      )}

      {data && data.agentsActive === 0 && data.toolsEnabled === 0 && (
        <div className="mb-4">
          <Alert tone="sky">
            <div className="flex flex-wrap items-center justify-between gap-3">
              <div>
                <div className="font-medium">Your workspace is clean and ready to configure</div>
                <div className="mt-0.5 text-[12.5px] opacity-85">
                  No agents, tools, credentials or policies yet. Follow the built-in setup guide, or load the optional demo template.
                </div>
              </div>
              <div className="flex items-center gap-2">
                <Link to="/docs" className="inline-flex h-8 items-center rounded-lg bg-sky-400/15 px-3 text-xs font-semibold text-sky-200 ring-1 ring-inset ring-sky-400/25 hover:bg-sky-400/25">
                  Open setup guide
                </Link>
                {isAdmin && (
                  <Button size="sm" variant="secondary" loading={resetDemo.isPending} onClick={() => resetDemo.mutate()}>
                    <RefreshCw className="h-3.5 w-3.5" /> Load demo data
                  </Button>
                )}
              </div>
            </div>
          </Alert>
        </div>
      )}

      {query.isLoading && <div className="space-y-4"><Skeleton className="h-56" /><Skeleton className="h-64" /></div>}
      {query.error && <Alert tone="rose">{errorMessage(query.error)}</Alert>}

      {data && (
        <div className="grid gap-4 lg:grid-cols-[minmax(0,1fr)_340px]">
          <div className="space-y-4">
            {/* Compact summary table instead of hero KPI cards */}
            <Panel>
              <div className="card-header">
                <h2 className="text-sm font-semibold text-white">Workspace status</h2>
                <span className="text-xs text-slate-500">Updated live</span>
              </div>
              <div className="table-wrap">
                <table className="data-table">
                  <thead>
                    <tr><th>Metric</th><th className="num">Value</th><th>Detail</th></tr>
                  </thead>
                  <tbody>
                    {rows.map((r) => (
                      <tr key={r.label} className="cursor-pointer" onClick={() => navigate(r.to)} title={`Open ${r.label.toLowerCase()}`}>
                        <td className="font-medium text-slate-300">{r.label}</td>
                        <td className="num text-[15px] font-semibold">{r.value}</td>
                        <td>{r.detail}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </Panel>

            {/* Activity timeline as a dense, aligned table */}
            <Panel>
              <div className="card-header">
                <div className="flex items-center gap-2">
                  <Activity className="h-4 w-4 text-slate-400" />
                  <h2 className="text-sm font-semibold text-white">Recent activity</h2>
                </div>
                <Link to="/audit" className="text-xs font-medium text-emerald-300 hover:text-emerald-200">Full audit log</Link>
              </div>
              {data.recentEvents.length === 0 ? (
                <div className="px-5 py-10 text-center text-sm text-slate-500">No audit events yet.</div>
              ) : (
                <div className="table-wrap">
                  <table className="data-table">
                    <thead>
                      <tr><th className="num">#</th><th>Event</th><th>Summary</th><th className="num">When</th></tr>
                    </thead>
                    <tbody>
                      {data.recentEvents.map((e) => {
                        const meta = eventMeta(e.type)
                        return (
                          <tr key={e.id}>
                            <td className="num font-mono text-[11px] text-slate-500">#{e.seq}</td>
                            <td><Badge tone={meta.tone}>{meta.label}</Badge></td>
                            <td className="max-w-md truncate" title={summarizeEvent(e.payload)}>{summarizeEvent(e.payload) || '—'}</td>
                            <td className="num whitespace-nowrap" title={new Date(e.occurredAt).toLocaleString()}>{relativeTime(e.occurredAt)}</td>
                          </tr>
                        )
                      })}
                    </tbody>
                  </table>
                </div>
              )}
            </Panel>
          </div>

          {/* Configuration surface: single panel, rows + right-aligned actions */}
          <Panel className="self-start">
            <div className="card-header">
              <h2 className="text-sm font-semibold text-white">Configuration</h2>
              <Link to="/policy" className="text-xs font-medium text-emerald-300 hover:text-emerald-200">Edit policy</Link>
            </div>
            <div className="card-body space-y-5">
              <div className="flex items-center justify-between gap-3">
                <div className="min-w-0">
                  <div className="text-[13px] font-medium text-slate-200">Active policy</div>
                  <div className="truncate text-xs text-slate-500">
                    {data.policy.name ?? 'No policy'}{data.policy.version ? ` · v${data.policy.version}` : ''}
                  </div>
                </div>
                {data.policy.requireIntentCheck ? <Badge tone="mint">Intent Guard on</Badge> : <Badge tone="zinc">Intent Guard off</Badge>}
              </div>

              <div className="space-y-3 border-t border-white/[0.07] pt-4">
                <div>
                  <div className="mb-1.5 flex justify-between text-xs"><span className="text-slate-400">Actions today</span><span className="font-mono tabular-nums text-slate-300">{actionsUsed} / {actionLimit}</span></div>
                  <div className="h-1.5 overflow-hidden rounded-full bg-white/[0.06]">
                    <div className={`h-full rounded-full ${actionsPct > 85 ? 'bg-rose-400' : 'bg-emerald-400'}`} style={{ width: `${actionsPct}%` }} />
                  </div>
                </div>
                <div>
                  <div className="mb-1.5 flex justify-between text-xs"><span className="text-slate-400">Spend today</span><span className="font-mono tabular-nums text-slate-300">{money(spendUsed)} / {money(spendLimit)}</span></div>
                  <div className="h-1.5 overflow-hidden rounded-full bg-white/[0.06]">
                    <div className={`h-full rounded-full ${spendPct > 85 ? 'bg-rose-400' : 'bg-sky-400'}`} style={{ width: `${spendPct}%` }} />
                  </div>
                </div>
              </div>

              <div className="flex items-center justify-between gap-3 border-t border-white/[0.07] pt-4">
                <div className="flex items-center gap-2 text-[13px] text-slate-200">
                  <KeyRound className="h-3.5 w-3.5 text-slate-400" /> Live LLM
                </div>
                <Link to="/settings" className="text-xs font-medium text-emerald-300 hover:text-emerald-200">
                  {data.llmConfigured ? 'Configured' : 'Add key'}
                </Link>
              </div>

              <div className="border-t border-white/[0.07] pt-4">
                <div className="flex items-center justify-between gap-2">
                  <span className="text-[13px] text-slate-200">Demo data</span>
                  {demoStatus.data && (
                    <Badge tone={demoStatus.data.demoDataPresent ? 'mint' : 'zinc'}>
                      {demoStatus.data.demoDataPresent ? 'Demo data present' : 'Demo data deleted'}
                    </Badge>
                  )}
                </div>
                {actionMessage && <p className="mt-2 text-xs text-slate-400">{actionMessage}</p>}
              </div>
            </div>
            {isAdmin && (
              <div className="card-footer">
                <Button size="sm" variant="secondary" loading={resetDemo.isPending} onClick={() => resetDemo.mutate()}>
                  <RefreshCw className="h-3.5 w-3.5" /> Reset demo data
                </Button>
                {demoStatus.data?.demoDataPresent && (
                  <Button size="sm" variant="danger" loading={deleteDemo.isPending} onClick={() => deleteDemo.mutate()}>
                    <Trash2 className="h-3.5 w-3.5" /> Delete demo data
                  </Button>
                )}
              </div>
            )}
          </Panel>
        </div>
      )}
    </div>
  )
}
