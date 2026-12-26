import { useMemo, useState } from 'react'
import { useMutation, useQuery } from '@tanstack/react-query'
import {
  Anchor,
  CheckCircle2,
  ChevronDown,
  ChevronRight,
  Download,
  RefreshCw,
  ScrollText,
  ShieldCheck,
  XCircle,
} from 'lucide-react'
import { api, downloadFile, errorMessage } from '../lib/api'
import { useWorkspaceId } from '../lib/auth'
import { eventMeta, summarizeEvent } from '../lib/events'
import { absoluteTime, relativeTime } from '../lib/format'
import type { AuditEvent, VerifyResult } from '../lib/types'

interface AuditAnchor {
  workspaceId: string
  sequence: number
  headHash: string
  signedAt: string
  signature: string
}
interface AnchorVerification {
  valid: boolean
  signatureValid: boolean
  matchesCurrentHead: boolean
  message: string
}
import {
  Alert,
  Badge,
  Button,
  EmptyState,
  JsonBlock,
  PageHeader,
  Panel,
  Skeleton,
} from '../components/ui'
import type { Tone } from '../components/ui'

const dotByTone: Record<Tone, string> = {
  mint: 'bg-emerald-400',
  amber: 'bg-amber-400',
  rose: 'bg-rose-400',
  sky: 'bg-sky-400',
  violet: 'bg-violet-400',
  zinc: 'bg-slate-500',
}

export default function AuditPage() {
  const ws = useWorkspaceId()
  const [filter, setFilter] = useState<string>('ALL')
  const [expanded, setExpanded] = useState<string | null>(null)
  const [exportError, setExportError] = useState<string | null>(null)
  const [exporting, setExporting] = useState(false)

  const auditQuery = useQuery({
    queryKey: ['audit', ws],
    queryFn: () => api<AuditEvent[]>(`/api/workspaces/${ws}/audit?limit=200`),
    refetchInterval: 10_000,
  })

  const verify = useMutation({
    mutationFn: () => api<VerifyResult>(`/api/workspaces/${ws}/audit/verify`, { method: 'POST' }),
  })

  const anchor = useMutation({
    mutationFn: () => api<AuditAnchor>(`/api/workspaces/${ws}/audit/anchor`),
  })
  const verifyAnchor = useMutation({
    mutationFn: (snapshot: AuditAnchor) =>
      api<AnchorVerification>(`/api/workspaces/${ws}/audit/anchor/verify`, {
        body: {
          sequence: snapshot.sequence,
          headHash: snapshot.headHash,
          signedAt: snapshot.signedAt,
          signature: snapshot.signature,
        },
      }),
  })

  const events = useMemo(() => auditQuery.data ?? [], [auditQuery.data])
  const types = useMemo(() => {
    const counts = new Map<string, number>()
    for (const e of events) counts.set(e.type, (counts.get(e.type) ?? 0) + 1)
    return [...counts.entries()].sort((a, b) => eventMeta(a[0]).label.localeCompare(eventMeta(b[0]).label))
  }, [events])
  const visible = filter === 'ALL' ? events : events.filter((e) => e.type === filter)

  const handleExport = async () => {
    setExportError(null)
    setExporting(true)
    try {
      await downloadFile(`/api/workspaces/${ws}/audit/export`, `auctora-audit-${ws}.jsonl`)
    } catch (err) {
      setExportError(errorMessage(err))
    } finally {
      setExporting(false)
    }
  }

  return (
    <div>
      <PageHeader
        title="Audit log"
        description="An append-only, hash-linked record of every authority decision in this workspace: requests, policy outcomes, Intent Guard verdicts, credential use, approvals and execution results. Each entry commits to the previous one, so any edit or deletion breaks verification."
        actions={
          <>
            <Button variant="secondary" loading={verify.isPending} onClick={() => verify.mutate()}>
              <ShieldCheck className="h-4 w-4" /> Verify chain
            </Button>
            <Button variant="secondary" loading={anchor.isPending} onClick={() => anchor.mutate()}>
              <Anchor className="h-4 w-4" /> Issue anchor
            </Button>
            <Button variant="primary" loading={exporting} onClick={() => void handleExport()}>
              <Download className="h-4 w-4" /> Export JSONL
            </Button>
          </>
        }
      />

      {verify.data && (
        <div className="mb-5">
          <Alert tone={verify.data.valid ? 'mint' : 'rose'}>
            <div className="flex items-start gap-2.5">
              {verify.data.valid ? (
                <CheckCircle2 className="mt-0.5 h-4.5 w-4.5 shrink-0" />
              ) : (
                <XCircle className="mt-0.5 h-4.5 w-4.5 shrink-0" />
              )}
              <div className="min-w-0">
                <div className="font-medium">
                  {verify.data.valid ? 'Chain verified — every hash recomputes correctly' : 'Chain verification failed'}
                </div>
                <div className="mt-0.5 text-[12.5px] leading-relaxed opacity-85">
                  {verify.data.message} · {verify.data.count} events
                  {verify.data.firstInvalidSeq != null ? ` · first invalid entry: #${verify.data.firstInvalidSeq}` : ''}
                </div>
                {verify.data.headHash && (
                  <div className="mt-1 truncate font-mono text-[11px] opacity-70">head {verify.data.headHash}</div>
                )}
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
      {anchor.data && (
        <Panel className="mb-5 p-4">
          <div className="mb-2 flex flex-wrap items-center justify-between gap-2">
            <div className="flex items-center gap-2 text-sm font-semibold text-white">
              <Anchor className="h-4 w-4 text-violet-300" /> Signed head-hash anchor
            </div>
            <div className="flex items-center gap-2">
              <Badge tone="violet">seq #{anchor.data.sequence}</Badge>
              <Button size="sm" variant="secondary" loading={verifyAnchor.isPending}
                onClick={() => verifyAnchor.mutate(anchor.data!)}>
                Verify anchor
              </Button>
            </div>
          </div>
          <div className="space-y-1 font-mono text-[11.5px] text-slate-400">
            <div className="break-all">head: <span className="text-slate-200">{anchor.data.headHash}</span></div>
            <div className="break-all">signature: <span className="text-slate-200">{anchor.data.signature}</span></div>
            <div>signed at: {anchor.data.signedAt}</div>
          </div>
          {verifyAnchor.data && (
            <div className="mt-3">
              <Alert tone={verifyAnchor.data.valid ? 'mint' : 'rose'}>
                {verifyAnchor.data.valid
                  ? 'Anchor signature valid and still matches the current chain head.'
                  : `Anchor check failed: ${verifyAnchor.data.message}`}
              </Alert>
            </div>
          )}
        </Panel>
      )}
      {(anchor.error || verifyAnchor.error) && (
        <div className="mb-5">
          <Alert tone="rose">{errorMessage(anchor.error || verifyAnchor.error)}</Alert>
        </div>
      )}
      {exportError && (
        <div className="mb-5">
          <Alert tone="rose">{exportError}</Alert>
        </div>
      )}

      <div className="mb-4 flex flex-wrap items-center gap-3">
        <select
          className="input w-auto min-w-56"
          value={filter}
          onChange={(e) => setFilter(e.target.value)}
          aria-label="Filter events by type"
        >
          <option value="ALL">All event types ({events.length})</option>
          {types.map(([type, count]) => (
            <option key={type} value={type}>
              {eventMeta(type).label} ({count})
            </option>
          ))}
        </select>
        <span className="text-xs text-slate-500">
          Showing {visible.length} of the latest {events.length} events, newest first.
        </span>
        <button
          type="button"
          onClick={() => void auditQuery.refetch()}
          className="ml-auto inline-flex cursor-pointer items-center gap-1.5 text-xs font-medium text-slate-400 hover:text-slate-200"
        >
          <RefreshCw className={`h-3.5 w-3.5 ${auditQuery.isFetching ? 'animate-spin' : ''}`} /> Refresh
        </button>
      </div>

      {auditQuery.isLoading && (
        <div className="space-y-2">
          {[0, 1, 2, 3, 4, 5].map((i) => (
            <Skeleton key={i} className="h-12" />
          ))}
        </div>
      )}
      {auditQuery.error && <Alert tone="rose">{errorMessage(auditQuery.error)}</Alert>}

      {!auditQuery.isLoading && !auditQuery.error && visible.length === 0 && (
        <Panel>
          <EmptyState
            icon={<ScrollText className="h-5 w-5" />}
            title={events.length === 0 ? 'No audit events yet' : 'No events of this type'}
            description={
              events.length === 0
                ? 'Run a scenario in the Playground or call the gateway — every step will be recorded here.'
                : 'Choose another event type filter.'
            }
          />
        </Panel>
      )}

      {visible.length > 0 && (
        <Panel className="overflow-hidden">
          <ul className="divide-y divide-white/[0.055]">
            {visible.map((e) => {
              const meta = eventMeta(e.type)
              const summary = summarizeEvent(e.payload)
              const open = expanded === e.id
              return (
                <li key={e.id}>
                  <button
                    type="button"
                    onClick={() => setExpanded(open ? null : e.id)}
                    className="flex w-full cursor-pointer items-center gap-3 px-4 py-3 text-left transition-colors hover:bg-white/[0.025] sm:px-5"
                  >
                    <span className="w-11 shrink-0 font-mono text-[11px] text-slate-500">#{e.seq}</span>
                    <span className={`h-2 w-2 shrink-0 rounded-full ${dotByTone[meta.tone]}`} />
                    <Badge tone={meta.tone} className="w-[164px] shrink-0 justify-center">
                      {meta.label}
                    </Badge>
                    <span className="min-w-0 flex-1 truncate text-[13px] text-slate-300">{summary || '—'}</span>
                    <span
                      className="hidden shrink-0 text-xs text-slate-500 md:inline"
                      title={absoluteTime(e.occurredAt)}
                    >
                      {relativeTime(e.occurredAt)}
                    </span>
                    {open ? (
                      <ChevronDown className="h-3.5 w-3.5 shrink-0 text-slate-500" />
                    ) : (
                      <ChevronRight className="h-3.5 w-3.5 shrink-0 text-slate-500" />
                    )}
                  </button>
                  {open && (
                    <div className="animate-fade-up grid gap-4 border-t border-white/[0.05] bg-black/20 px-5 py-4 lg:grid-cols-[minmax(0,1fr)_320px]">
                      <div>
                        <div className="label">Payload</div>
                        <JsonBlock value={e.payload} maxHeight="max-h-80" />
                      </div>
                      <div className="space-y-3">
                        <div>
                          <div className="label">Event</div>
                          <div className="space-y-1 text-[12.5px] text-slate-300">
                            <div>
                              Type: <code className="font-mono text-[11.5px] text-slate-200">{e.type}</code>
                            </div>
                            <div>Occurred: {absoluteTime(e.occurredAt)}</div>
                            <div>
                              Sequence: <span className="font-mono">#{e.seq}</span>
                            </div>
                            <div>
                              Event id: <code className="font-mono text-[11px] text-slate-400">{e.id}</code>
                            </div>
                          </div>
                        </div>
                        {(e.prevHash || e.hash) && (
                          <div>
                            <div className="label">Hash chain</div>
                            <div className="space-y-2">
                              <div>
                                <div className="mb-1 text-[10.5px] uppercase tracking-[0.08em] text-slate-500">
                                  Previous hash
                                </div>
                                <code className="block break-all rounded-lg bg-black/30 px-2.5 py-1.5 font-mono text-[10.5px] leading-relaxed text-slate-400 ring-1 ring-inset ring-white/[0.06]">
                                  {e.prevHash}
                                </code>
                              </div>
                              <div>
                                <div className="mb-1 text-[10.5px] uppercase tracking-[0.08em] text-slate-500">Hash</div>
                                <code className="block break-all rounded-lg bg-emerald-400/[0.05] px-2.5 py-1.5 font-mono text-[10.5px] leading-relaxed text-emerald-200/80 ring-1 ring-inset ring-emerald-400/15">
                                  {e.hash}
                                </code>
                              </div>
                            </div>
                          </div>
                        )}
                      </div>
                    </div>
                  )}
                </li>
              )
            })}
          </ul>
        </Panel>
      )}
    </div>
  )
}
