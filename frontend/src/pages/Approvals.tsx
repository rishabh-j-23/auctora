import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import {
  CheckCircle2,
  ChevronDown,
  ChevronRight,
  Clock3,
  Inbox,
  ShieldAlert,
  Sparkles,
  UserCheck,
  XCircle,
} from 'lucide-react'
import { api, errorMessage } from '../lib/api'
import { useAuth, useWorkspaceId } from '../lib/auth'
import { relativeTime } from '../lib/format'
import { Alert, Badge, Button, EmptyState, JsonBlock, PageHeader, Panel, Skeleton, StatusBadge } from '../components/ui'

interface Approval {
  id: string
  title: string
  toolName: string
  args: Record<string, unknown>
  status: string
  reason: string
  intentText: string | null
  intentVerdict: string | null
  intentReason: string | null
  actionHash: string
  agentId: string
  agentName: string | null
  requestedBy: string
  requestedByName: string | null
  decidedByName: string | null
  decisionNote: string | null
  policyVersion: number | null
  createdAt: string
  expiresAt: string
  decidedAt: string | null
}

function countdown(seconds: number) {
  const m = Math.floor(seconds / 60)
  const s = seconds % 60
  return `${m}:${String(s).padStart(2, '0')}`
}

export default function ApprovalsPage() {
  const ws = useWorkspaceId()
  const { isAdmin } = useAuth()
  const queryClient = useQueryClient()
  const [tab, setTab] = useState<'pending' | 'all'>('pending')
  const [notes, setNotes] = useState<Record<string, string>>({})
  const [errors, setErrors] = useState<Record<string, string>>({})
  const [expanded, setExpanded] = useState<Record<string, boolean>>({})

  const pendingQuery = useQuery({
    queryKey: ['approvals', ws, 'pending'],
    queryFn: () => api<Approval[]>(`/api/workspaces/${ws}/approvals?status=PENDING`),
    refetchInterval: 5000,
  })
  const allQuery = useQuery({
    queryKey: ['approvals', ws, 'all'],
    queryFn: () => api<Approval[]>(`/api/workspaces/${ws}/approvals`),
    refetchInterval: 10_000,
  })

  const decide = useMutation({
    mutationFn: (args: { id: string; approve: boolean }) =>
      api<Approval>(`/api/workspaces/${ws}/approvals/${args.id}/${args.approve ? 'approve' : 'deny'}`, {
        body: { note: (notes[args.id] ?? '').trim() || undefined },
      }),
    onSuccess: (updated) => {
      setErrors((prev) => { const next = { ...prev }; delete next[updated.id]; return next })
      void queryClient.invalidateQueries({ queryKey: ['approvals', ws] })
      void queryClient.invalidateQueries({ queryKey: ['overview', ws] })
      void queryClient.invalidateQueries({ queryKey: ['audit', ws] })
      void queryClient.invalidateQueries({ queryKey: ['playground', ws] })
    },
    onError: (err, args) => {
      setErrors((prev) => ({ ...prev, [args.id]: errorMessage(err) }))
      void queryClient.invalidateQueries({ queryKey: ['approvals', ws] })
    },
  })

  const activeQuery = tab === 'pending' ? pendingQuery : allQuery
  const items = activeQuery.data ?? []
  const pendingCount = pendingQuery.data?.length ?? 0

  return (
    <div>
      <PageHeader
        title="Approvals"
        description="Actions paused by policy or the Intent Guard. Approving re-validates the exact action hash and executes once; denying writes the reason to the audit chain."
      />

      <Panel>
        <div className="card-header flex-wrap">
          <div className="inline-flex rounded-lg bg-white/[0.03] p-1 ring-1 ring-inset ring-white/[0.07]">
            <button type="button" onClick={() => setTab('pending')}
              className={`inline-flex cursor-pointer items-center gap-2 rounded-md px-3.5 py-1.5 text-[13px] font-medium transition-colors ${
                tab === 'pending' ? 'bg-white/[0.08] text-white' : 'text-slate-400 hover:text-slate-200'
              }`}>
              Pending
              {pendingCount > 0 && <span className="rounded-full bg-amber-400/15 px-1.5 py-0.5 text-[10.5px] font-semibold text-amber-300">{pendingCount}</span>}
            </button>
            <button type="button" onClick={() => setTab('all')}
              className={`cursor-pointer rounded-md px-3.5 py-1.5 text-[13px] font-medium transition-colors ${
                tab === 'all' ? 'bg-white/[0.08] text-white' : 'text-slate-400 hover:text-slate-200'
              }`}>
              All requests
            </button>
          </div>
          <span className="inline-flex items-center gap-1.5 text-xs text-slate-500">
            <Clock3 className="h-3.5 w-3.5" /> Pending requests expire automatically
          </span>
        </div>

        {activeQuery.isLoading && <div className="card-body space-y-3"><Skeleton className="h-10" /><Skeleton className="h-10" /></div>}
        {activeQuery.error && <div className="card-body"><Alert tone="rose">{errorMessage(activeQuery.error)}</Alert></div>}

        {!activeQuery.isLoading && !activeQuery.error && items.length === 0 && (
          <EmptyState
            icon={<Inbox className="h-5 w-5" />}
            title={tab === 'pending' ? 'No approvals waiting' : 'No approval requests yet'}
            description={tab === 'pending'
              ? 'Actions that need a human decision appear here as soon as policy says ASK or the Intent Guard escalates.'
              : 'Run the prompt-injection scenario in the Playground to see an approval request get created.'}
          />
        )}

        {items.length > 0 && (
          <div className="table-wrap">
            <table className="data-table">
              <thead>
                <tr>
                  <th>Request</th>
                  <th>Tool</th>
                  <th>Status</th>
                  <th>Checks</th>
                  <th className="num">Expires</th>
                  <th className="actions">Actions</th>
                </tr>
              </thead>
              <tbody>
                {items.map((a) => {
                  const pending = a.status === 'PENDING'
                  const remaining = Math.max(0, Math.floor((new Date(a.expiresAt).getTime() - Date.now()) / 1000))
                  const error = errors[a.id]
                  const isOpen = Boolean(expanded[a.id])
                  const busyApprove = decide.isPending && decide.variables?.id === a.id && decide.variables.approve
                  const busyDeny = decide.isPending && decide.variables?.id === a.id && !decide.variables.approve
                  return [
                    <tr key={a.id} className={pending ? 'bg-amber-400/[0.015]' : undefined}>
                      <td>
                        <div className="flex items-center gap-2">
                          <button type="button" onClick={() => setExpanded((p) => ({ ...p, [a.id]: !isOpen }))}
                            aria-label={`${isOpen ? 'Collapse' : 'Expand'} ${a.title}`}
                            className="flex h-7 w-7 cursor-pointer items-center justify-center rounded text-slate-500 hover:text-white">
                            {isOpen ? <ChevronDown className="h-3.5 w-3.5" /> : <ChevronRight className="h-3.5 w-3.5" />}
                          </button>
                          <div className="min-w-0">
                            <div className="font-medium text-white">{a.title}</div>
                            <div className="text-[11.5px] text-slate-500">
                              {a.agentName ?? a.agentId} · {relativeTime(a.createdAt)}
                            </div>
                          </div>
                        </div>
                      </td>
                      <td className="font-mono text-[12px] text-slate-300">{a.toolName}</td>
                      <td><StatusBadge status={a.status} /></td>
                      <td>
                        <div className="flex flex-wrap gap-1">
                          {a.intentVerdict === 'ESCALATE' && <Badge tone="amber"><Sparkles className="h-3 w-3" /> Escalated</Badge>}
                          {a.policyVersion != null && <Badge tone="zinc">Policy v{a.policyVersion}</Badge>}
                        </div>
                      </td>
                      <td className="num whitespace-nowrap">
                        {pending
                          ? <span className="font-mono text-amber-200" title={a.expiresAt}>{countdown(remaining)}</span>
                          : <span className="text-slate-500">{a.decidedAt ? relativeTime(a.decidedAt) : '—'}</span>}
                      </td>
                      <td className="actions">
                        {pending && isAdmin ? (
                          <div className="inline-flex gap-2">
                            <Button size="sm" variant="success" loading={busyApprove}
                              disabled={decide.isPending || remaining <= 0}
                              onClick={() => decide.mutate({ id: a.id, approve: true })}>
                              <CheckCircle2 className="h-3.5 w-3.5" /> Approve &amp; execute
                            </Button>
                            <Button size="sm" variant="danger" loading={busyDeny}
                              disabled={decide.isPending}
                              onClick={() => decide.mutate({ id: a.id, approve: false })}>
                              <XCircle className="h-3.5 w-3.5" /> Deny
                            </Button>
                          </div>
                        ) : <span className="text-xs text-slate-500">{pending ? 'Admin decision required' : (a.decidedByName ?? '—')}</span>}
                      </td>
                    </tr>,
                    isOpen ? (
                      <tr key={`${a.id}-detail`}>
                        <td colSpan={6} className="bg-white/[0.015]">
                          <div className="grid gap-5 py-3 pl-9 lg:grid-cols-2">
                            <div>
                              <div className="label">Exact action (snapshotted)</div>
                              <div className="font-mono text-[12.5px] text-slate-200">{a.toolName}</div>
                              <JsonBlock value={a.args} maxHeight="max-h-40" className="mt-2" />
                              <p className="mt-2 text-[11.5px] text-slate-500">{a.reason}</p>
                            </div>
                            <div>
                              <div className="label">Human intent checked against</div>
                              <div className="rounded-lg border border-white/[0.08] bg-black/20 px-3 py-2 text-[13px] text-slate-200">
                                “{a.intentText || '—'}”
                              </div>
                              {a.intentReason && (
                                <p className="mt-2 flex items-start gap-2 text-[12px] text-amber-200/90">
                                  <ShieldAlert className="mt-0.5 h-3.5 w-3.5 shrink-0 text-amber-300" /> {a.intentReason}
                                </p>
                              )}
                              <div className="mt-2 text-[11px] text-slate-500">
                                <UserCheck className="mr-1 inline h-3 w-3" /> Requested by {a.requestedByName ?? a.requestedBy}
                                {' · '}hash <span className="font-mono">{a.actionHash.slice(0, 20)}…</span>
                              </div>
                              {a.decisionNote && <p className="mt-2 text-[12px] text-slate-400">Decision note: {a.decisionNote}</p>}
                              {pending && isAdmin && (
                                <div className="mt-3">
                                  <label className="label" htmlFor={`note-${a.id}`}>Decision note (optional)</label>
                                  <input id={`note-${a.id}`} className="input" maxLength={600}
                                    placeholder="Why are you approving or denying? Written to the audit log."
                                    value={notes[a.id] ?? ''} disabled={decide.isPending}
                                    onChange={(e) => setNotes((prev) => ({ ...prev, [a.id]: e.target.value }))} />
                                </div>
                              )}
                              {error && <div className="mt-3"><Alert tone="rose">{error}</Alert></div>}
                            </div>
                          </div>
                        </td>
                      </tr>
                    ) : null,
                  ]
                })}
              </tbody>
            </table>
          </div>
        )}
      </Panel>
    </div>
  )
}
