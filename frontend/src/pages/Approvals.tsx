import { useEffect, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import {
  CheckCircle2,
  Clock3,
  Inbox,
  ShieldAlert,
  Sparkles,
  UserCheck,
  XCircle,
} from 'lucide-react'
import { api, errorMessage } from '../lib/api'
import { useAuth, useWorkspaceId } from '../lib/auth'
import { absoluteTime, countdown, relativeTime } from '../lib/format'
import type { Approval } from '../lib/types'
import {
  Alert,
  Badge,
  Button,
  EmptyState,
  JsonBlock,
  PageHeader,
  Panel,
  Skeleton,
  StatusBadge,
} from '../components/ui'

function useTick(active: boolean) {
  const [, setNow] = useState(() => Date.now())
  useEffect(() => {
    if (!active) return
    const t = setInterval(() => setNow(Date.now()), 1000)
    return () => clearInterval(t)
  }, [active])
}

type Tab = 'pending' | 'all'

export default function ApprovalsPage() {
  const ws = useWorkspaceId()
  const { isAdmin } = useAuth()
  const [tab, setTab] = useState<Tab>('pending')
  const [notes, setNotes] = useState<Record<string, string>>({})
  const [errors, setErrors] = useState<Record<string, string>>({})
  const queryClient = useQueryClient()
  useTick(true)

  const pendingQuery = useQuery({
    queryKey: ['approvals', ws, 'PENDING'],
    queryFn: () => api<Approval[]>(`/api/workspaces/${ws}/approvals?status=PENDING`),
    refetchInterval: 4000,
  })

  const allQuery = useQuery({
    queryKey: ['approvals', ws, 'ALL'],
    queryFn: () => api<Approval[]>(`/api/workspaces/${ws}/approvals`),
    refetchInterval: 8000,
  })

  const decide = useMutation({
    mutationFn: (args: { id: string; approve: boolean }) =>
      api<Approval>(`/api/workspaces/${ws}/approvals/${args.id}/${args.approve ? 'approve' : 'deny'}`, {
        body: { note: (notes[args.id] ?? '').trim() || undefined },
      }),
    onSuccess: (updated) => {
      setErrors((prev) => {
        const next = { ...prev }
        delete next[updated.id]
        return next
      })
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

  const pendingCount = pendingQuery.data?.length ?? 0
  const activeQuery = tab === 'pending' ? pendingQuery : allQuery
  const items = activeQuery.data ?? []

  return (
    <div>
      <PageHeader
        title="Approvals"
        description="Actions that deterministic policy allowed (or that limit rules send to a human) but that the Intent Guard would not let run without a person. Approving re-validates the agent, token, policy and limits, then executes the exact snapshotted action once."
      />

      <div className="mb-5 flex flex-wrap items-center gap-2">
        <div className="inline-flex rounded-xl border border-white/[0.07] bg-white/[0.02] p-1">
          <button
            type="button"
            onClick={() => setTab('pending')}
            className={`inline-flex cursor-pointer items-center gap-2 rounded-lg px-3.5 py-1.5 text-[13px] font-medium transition-colors ${
              tab === 'pending' ? 'bg-white/[0.08] text-white' : 'text-slate-400 hover:text-slate-200'
            }`}
          >
            Pending
            {pendingCount > 0 && (
              <span className="rounded-full bg-amber-400/15 px-1.5 py-0.5 text-[10.5px] font-semibold text-amber-300 ring-1 ring-inset ring-amber-400/25">
                {pendingCount}
              </span>
            )}
          </button>
          <button
            type="button"
            onClick={() => setTab('all')}
            className={`cursor-pointer rounded-lg px-3.5 py-1.5 text-[13px] font-medium transition-colors ${
              tab === 'all' ? 'bg-white/[0.08] text-white' : 'text-slate-400 hover:text-slate-200'
            }`}
          >
            All requests
          </button>
        </div>
        <span className="inline-flex items-center gap-1.5 text-xs text-slate-500">
          <Clock3 className="h-3.5 w-3.5" /> Pending requests expire automatically and cannot be replayed.
        </span>
      </div>

      {activeQuery.isLoading && (
        <div className="space-y-3">
          <Skeleton className="h-48" />
          <Skeleton className="h-48" />
        </div>
      )}

      {activeQuery.error && <Alert tone="rose">{errorMessage(activeQuery.error)}</Alert>}

      {!activeQuery.isLoading && !activeQuery.error && items.length === 0 && (
        <Panel>
          <EmptyState
            icon={<Inbox className="h-5 w-5" />}
            title={tab === 'pending' ? 'No approvals waiting' : 'No approval requests yet'}
            description={
              tab === 'pending'
                ? 'When an agent asks for an action that needs a human — either because policy says ASK or because the Intent Guard flagged a mismatch — it shows up here for an admin to approve or deny.'
                : 'Run the prompt-injection scenario in the Playground to see an approval request get created.'
            }
          />
        </Panel>
      )}

      <div className="space-y-4">
        {items.map((a) => {
          const pending = a.status === 'PENDING'
          const remaining = Math.max(0, Math.floor((new Date(a.expiresAt).getTime() - Date.now()) / 1000))
          const error = errors[a.id]
          const busyApprove = decide.isPending && decide.variables?.id === a.id && decide.variables.approve
          const busyDeny = decide.isPending && decide.variables?.id === a.id && !decide.variables.approve
          return (
            <Panel key={a.id} className={`overflow-hidden ${pending ? 'border-amber-400/25' : ''}`}>
              <div className="flex flex-wrap items-start gap-3 border-b border-white/[0.06] px-5 py-4">
                <div
                  className={`flex h-9 w-9 shrink-0 items-center justify-center rounded-xl ring-1 ring-inset ${
                    pending ? 'bg-amber-400/10 text-amber-300 ring-amber-400/25' : 'bg-white/[0.04] text-slate-400 ring-white/10'
                  }`}
                >
                  <UserCheck className="h-4.5 w-4.5" />
                </div>
                <div className="min-w-0 flex-1">
                  <div className="flex flex-wrap items-center gap-2">
                    <h3 className="text-[14.5px] font-semibold text-white">{a.title}</h3>
                    <StatusBadge status={a.status} />
                    {a.intentVerdict === 'ESCALATE' && (
                      <Badge tone="amber">
                        <Sparkles className="h-3 w-3" /> Intent Guard escalated
                      </Badge>
                    )}
                  </div>
                  <div className="mt-1 flex flex-wrap items-center gap-x-3 gap-y-1 text-xs text-slate-500">
                    <span>
                      Agent: <span className="text-slate-300">{a.agentName ?? a.agentId}</span>
                    </span>
                    <span>
                      Requested by <span className="text-slate-300">{a.requestedByName ?? 'an agent'}</span> ·{' '}
                      {relativeTime(a.createdAt)}
                    </span>
                    {a.policyVersion != null && <span>Policy v{a.policyVersion}</span>}
                    <span className="font-mono text-[11px] text-slate-500">{a.id}</span>
                  </div>
                </div>
                {pending && (
                  <div className="flex items-center gap-1.5 rounded-lg border border-amber-400/20 bg-amber-400/[0.06] px-2.5 py-1.5 font-mono text-xs text-amber-200">
                    <Clock3 className="h-3.5 w-3.5" /> expires in {countdown(remaining)}
                  </div>
                )}
              </div>

              <div className="grid gap-4 px-5 py-4 lg:grid-cols-2">
                <div>
                  <div className="label">Exact action (snapshotted)</div>
                  <div className="rounded-xl border border-white/[0.07] bg-black/25 p-3">
                    <div className="font-mono text-[12.5px] font-medium text-slate-100">{a.toolName}</div>
                    <div className="mt-2">
                      <JsonBlock value={a.args} maxHeight="max-h-44" />
                    </div>
                  </div>
                  <div className="mt-2 text-[11.5px] leading-relaxed text-slate-500">
                    {a.reason}
                  </div>
                </div>

                <div>
                  <div className="label">Human intent this was checked against</div>
                  <div className="rounded-xl border border-amber-400/15 bg-amber-400/[0.04] p-3">
                    <div className="text-[13px] leading-relaxed text-slate-200">“{a.intentText || '—'}”</div>
                    {a.intentReason && (
                      <div className="mt-2 flex items-start gap-2 border-t border-white/[0.06] pt-2 text-[12.5px] leading-relaxed text-amber-100/85">
                        <ShieldAlert className="mt-0.5 h-3.5 w-3.5 shrink-0 text-amber-300" />
                        <span>{a.intentReason}</span>
                      </div>
                    )}
                  </div>
                  <div className="mt-2 text-[11px] leading-relaxed text-slate-500">
                    Action hash <span className="font-mono text-slate-500">{a.actionHash.slice(0, 24)}…</span> — the
                    approval binds to this exact tool and arguments.
                  </div>
                </div>
              </div>

              {pending && (
                <div className="border-t border-white/[0.06] bg-white/[0.015] px-5 py-4">
                  {isAdmin ? (
                    <>
                      <div className="flex flex-col gap-3 sm:flex-row sm:items-end">
                        <div className="min-w-0 flex-1">
                          <label className="label" htmlFor={`note-${a.id}`}>
                            Decision note (optional)
                          </label>
                          <input
                            id={`note-${a.id}`}
                            className="input"
                            placeholder="Why are you approving or denying? This is written to the audit log."
                            value={notes[a.id] ?? ''}
                            onChange={(e) => setNotes((prev) => ({ ...prev, [a.id]: e.target.value }))}
                            maxLength={600}
                            disabled={decide.isPending}
                          />
                        </div>
                        <div className="flex shrink-0 gap-2">
                          <Button
                            variant="success"
                            loading={busyApprove}
                            disabled={decide.isPending || remaining <= 0}
                            onClick={() => decide.mutate({ id: a.id, approve: true })}
                          >
                            <CheckCircle2 className="h-4 w-4" /> Approve &amp; execute
                          </Button>
                          <Button
                            variant="danger"
                            loading={busyDeny}
                            disabled={decide.isPending}
                            onClick={() => decide.mutate({ id: a.id, approve: false })}
                          >
                            <XCircle className="h-4 w-4" /> Deny
                          </Button>
                        </div>
                      </div>
                      {remaining <= 0 && (
                        <p className="mt-2 text-xs text-amber-300/80">
                          This request has reached its expiry time and can no longer be approved.
                        </p>
                      )}
                    </>
                  ) : (
                    <p className="text-[13px] text-slate-400">
                      Only workspace admins can approve or deny actions. You can view requests, but someone with the
                      admin role needs to decide this one.
                    </p>
                  )}
                  {error && (
                    <div className="mt-3">
                      <Alert tone="rose">{error}</Alert>
                    </div>
                  )}
                </div>
              )}

              {!pending && (
                <div className="border-t border-white/[0.06] bg-white/[0.015] px-5 py-3.5">
                  <div className="flex flex-wrap items-center gap-x-3 gap-y-1 text-[12.5px] text-slate-400">
                    <span>
                      {a.status === 'DENIED'
                        ? 'Denied by'
                        : a.status === 'CANCELLED'
                          ? 'Cancelled'
                          : a.status === 'EXPIRED'
                            ? 'Expired'
                            : 'Decided by'}{' '}
                      {a.decidedByName ? (
                        <span className="text-slate-200">{a.decidedByName}</span>
                      ) : null}
                      {a.decidedAt ? ` · ${absoluteTime(a.decidedAt)}` : ''}
                    </span>
                    {a.decisionNote && (
                      <span className="rounded-md bg-white/[0.04] px-2 py-0.5 text-slate-300 ring-1 ring-inset ring-white/[0.07]">
                        “{a.decisionNote}”
                      </span>
                    )}
                  </div>
                  {a.result != null && (
                    <details className="mt-2">
                      <summary className="cursor-pointer text-xs font-medium text-slate-400 hover:text-slate-200">
                        Execution result
                      </summary>
                      <div className="mt-2">
                        <JsonBlock value={a.result} maxHeight="max-h-48" />
                      </div>
                    </details>
                  )}
                  {error && (
                    <div className="mt-3">
                      <Alert tone="rose">{error}</Alert>
                    </div>
                  )}
                </div>
              )}
            </Panel>
          )
        })}
      </div>
    </div>
  )
}
