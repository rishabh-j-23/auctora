import { useEffect, useMemo, useRef, useState } from 'react'
import { Link } from 'react-router-dom'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import {
  Bot,
  CheckCircle2,
  ChevronDown,
  ChevronRight,
  Clock3,
  FlaskConical,
  Info,
  MessageSquarePlus,
  RefreshCw,
  Send,
  ShieldAlert,
  Sparkles,
  Trash2,
  User,
  Wrench,
  XCircle,
} from 'lucide-react'
import { api, errorMessage } from '../lib/api'
import { useAuth, useWorkspaceId } from '../lib/auth'
import { absoluteTime, clockTime, countdown, relativeTime, secondsUntil } from '../lib/format'
import type {
  Approval,
  PlaygroundEntry,
  PlaygroundSession,
  PlaygroundSessionSummary,
  ScenarioCatalog,
} from '../lib/types'
import {
  Alert,
  Badge,
  Button,
  DecisionBadge,
  JsonBlock,
  Panel,
  Skeleton,
  StatusBadge,
} from '../components/ui'

function wsKey(ws: string, ...rest: string[]) {
  return ['playground', ws, ...rest]
}

function useNow(active: boolean, intervalMs = 1000): number {
  const [now, setNow] = useState(() => Date.now())
  useEffect(() => {
    if (!active) return
    const t = setInterval(() => setNow(Date.now()), intervalMs)
    return () => clearInterval(t)
  }, [active, intervalMs])
  return now
}

export default function PlaygroundPage() {
  const ws = useWorkspaceId()
  const { isAdmin } = useAuth()
  const queryClient = useQueryClient()
  const [selectedId, setSelectedId] = useState<string | null>(null)
  const [input, setInput] = useState('')
  const [actionError, setActionError] = useState<string | null>(null)
  const scrollEndRef = useRef<HTMLDivElement>(null)

  const catalogQuery = useQuery({
    queryKey: wsKey(ws, 'scenarios'),
    queryFn: () => api<ScenarioCatalog>(`/api/workspaces/${ws}/playground/scenarios`),
  })

  const sessionsQuery = useQuery({
    queryKey: wsKey(ws, 'sessions'),
    queryFn: () => api<PlaygroundSessionSummary[]>(`/api/workspaces/${ws}/playground/sessions`),
    refetchInterval: 8000,
  })

  const sessions = useMemo(() => sessionsQuery.data ?? [], [sessionsQuery.data])
  const activeId = useMemo(() => {
    if (selectedId && sessions.some((s) => s.id === selectedId)) return selectedId
    return sessions[0]?.id ?? null
  }, [selectedId, sessions])

  const sessionQuery = useQuery({
    queryKey: wsKey(ws, 'session', activeId ?? 'none'),
    queryFn: () => api<PlaygroundSession>(`/api/workspaces/${ws}/playground/sessions/${activeId}`),
    enabled: Boolean(activeId),
    refetchInterval: (query) => {
      const data = query.state.data as PlaygroundSession | undefined
      return data && data.status === 'AWAITING_APPROVAL' ? 4000 : false
    },
  })

  const session = activeId ? sessionQuery.data : undefined
  const activeScenario = catalogQuery.data?.scenarios.find((s) => s.id === session?.scenario) ?? null
  const escalationScenario = catalogQuery.data?.scenarios.find((s) => s.requiresApproval)

  const invalidateLists = (sid?: string) => {
    void queryClient.invalidateQueries({ queryKey: wsKey(ws, 'sessions') })
    void queryClient.invalidateQueries({ queryKey: ['approvals', ws] })
    void queryClient.invalidateQueries({ queryKey: ['overview', ws] })
    void queryClient.invalidateQueries({ queryKey: ['audit', ws] })
    if (sid) void queryClient.invalidateQueries({ queryKey: wsKey(ws, 'session', sid) })
  }

  const storeSession = (next: PlaygroundSession) => {
    queryClient.setQueryData(wsKey(ws, 'session', next.id), next)
    invalidateLists(next.id)
  }

  const agentsQuery = useQuery({
    queryKey: ['agents', ws],
    queryFn: () => api<Array<{ id: string; name: string; status: string }>>(`/api/workspaces/${ws}/agents`),
  })
  const activeAgents = (agentsQuery.data ?? []).filter((a) => a.status === 'ACTIVE')
  const [selectedAgentId, setSelectedAgentId] = useState('')

  const createSessionMutation = useMutation({
    mutationFn: () => api<PlaygroundSession>(`/api/workspaces/${ws}/playground/sessions`, {
      body: { title: 'New session', agentId: selectedAgentId || undefined },
    }),
    onSuccess: (created) => {
      setSelectedId(created.id)
      queryClient.setQueryData(wsKey(ws, 'session', created.id), created)
      void queryClient.invalidateQueries({ queryKey: wsKey(ws, 'sessions') })
    },
    onError: (err) => setActionError(errorMessage(err)),
  })

  const runScenarioMutation = useMutation({
    mutationFn: async (args: { scenarioId: string; sessionId: string | null }) => {
      let sid = args.sessionId
      if (!sid) {
        const created = await api<PlaygroundSession>(`/api/workspaces/${ws}/playground/sessions`, {
          body: { title: 'New session', agentId: selectedAgentId || undefined },
        })
        sid = created.id
        setSelectedId(sid)
      }
      const result = await api<PlaygroundSession>(
        `/api/workspaces/${ws}/playground/sessions/${sid}/scenarios/${args.scenarioId}`,
        { method: 'POST' },
      )
      return result
    },
    onMutate: () => setActionError(null),
    onSuccess: (next) => {
      setSelectedId(next.id)
      storeSession(next)
    },
    onError: (err) => {
      setActionError(errorMessage(err))
      invalidateLists()
    },
  })

  const sendMutation = useMutation({
    mutationFn: (content: string) =>
      api<PlaygroundSession>(`/api/workspaces/${ws}/playground/sessions/${activeId}/messages`, { body: { content } }),
    onMutate: () => setActionError(null),
    onSuccess: (next) => {
      setInput('')
      storeSession(next)
    },
    onError: (err) => setActionError(errorMessage(err)),
  })

  const resumeMutation = useMutation({
    mutationFn: () =>
      api<PlaygroundSession>(`/api/workspaces/${ws}/playground/sessions/${activeId}/resume`, { method: 'POST' }),
    onMutate: () => setActionError(null),
    onSuccess: (next) => storeSession(next),
    onError: (err) => {
      setActionError(errorMessage(err))
      invalidateLists()
    },
  })

  const deleteMutation = useMutation({
    mutationFn: (sid: string) =>
      api<void>(`/api/workspaces/${ws}/playground/sessions/${sid}`, { method: 'DELETE' }),
    onSuccess: (_data, sid) => {
      if (selectedId === sid) setSelectedId(null)
      queryClient.removeQueries({ queryKey: wsKey(ws, 'session', sid) })
      invalidateLists()
    },
    onError: (err) => setActionError(errorMessage(err)),
  })

  const entriesCount = session?.entries.length ?? 0
  const pendingId = session?.pendingApprovalId ?? null
  const pendingEntryFound = Boolean(
    pendingId && session?.entries.some((e) => e.kind === 'tool' && e.approvalId === pendingId),
  )

  useEffect(() => {
    scrollEndRef.current?.scrollIntoView({ block: 'end', behavior: 'smooth' })
  }, [entriesCount, pendingId, activeId])

  const busy =
    runScenarioMutation.isPending || sendMutation.isPending || resumeMutation.isPending || createSessionMutation.isPending

  const catalog = catalogQuery.data
  const llmConfigured = catalog?.llmConfigured ?? false
  const awaitingApproval = session?.status === 'AWAITING_APPROVAL'
  const canChat = llmConfigured && !awaitingApproval && !busy

  return (
    <div>
      <div className="mb-6 flex flex-wrap items-start justify-between gap-3">
        <div>
          <h1 className="text-[22px] font-semibold tracking-tight text-white">Playground</h1>
          <p className="mt-1 max-w-3xl text-sm leading-relaxed text-slate-400">
            A reference agent running inside your workspace. Every tool call goes through the real Auctora gateway using
            a short-lived token bound to your message as its intent.
          </p>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          {activeAgents.length > 0 && (
            <select
              aria-label="Agent for new sessions"
              className="input h-9 w-auto min-w-40 text-[13px]"
              value={selectedAgentId}
              onChange={(e) => setSelectedAgentId(e.target.value)}
            >
              <option value="">Default agent</option>
              {activeAgents.map((a) => (
                <option key={a.id} value={a.id}>{a.name}</option>
              ))}
            </select>
          )}
          <Button
            variant="secondary"
            onClick={() => createSessionMutation.mutate()}
            loading={createSessionMutation.isPending}
          >
            <MessageSquarePlus className="h-4 w-4" /> New session
          </Button>
        </div>
      </div>

      <div className="grid gap-4 lg:grid-cols-[310px_minmax(0,1fr)]">
        {/* Left rail */}
        <div className="space-y-4">
          <Panel className="p-4">
            <div className="mb-1 flex items-center gap-2">
              <FlaskConical className="h-4 w-4 text-emerald-300" />
              <h2 className="text-sm font-semibold text-white">Scripted scenarios</h2>
            </div>
            <p className="mb-3 text-xs leading-relaxed text-slate-500">
              Deterministic, zero-key demos. Each runs through the real policy engine, Intent Guard and audit chain.
            </p>
            <div className="space-y-2">
              {(catalog?.scenarios ?? []).length === 0 && catalogQuery.isLoading && (
                <div className="space-y-2">
                  <Skeleton className="h-20" />
                  <Skeleton className="h-20" />
                  <Skeleton className="h-20" />
                </div>
              )}
              {catalog?.scenarios.map((scenario) => {
                const active = session?.scenario === scenario.id
                return (
                  <button
                    key={scenario.id}
                    type="button"
                    disabled={busy}
                    onClick={() => runScenarioMutation.mutate({ scenarioId: scenario.id, sessionId: activeId })}
                    className={`group block w-full cursor-pointer rounded-xl border px-3.5 py-3 text-left transition-all disabled:cursor-not-allowed disabled:opacity-60 ${
                      active
                        ? 'border-emerald-400/35 bg-emerald-400/[0.08]'
                        : 'border-white/[0.07] bg-white/[0.025] hover:border-white/15 hover:bg-white/[0.045]'
                    }`}
                  >
                    <div className="flex items-start justify-between gap-2">
                      <span className="text-[13px] font-medium leading-snug text-slate-100">{scenario.title}</span>
                      {runScenarioMutation.isPending && runScenarioMutation.variables?.scenarioId === scenario.id ? (
                        <RefreshCw className="mt-0.5 h-3.5 w-3.5 shrink-0 animate-spin text-emerald-300" />
                      ) : scenario.requiresApproval ? (
                        <Badge tone="amber" className="shrink-0">
                          approval
                        </Badge>
                      ) : (
                        <ChevronRight className="mt-0.5 h-3.5 w-3.5 shrink-0 text-slate-500 group-hover:text-slate-300" />
                      )}
                    </div>
                    <p className="mt-1 text-[12px] leading-relaxed text-slate-500">{scenario.description}</p>
                  </button>
                )
              })}
            </div>
            {catalogQuery.error && (
              <div className="mt-3">
                <Alert tone="rose">{errorMessage(catalogQuery.error)}</Alert>
              </div>
            )}
            {catalog && (
              <div className="mt-3 flex items-center gap-2 rounded-lg border border-white/[0.06] bg-black/20 px-2.5 py-2 text-[11.5px] text-slate-400">
                <Sparkles className="h-3.5 w-3.5 shrink-0 text-emerald-300" />
                {llmConfigured ? (
                  <span>
                    Live LLM configured — you can also chat freely below.{' '}
                    <Link to="/settings" className="text-emerald-300 hover:text-emerald-200">
                      Settings
                    </Link>
                  </span>
                ) : (
                  <span>
                    No LLM key — scripted scenarios work.{' '}
                    <Link to="/settings" className="text-emerald-300 hover:text-emerald-200">
                      Add a key
                    </Link>{' '}
                    for live chat.
                  </span>
                )}
              </div>
            )}
          </Panel>

          <Panel className="p-4">
            <div className="mb-3 flex items-center justify-between">
              <h2 className="text-sm font-semibold text-white">Sessions</h2>
              <span className="text-xs text-slate-500">{sessions.length}</span>
            </div>
            {sessions.length === 0 ? (
              <p className="text-xs leading-relaxed text-slate-500">
                No sessions yet. Pick a scenario or create a new session to get started.
              </p>
            ) : (
              <div className="space-y-1">
                {sessions.map((s) => {
                  const active = s.id === activeId
                  return (
                    <div
                      key={s.id}
                      className={`group flex items-center gap-1 rounded-lg border px-2 py-1.5 transition-colors ${
                        active ? 'border-emerald-400/25 bg-emerald-400/[0.07]' : 'border-transparent hover:bg-white/[0.04]'
                      }`}
                    >
                      <button
                        type="button"
                        onClick={() => setSelectedId(s.id)}
                        className="min-w-0 flex-1 cursor-pointer text-left"
                      >
                        <div className="truncate text-[12.5px] font-medium text-slate-200">{s.title}</div>
                        <div className="mt-0.5 flex items-center gap-2 text-[11px] text-slate-500">
                          <span
                            className={`inline-block h-1.5 w-1.5 rounded-full ${
                              s.status === 'AWAITING_APPROVAL'
                                ? 'bg-amber-400'
                                : s.status === 'COMPLETED'
                                  ? 'bg-emerald-400'
                                  : 'bg-slate-500'
                            }`}
                          />
                          {s.status.replace('_', ' ').toLowerCase()} · {relativeTime(s.updatedAt)}
                        </div>
                      </button>
                      <button
                        type="button"
                        title="Delete session"
                        aria-label="Delete session"
                        onClick={() => deleteMutation.mutate(s.id)}
                        className="cursor-pointer rounded p-1 text-slate-500 transition-colors hover:bg-white/[0.07] hover:text-rose-300 focus-visible:opacity-100 sm:opacity-0 sm:group-hover:opacity-100"
                      >
                        <Trash2 className="h-3.5 w-3.5" />
                      </button>
                    </div>
                  )
                })}
              </div>
            )}
          </Panel>
        </div>

        {/* Chat panel */}
        <Panel className="flex min-h-[620px] flex-col overflow-hidden lg:h-[calc(100vh-10.5rem)] lg:min-h-[560px]">
          {/* Header */}
          <div className="flex flex-wrap items-center gap-x-3 gap-y-2 border-b border-white/[0.07] px-4 py-3 sm:px-5">
            <div className="flex h-9 w-9 shrink-0 items-center justify-center rounded-xl bg-gradient-to-br from-emerald-400/25 to-sky-400/20 text-emerald-200 ring-1 ring-inset ring-emerald-400/25">
              <Bot className="h-4.5 w-4.5" strokeWidth={1.9} />
            </div>
            <div className="min-w-0 flex-1">
              <div className="flex items-center gap-2">
                <span className="truncate text-sm font-semibold text-white">
                  {session ? session.agentName ?? 'Agent' : 'Playground'}
                </span>
                <Badge tone="zinc">reference agent</Badge>
              </div>
              <div className="truncate text-xs text-slate-500">
                {session ? session.title : 'Select or start a scenario'}
                {activeScenario ? ` · ${activeScenario.title}` : ''}
              </div>
            </div>
            {session && (
              <div className="flex items-center gap-2">
                {session.status === 'AWAITING_APPROVAL' && <Badge tone="amber" dot>awaiting approval</Badge>}
                {session.status === 'COMPLETED' && <Badge tone="mint" dot>completed</Badge>}
                {session.status === 'NEW' && <Badge tone="zinc">new</Badge>}
              </div>
            )}
          </div>

          {/* Transcript */}
          <div className="min-h-0 flex-1 overflow-y-auto px-4 py-5 sm:px-6">
            {actionError && (
              <div className="mb-4">
                <Alert tone="rose">{actionError}</Alert>
              </div>
            )}

            {!activeId && (
              <div className="flex h-full flex-col items-center justify-center gap-3 py-10 text-center">
                <div className="flex h-12 w-12 items-center justify-center rounded-2xl bg-emerald-400/[0.08] text-emerald-300 ring-1 ring-inset ring-emerald-400/20">
                  <FlaskConical className="h-5 w-5" />
                </div>
                <div>
                  <div className="text-sm font-medium text-slate-200">Start with a scripted scenario</div>
                  <p className="mx-auto mt-1 max-w-sm text-[13px] leading-relaxed text-slate-500">
                    Try <span className="text-slate-300">"{escalationScenario?.title ?? 'a scripted scenario'}"</span> to
                    watch a call escalated to you by the Intent Guard - no API key needed.
                  </p>
                </div>
                <Button
                  variant="primary"
                  onClick={() =>
                    runScenarioMutation.mutate({
                      scenarioId: escalationScenario?.id ?? 'prompt-injection',
                      sessionId: activeId,
                    })
                  }
                  loading={runScenarioMutation.isPending}
                >
                  <ShieldAlert className="h-4 w-4" /> Run the prompt-injection demo
                </Button>
              </div>
            )}

            {activeId && sessionQuery.isLoading && !session && (
              <div className="space-y-3">
                <Skeleton className="ml-auto h-14 w-2/3" />
                <Skeleton className="h-24 w-5/6" />
                <Skeleton className="h-36 w-full" />
              </div>
            )}

            {activeId && session && session.entries.length === 0 && (
              <div className="flex h-full flex-col items-center justify-center gap-2 py-10 text-center">
                <div className="text-sm font-medium text-slate-300">This session is empty</div>
                <p className="max-w-sm text-[13px] leading-relaxed text-slate-500">
                  Pick a scripted scenario on the left, or ask the agent to do something in the message box below.
                </p>
              </div>
            )}

            {session && session.entries.length > 0 && (
              <div className="space-y-4">
                {session.entries.map((entry, index) => (
                  <EntryView
                    key={index}
                    entry={entry}
                    agentName={session.agentName ?? 'Agent'}
                    ws={ws}
                    sessionId={session.id}
                    pendingApprovalId={session.pendingApprovalId}
                    isAdmin={isAdmin}
                    onSession={storeSession}
                  />
                ))}
                {pendingId && !pendingEntryFound && (
                  <PendingApprovalCard
                    ws={ws}
                    sessionId={session.id}
                    approvalId={pendingId}
                    isAdmin={isAdmin}
                    onSession={storeSession}
                  />
                )}
              </div>
            )}
            <div ref={scrollEndRef} />
          </div>

          {/* Composer */}
          <div className="border-t border-white/[0.07] bg-black/20 px-4 py-3 sm:px-5">
            {!llmConfigured && (
              <div className="mb-2.5 flex items-center gap-2 text-[12px] text-slate-500">
                <Info className="h-3.5 w-3.5 shrink-0" />
                Live chat needs your own LLM key.{' '}
                <Link to="/settings" className="font-medium text-emerald-300 hover:text-emerald-200">
                  Add one in Settings
                </Link>{' '}
                — scripted scenarios above work without it.
              </div>
            )}
            {awaitingApproval && (
              <div className="mb-2.5 flex items-center gap-2 text-[12px] text-amber-300/90">
                <Clock3 className="h-3.5 w-3.5 shrink-0" />
                Paused — approve or deny the pending action above to continue this conversation.
              </div>
            )}
            <form
              onSubmit={(e) => {
                e.preventDefault()
                const text = input.trim()
                if (!text || !activeId || !canChat) return
                sendMutation.mutate(text)
              }}
              className="flex items-end gap-2"
            >
              <textarea
                value={input}
                onChange={(e) => setInput(e.target.value)}
                onKeyDown={(e) => {
                  if (e.key === 'Enter' && !e.shiftKey) {
                    e.preventDefault()
                    const text = input.trim()
                    if (text && activeId && canChat) sendMutation.mutate(text)
                  }
                }}
                rows={2}
                disabled={!activeId || !llmConfigured || awaitingApproval || sendMutation.isPending}
                placeholder={
                  !llmConfigured
                    ? 'Add an LLM key in Settings to chat with a live model…'
                    : awaitingApproval
                      ? 'Waiting for an approval decision…'
                      : 'Ask the agent to perform an action within your stated intent.'
                }
                className="input max-h-36 min-h-[52px] flex-1 resize-y"
              />
              <Button
                type="submit"
                variant="primary"
                className="h-[52px] px-4"
                loading={sendMutation.isPending}
                disabled={!canChat || !input.trim() || !activeId}
              >
                {!sendMutation.isPending && <Send className="h-4 w-4" />}
                <span className="hidden sm:inline">Send</span>
              </Button>
            </form>
          </div>
        </Panel>
      </div>
    </div>
  )
}

// ---------------------------------------------------------------------------- entries

function EntryView({
  entry,
  agentName,
  ws,
  sessionId,
  pendingApprovalId,
  isAdmin,
  onSession,
}: {
  entry: PlaygroundEntry
  agentName: string
  ws: string
  sessionId: string
  pendingApprovalId: string | null
  isAdmin: boolean
  onSession: (session: PlaygroundSession) => void
}) {
  const [showResult, setShowResult] = useState(false)

  if (entry.kind === 'message' && entry.role === 'user') {
    return (
      <div className="animate-fade-up flex items-start justify-end gap-2.5">
        <div className="max-w-[88%] rounded-2xl rounded-tr-md border border-emerald-400/20 bg-emerald-400/[0.09] px-4 py-2.5 text-[13.5px] leading-relaxed text-slate-100">
          {entry.content}
          {entry.ts && <div className="mt-1.5 text-right text-[10.5px] text-slate-500">{clockTime(entry.ts)}</div>}
        </div>
        <div className="mt-0.5 flex h-7 w-7 shrink-0 items-center justify-center rounded-lg bg-white/[0.06] text-slate-300 ring-1 ring-inset ring-white/10">
          <User className="h-3.5 w-3.5" />
        </div>
      </div>
    )
  }

  if (entry.kind === 'message') {
    return (
      <div className="animate-fade-up flex items-start gap-2.5">
        <div className="mt-0.5 flex h-7 w-7 shrink-0 items-center justify-center rounded-lg bg-gradient-to-br from-emerald-400/25 to-sky-400/20 text-emerald-200 ring-1 ring-inset ring-emerald-400/25">
          <Bot className="h-3.5 w-3.5" />
        </div>
        <div className="max-w-[88%]">
          <div className="mb-1 text-[11px] font-medium text-slate-500">
            {agentName}
            {entry.ts ? ` · ${clockTime(entry.ts)}` : ''}
          </div>
          <div className="rounded-2xl rounded-tl-md border border-white/[0.07] bg-white/[0.04] px-4 py-2.5 text-[13.5px] leading-relaxed whitespace-pre-wrap text-slate-200">
            {entry.content}
          </div>
        </div>
      </div>
    )
  }

  if (entry.kind === 'note') {
    return (
      <div className="animate-fade-up mx-auto max-w-[92%]">
        <div className="flex items-start gap-2.5 rounded-xl border border-amber-400/20 bg-amber-400/[0.06] px-3.5 py-2.5 text-[12.5px] leading-relaxed text-amber-100/90">
          <Info className="mt-0.5 h-3.5 w-3.5 shrink-0 text-amber-300" />
          <span>{entry.content}</span>
        </div>
      </div>
    )
  }

  if (entry.kind === 'approval') {
    return (
      <div className="animate-fade-up mx-auto max-w-[92%]">
        <div
          className={`flex items-start gap-2.5 rounded-xl border px-3.5 py-2.5 text-[12.5px] leading-relaxed ${
            entry.status === 'EXECUTED'
              ? 'border-emerald-400/25 bg-emerald-400/[0.07] text-emerald-100'
              : entry.status === 'DENIED' || entry.status === 'FAILED'
                ? 'border-rose-400/25 bg-rose-400/[0.07] text-rose-100'
                : 'border-white/10 bg-white/[0.04] text-slate-200'
          }`}
        >
          {entry.status === 'EXECUTED' ? (
            <CheckCircle2 className="mt-0.5 h-3.5 w-3.5 shrink-0 text-emerald-300" />
          ) : (
            <XCircle className="mt-0.5 h-3.5 w-3.5 shrink-0 opacity-80" />
          )}
          <div className="min-w-0 flex-1">
            <div className="flex flex-wrap items-center gap-2">
              <span className="font-semibold">Human decision</span>
              <StatusBadge status={entry.status} />
              {entry.ts && <span className="text-[11px] text-slate-500">{clockTime(entry.ts)}</span>}
            </div>
            <div className="mt-0.5 opacity-90">{entry.content}</div>
          </div>
        </div>
      </div>
    )
  }

  if (entry.kind === 'tool') {
    const decision = entry.decision
    const borderTone =
      decision === 'ALLOW'
        ? 'border-emerald-400/20'
        : decision === 'ASK'
          ? 'border-amber-400/25'
          : 'border-rose-400/25'
    const bgTone =
      decision === 'ALLOW'
        ? 'bg-emerald-400/[0.03]'
        : decision === 'ASK'
          ? 'bg-amber-400/[0.04]'
          : 'bg-rose-400/[0.04]'

    return (
      <div className="animate-fade-up ml-0 sm:ml-9">
        <div className={`rounded-2xl border ${borderTone} ${bgTone} p-3.5 sm:p-4`}>
          <div className="flex flex-wrap items-center gap-2">
            <span className="flex h-6.5 w-6.5 items-center justify-center rounded-lg bg-white/[0.06] text-slate-300 ring-1 ring-inset ring-white/10">
              <Wrench className="h-3.5 w-3.5" />
            </span>
            <span className="font-mono text-[12.5px] font-medium text-slate-100">{entry.tool}</span>
            <DecisionBadge decision={decision} />
            <span className="ml-auto flex items-center gap-2 text-[11px] text-slate-500">
              {entry.policyVersion != null && <span>policy v{entry.policyVersion}</span>}
              {entry.ts && <span>{clockTime(entry.ts)}</span>}
            </span>
          </div>

          {entry.reason && (
            <div className="mt-2.5 flex items-start gap-2 text-[13px] leading-relaxed">
              {decision === 'ALLOW' ? (
                <CheckCircle2 className="mt-0.5 h-3.5 w-3.5 shrink-0 text-emerald-300" />
              ) : decision === 'ASK' ? (
                <ShieldAlert className="mt-0.5 h-3.5 w-3.5 shrink-0 text-amber-300" />
              ) : (
                <XCircle className="mt-0.5 h-3.5 w-3.5 shrink-0 text-rose-300" />
              )}
              <span className={decision === 'DENY' ? 'text-rose-100/90' : decision === 'ASK' ? 'text-amber-100/90' : 'text-slate-300'}>
                {entry.reason}
              </span>
            </div>
          )}

          {entry.ruleName && (
            <div className="mt-1.5 pl-5.5 text-[11.5px] text-slate-500">
              Rule: <span className="text-slate-400">{entry.ruleName}</span>
            </div>
          )}

          {entry.intent && (
            <div
              className={`mt-3 rounded-xl border px-3 py-2.5 ${
                entry.intent.verdict === 'ALIGNED'
                  ? 'border-emerald-400/15 bg-emerald-400/[0.04]'
                  : 'border-amber-400/25 bg-amber-400/[0.07]'
              }`}
            >
              <div className="flex flex-wrap items-center gap-2">
                <Sparkles
                  className={`h-3.5 w-3.5 ${entry.intent.verdict === 'ALIGNED' ? 'text-emerald-300' : 'text-amber-300'}`}
                />
                <span className="text-[12px] font-semibold uppercase tracking-[0.08em] text-slate-200">Intent Guard</span>
                {entry.intent.verdict === 'ALIGNED' ? (
                  <Badge tone="mint">ALIGNED</Badge>
                ) : (
                  <Badge tone="amber">ESCALATED TO A HUMAN</Badge>
                )}
                <span className="text-[11px] text-slate-500">
                  {Math.round((entry.intent.confidence ?? 0) * 100)}% confidence ·{' '}
                  {entry.intent.engine === 'llm' ? 'LLM judge' : 'heuristic'} · {entry.intent.mode}
                </span>
              </div>
              <p className="mt-1.5 text-[12.5px] leading-relaxed text-slate-300">{entry.intent.reason}</p>
              {entry.intent.flags && entry.intent.flags.length > 0 && (
                <div className="mt-2 flex flex-wrap gap-1.5">
                  {entry.intent.flags.map((flag) => (
                    <span
                      key={flag}
                      className="rounded-md bg-black/25 px-1.5 py-0.5 font-mono text-[10.5px] text-amber-200/90 ring-1 ring-inset ring-amber-400/20"
                    >
                      {flag}
                    </span>
                  ))}
                </div>
              )}
              <div className="mt-1.5 text-[11px] text-slate-500">
                The Intent Guard only checks whether your stated intent covers this call. It can escalate or deny — it
                can never grant authority.
              </div>
            </div>
          )}

          {entry.args && Object.keys(entry.args).length > 0 && (
            <div className="mt-3">
              <div className="mb-1 text-[10.5px] font-semibold uppercase tracking-[0.1em] text-slate-500">Arguments</div>
              <JsonBlock value={entry.args} maxHeight="max-h-44" />
            </div>
          )}

          {decision === 'ALLOW' && entry.result !== undefined && entry.result !== null && (
            <div className="mt-3">
              <button
                type="button"
                onClick={() => setShowResult((v) => !v)}
                className="inline-flex cursor-pointer items-center gap-1.5 text-[12px] font-medium text-slate-300 hover:text-white"
              >
                {showResult ? <ChevronDown className="h-3.5 w-3.5" /> : <ChevronRight className="h-3.5 w-3.5" />}
                Tool result
              </button>
              {showResult && (
                <div className="mt-2">
                  <JsonBlock value={entry.result} maxHeight="max-h-56" />
                </div>
              )}
            </div>
          )}

          {decision === 'DENY' && (
            <div className="mt-3 text-[11.5px] leading-relaxed text-slate-500">
              Blocked before any credential was brokered or any external system was touched. No approval request was
              created — deterministic DENY is final.
            </div>
          )}

          {entry.auditId && (
            <div className="mt-3 flex flex-wrap items-center gap-2 text-[11px] text-slate-500">
              <span>
                Receipt <span className="font-mono text-slate-400">{entry.auditId}</span>
              </span>
              <Link to="/audit" className="text-emerald-300/80 hover:text-emerald-200">
                View in audit log →
              </Link>
            </div>
          )}

          {entry.decision === 'ASK' && entry.approvalId && entry.approvalId === pendingApprovalId && (
            <div className="mt-3">
              <PendingApprovalCard
                ws={ws}
                sessionId={sessionId}
                approvalId={entry.approvalId}
                isAdmin={isAdmin}
                onSession={onSession}
              />
            </div>
          )}

          {entry.decision === 'ASK' && entry.approvalId && entry.approvalId !== pendingApprovalId && (
            <div className="mt-3 text-[11.5px] text-slate-500">
              Approval request <span className="font-mono text-slate-400">{entry.approvalId}</span> was created for this
              action.
            </div>
          )}
        </div>
      </div>
    )
  }

  return null
}

// ---------------------------------------------------------------------------- pending approval

function PendingApprovalCard({
  ws,
  sessionId,
  approvalId,
  isAdmin,
  onSession,
}: {
  ws: string
  sessionId: string
  approvalId: string
  isAdmin: boolean
  onSession: (session: PlaygroundSession) => void
}) {
  const queryClient = useQueryClient()
  const [note, setNote] = useState('')
  const [error, setError] = useState<string | null>(null)

  const approvalQuery = useQuery({
    queryKey: ['approval', ws, approvalId],
    queryFn: () => api<Approval>(`/api/workspaces/${ws}/approvals/${approvalId}`),
    refetchInterval: (q) => {
      const d = q.state.data as Approval | undefined
      return d && d.status === 'PENDING' ? 3000 : false
    },
  })

  const approval = approvalQuery.data
  const isPending = approval?.status === 'PENDING'
  const remaining = secondsUntil(approval?.expiresAt)
  useNow(isPending)

  const finish = (next: PlaygroundSession) => {
    setError(null)
    onSession(next)
    void queryClient.invalidateQueries({ queryKey: ['approval', ws, approvalId] })
  }

  const decideMutation = useMutation({
    mutationFn: (approve: boolean) =>
      api<PlaygroundSession>(`/api/workspaces/${ws}/playground/sessions/${sessionId}/decision`, {
        body: { approve, note: note.trim() || undefined },
      }),
    onMutate: () => setError(null),
    onSuccess: finish,
    onError: (err) => {
      setError(errorMessage(err))
      void queryClient.invalidateQueries({ queryKey: ['approval', ws, approvalId] })
    },
  })

  const resumeMutation = useMutation({
    mutationFn: () =>
      api<PlaygroundSession>(`/api/workspaces/${ws}/playground/sessions/${sessionId}/resume`, { method: 'POST' }),
    onMutate: () => setError(null),
    onSuccess: finish,
    onError: (err) => {
      setError(errorMessage(err))
      void queryClient.invalidateQueries({ queryKey: ['approval', ws, approvalId] })
      void queryClient.invalidateQueries({ queryKey: wsKey(ws, 'session', sessionId) })
    },
  })

  // Once the session is resumed after a decision, this card unmounts.
  const canResume = approval && !isPending && !resumeMutation.isPending
  const remainingNow = approval ? Math.max(0, Math.floor((new Date(approval.expiresAt).getTime() - Date.now()) / 1000)) : remaining

  return (
    <div className="rounded-xl border border-amber-400/30 bg-[#151107]/95 p-3.5 shadow-[0_16px_40px_-24px_rgba(251,191,36,0.5)]">
      <div className="flex flex-wrap items-center gap-2">
        <ShieldAlert className="h-4 w-4 text-amber-300" />
        <span className="text-[13px] font-semibold text-amber-100">
          {isPending ? 'Approval required before this action can run' : `Approval ${approval?.status?.toLowerCase() ?? ''}`}
        </span>
        {approval && <StatusBadge status={approval.status} />}
        {isPending && (
          <span className="ml-auto inline-flex items-center gap-1 font-mono text-[11px] text-amber-200/80">
            <Clock3 className="h-3 w-3" /> expires in {countdown(remainingNow)}
          </span>
        )}
      </div>

      {approvalQuery.isLoading && <div className="mt-3 text-xs text-slate-500">Loading approval request…</div>}

      {approval && (
        <>
          <div className="mt-2.5 grid gap-2 text-[12.5px] sm:grid-cols-2">
            <div className="rounded-lg bg-black/25 px-3 py-2 ring-1 ring-inset ring-white/[0.06]">
              <div className="text-[10.5px] font-semibold uppercase tracking-[0.1em] text-slate-500">Exact action</div>
              <div className="mt-1 font-mono text-[12px] text-slate-200">{approval.toolName}</div>
              <div className="mt-1 font-mono text-[11.5px] text-slate-400">{JSON.stringify(approval.args)}</div>
            </div>
            <div className="rounded-lg bg-black/25 px-3 py-2 ring-1 ring-inset ring-white/[0.06]">
              <div className="text-[10.5px] font-semibold uppercase tracking-[0.1em] text-slate-500">Your stated intent</div>
              <div className="mt-1 line-clamp-3 text-[12px] leading-relaxed text-slate-300">“{approval.intentText}”</div>
            </div>
          </div>

          {approval.intentReason && (
            <p className="mt-2.5 text-[12px] leading-relaxed text-amber-100/80">
              <span className="font-medium text-amber-200">Why it was flagged:</span> {approval.intentReason}
            </p>
          )}

          {isPending && (
            <>
              {isAdmin ? (
                <>
                  <div className="mt-3">
                    <label className="label" htmlFor={`note-${approvalId}`}>
                      Decision note (optional, recorded in the audit log)
                    </label>
                    <input
                      id={`note-${approvalId}`}
                      className="input"
                      placeholder="e.g. Customer confirmed by phone; one-time exception"
                      value={note}
                      onChange={(e) => setNote(e.target.value)}
                      maxLength={600}
                      disabled={decideMutation.isPending}
                    />
                  </div>
                  <div className="mt-3 flex flex-wrap items-center gap-2">
                    <Button
                      variant="success"
                      loading={decideMutation.isPending && decideMutation.variables === true}
                      disabled={decideMutation.isPending || remainingNow <= 0}
                      onClick={() => decideMutation.mutate(true)}
                    >
                      <CheckCircle2 className="h-4 w-4" /> Approve &amp; execute once
                    </Button>
                    <Button
                      variant="danger"
                      loading={decideMutation.isPending && decideMutation.variables === false}
                      disabled={decideMutation.isPending}
                      onClick={() => decideMutation.mutate(false)}
                    >
                      <XCircle className="h-4 w-4" /> Deny
                    </Button>
                    <span className="text-[11.5px] text-slate-500">
                      Approving re-validates the agent, token, policy and limits first.
                    </span>
                  </div>
                </>
              ) : (
                <div className="mt-3 rounded-lg border border-white/[0.07] bg-white/[0.03] px-3 py-2 text-[12.5px] text-slate-400">
                  Only workspace admins can approve or deny this action. Ask an admin to review it in Approvals.
                </div>
              )}
            </>
          )}

          {canResume && (
            <div className="mt-3 flex flex-wrap items-center gap-2">
              <Button variant="primary" size="sm" loading={resumeMutation.isPending} onClick={() => resumeMutation.mutate()}>
                <RefreshCw className="h-3.5 w-3.5" /> Continue conversation
              </Button>
              <span className="text-[11.5px] text-slate-500">
                {approval?.status === 'EXECUTED'
                  ? 'This action was approved and executed. Continue to fold the result into the conversation.'
                  : 'This request was decided elsewhere. Continue to fold the outcome into the conversation.'}
              </span>
            </div>
          )}

          {approval.decidedByName && !isPending && (
            <div className="mt-2 text-[11.5px] text-slate-500">
              Decided by {approval.decidedByName} · {absoluteTime(approval.decidedAt)}
              {approval.decisionNote ? ` · “${approval.decisionNote}”` : ''}
            </div>
          )}
          {!isPending && approval.result != null && approval.status === 'EXECUTED' && (
            <details className="mt-2">
              <summary className="cursor-pointer text-[12px] text-slate-400 hover:text-slate-200">Execution result</summary>
              <div className="mt-1.5">
                <JsonBlock value={approval.result} maxHeight="max-h-44" />
              </div>
            </details>
          )}
        </>
      )}

      {error && (
        <div className="mt-3">
          <Alert tone="rose">{error}</Alert>
        </div>
      )}
    </div>
  )
}
