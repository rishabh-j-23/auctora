import { useCallback, useEffect, useMemo, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import {
  Beaker,
  CheckCircle2,
  Clock3,
  History,
  Plus,
  Save,
  SlidersHorizontal,
  Trash2,
} from 'lucide-react'
import type { PolicyDraft } from '@auctora/sdk'
import { api, errorMessage } from '../lib/api'
import { useAuth, useWorkspaceId } from '../lib/auth'
import { relativeTime } from '../lib/format'
import type { Policy, PolicyRule, PolicyTestResult, Tool } from '../lib/types'
import { CopilotPanel, ShadowPanel } from './PolicyAssist'
import {
  Alert,
  Badge,
  Button,
  DecisionBadge,
  JsonBlock,
  PageHeader,
  Panel,
  Skeleton,
  Toggle,
} from '../components/ui'

type Effect = 'ALLOW' | 'ASK' | 'DENY'

interface RuleDraft {
  key: string
  id: string
  name: string
  effect: Effect
  tools: string[]
  conditionsText: string
}

interface Draft {
  name: string
  requireIntentCheck: boolean
  maxActionsPerDay: number
  maxDailyAmount: number
  rules: RuleDraft[]
}

/** Builds sample arguments from a tool's input schema instead of hardcoding demo data. */
function sampleArgs(tool?: Tool): string {
  const schema = tool?.inputSchema as { properties?: Record<string, { type?: string }> } | undefined
  const out: Record<string, unknown> = {}
  for (const [key, prop] of Object.entries(schema?.properties ?? {})) {
    if (prop.type === 'number' || prop.type === 'integer') out[key] = 10
    else if (prop.type === 'boolean') out[key] = true
    else out[key] = `<${key}>`
  }
  return JSON.stringify(out, null, 2)
}

let keyCounter = 0
function nextKey() {
  keyCounter += 1
  return `r-${keyCounter}`
}

function toDraft(p: Policy | PolicyDraft): Draft {
  const rules = (p.rules ?? []) as ReadonlyArray<{
    id?: string; name: string; effect: string; tools?: string[]; conditions?: string[]
  }>
  return {
    name: p.name,
    requireIntentCheck: p.requireIntentCheck ?? false,
    maxActionsPerDay: p.maxActionsPerDay ?? 0,
    maxDailyAmount: p.maxDailyAmount ?? 0,
    rules: rules.map((r) => ({
      key: nextKey(),
      id: r.id ?? '',
      name: r.name,
      effect: (['ALLOW', 'ASK', 'DENY'].includes(r.effect) ? r.effect : 'ASK') as Effect,
      tools: [...(r.tools ?? [])],
      conditionsText: (r.conditions ?? []).join('\n'),
    })),
  }
}

function serializeRules(rules: RuleDraft[]): PolicyRule[] {
  return rules.map((r) => ({
    id: r.id || undefined,
    name: r.name.trim(),
    effect: r.effect,
    tools: r.tools,
    conditions: r.conditionsText
      .split('\n')
      .map((c) => c.trim())
      .filter(Boolean),
  }))
}

export default function PolicyPage() {
  const ws = useWorkspaceId()
  const { isAdmin } = useAuth()
  const [savedMessage, setSavedMessage] = useState<string | null>(null)
  const [copilotDraft, setCopilotDraft] = useState<PolicyDraft | null>(null)
  const [draftVersion, setDraftVersion] = useState(0)
  const [editorDraft, setEditorDraft] = useState<PolicyDraft | null>(null)
  const handleEditorDraft = useCallback((draft: PolicyDraft) => setEditorDraft(draft), [])

  const policyQuery = useQuery({
    queryKey: ['policy', ws],
    queryFn: () => api<Policy>(`/api/workspaces/${ws}/policy`),
  })
  const historyQuery = useQuery({
    queryKey: ['policies', ws],
    queryFn: () => api<Policy[]>(`/api/workspaces/${ws}/policies`),
  })
  const toolsQuery = useQuery({
    queryKey: ['tools', ws],
    queryFn: () => api<Tool[]>(`/api/workspaces/${ws}/tools`),
  })

  const policy = policyQuery.data
  const tools = useMemo(() => toolsQuery.data ?? [], [toolsQuery.data])
  const history = historyQuery.data ?? []

  return (
    <div>
      <PageHeader
        title="Policy"
        description="Deterministic, default-deny rules evaluated in front of every tool call. DENY beats ASK, which beats ALLOW. Publishing saves a new immutable version; the full history stays queryable."
        actions={
          policy ? (
            <div className="flex items-center gap-2">
              <Badge tone="mint" dot>
                Active · version {policy.version}
              </Badge>
              {!isAdmin && <Badge tone="zinc">Read-only · admins publish</Badge>}
            </div>
          ) : undefined
        }
      />

      {savedMessage && (
        <div className="mb-4">
          <Alert tone="mint">
            <div className="flex items-start gap-2">
              <CheckCircle2 className="mt-0.5 h-4 w-4 shrink-0" />
              <span>{savedMessage}</span>
            </div>
          </Alert>
        </div>
      )}

      {policyQuery.isLoading && (
        <div className="grid gap-4 lg:grid-cols-3">
          <Skeleton className="h-[520px] lg:col-span-2" />
          <Skeleton className="h-[420px]" />
        </div>
      )}
      {policyQuery.error && <Alert tone="rose">{errorMessage(policyQuery.error)}</Alert>}
      {policyQuery.data && (
        <PolicyEditor
          key={`${policyQuery.data.id}:${policyQuery.data.version}:${draftVersion}`}
          ws={ws}
          policy={policyQuery.data}
          tools={tools}
          isAdmin={isAdmin}
          initialDraft={copilotDraft ?? undefined}
          onDraftChange={handleEditorDraft}
          onSaved={(message) => {
            setCopilotDraft(null)
            setSavedMessage(message)
          }}
        />
      )}

      <div className="mt-4 grid gap-4 lg:grid-cols-2">
        <CopilotPanel ws={ws} isAdmin={isAdmin} onApply={(draft) => {
          setCopilotDraft(draft)
          setDraftVersion((v) => v + 1)
        }} />
        <ShadowPanel ws={ws} isAdmin={isAdmin} draft={editorDraft} />
      </div>

      {history.length > 0 && (
        <Panel className="mt-4 p-5">
          <div className="mb-3 flex items-center gap-2">
            <History className="h-4 w-4 text-violet-300" />
            <h2 className="text-sm font-semibold text-white">Version history</h2>
          </div>
          <ol className="space-y-2">
            {history.map((h) => (
              <li
                key={h.id}
                className={`flex flex-wrap items-center gap-x-3 gap-y-1 rounded-xl border px-3.5 py-2.5 text-[13px] ${
                  h.active ? 'border-emerald-400/25 bg-emerald-400/[0.05]' : 'border-white/[0.06] bg-white/[0.02]'
                }`}
              >
                <span className="font-mono text-xs text-slate-400">v{h.version}</span>
                <span className="font-medium text-slate-200">{h.name}</span>
                {h.active && <Badge tone="mint">active</Badge>}
                <span className="text-xs text-slate-500">
                  {h.rules.length} rule{h.rules.length === 1 ? '' : 's'} · intent check {h.requireIntentCheck ? 'on' : 'off'} ·{' '}
                  {h.maxActionsPerDay} actions/day · ${h.maxDailyAmount}/day
                </span>
                <span className="ml-auto inline-flex items-center gap-1 text-xs text-slate-500">
                  <Clock3 className="h-3 w-3" /> {relativeTime(h.createdAt)}
                </span>
              </li>
            ))}
          </ol>
        </Panel>
      )}
    </div>
  )
}

function PolicyEditor({
  ws,
  policy,
  tools,
  isAdmin,
  initialDraft,
  onDraftChange,
  onSaved,
}: {
  ws: string
  policy: Policy
  tools: Tool[]
  isAdmin: boolean
  initialDraft?: PolicyDraft
  onDraftChange?: (draft: PolicyDraft) => void
  onSaved: (message: string) => void
}) {
  const queryClient = useQueryClient()
  const [draft, setDraft] = useState<Draft>(() => toDraft(initialDraft ?? policy))
  const [saveError, setSaveError] = useState<string | null>(null)
  useEffect(() => {
    onDraftChange?.({
      name: draft.name.trim() || 'Draft',
      requireIntentCheck: draft.requireIntentCheck,
      maxActionsPerDay: Number(draft.maxActionsPerDay) || 0,
      maxDailyAmount: Number(draft.maxDailyAmount) || 0,
      rules: serializeRules(draft.rules) as PolicyDraft['rules'],
    })
  }, [draft, onDraftChange])

  const [testTool, setTestTool] = useState('')
  const [testArgs, setTestArgs] = useState('{}')
  useEffect(() => {
    if (testTool || tools.length === 0) return
    const first = tools.find((t) => t.enabled) ?? tools[0]
    setTestTool(first.name)
    setTestArgs(sampleArgs(first))
  }, [tools, testTool])
  const [testError, setTestError] = useState<string | null>(null)
  const [testResult, setTestResult] = useState<PolicyTestResult | null>(null)

  const comparable = (d: Draft) =>
    JSON.stringify({
      name: d.name,
      requireIntentCheck: d.requireIntentCheck,
      maxActionsPerDay: Number(d.maxActionsPerDay) || 0,
      maxDailyAmount: Number(d.maxDailyAmount) || 0,
      rules: serializeRules(d.rules).map((r) => ({
        name: r.name,
        effect: r.effect,
        tools: r.tools,
        conditions: r.conditions,
      })),
    })
  const dirty = comparable(toDraft(policy)) !== comparable(draft)

  const updateRule = (key: string, patch: Partial<RuleDraft>) => {
    setDraft((d) => ({ ...d, rules: d.rules.map((r) => (r.key === key ? { ...r, ...patch } : r)) }))
  }

  const addRule = () => {
    setDraft((d) => ({
      ...d,
      rules: [
        ...d.rules,
        { key: nextKey(), id: '', name: 'New rule', effect: 'ASK', tools: [], conditionsText: '' },
      ],
    }))
  }

  const removeRule = (key: string) => {
    setDraft((d) => ({ ...d, rules: d.rules.filter((r) => r.key !== key) }))
  }

  const toggleTool = (key: string, toolName: string) => {
    setDraft((d) => ({
      ...d,
      rules: d.rules.map((r) => {
        if (r.key !== key) return r
        const has = r.tools.includes(toolName)
        return { ...r, tools: has ? r.tools.filter((t) => t !== toolName) : [...r.tools, toolName] }
      }),
    }))
  }

  const saveMutation = useMutation({
    mutationFn: () =>
      api<Policy>(`/api/workspaces/${ws}/policy`, {
        method: 'PUT',
        body: {
          name: draft.name.trim(),
          requireIntentCheck: draft.requireIntentCheck,
          maxActionsPerDay: Number(draft.maxActionsPerDay) || 0,
          maxDailyAmount: Number(draft.maxDailyAmount) || 0,
          rules: serializeRules(draft.rules),
        },
      }),
    onMutate: () => setSaveError(null),
    onSuccess: (saved) => {
      queryClient.setQueryData(['policy', ws], saved)
      void queryClient.invalidateQueries({ queryKey: ['policies', ws] })
      void queryClient.invalidateQueries({ queryKey: ['overview', ws] })
      void queryClient.invalidateQueries({ queryKey: ['audit', ws] })
      onSaved(
        `Published version ${saved.version} of “${saved.name}”. New gateway calls use it immediately; in-flight approval requests keep the policy version they were snapshotted under.`,
      )
    },
    onError: (err) => setSaveError(errorMessage(err)),
  })

  const testMutation = useMutation({
    mutationFn: async () => {
      let parsedArgs: unknown
      try {
        parsedArgs = testArgs.trim() ? JSON.parse(testArgs) : {}
      } catch {
        throw new Error('Arguments must be valid JSON.')
      }
      if (parsedArgs === null || typeof parsedArgs !== 'object' || Array.isArray(parsedArgs)) {
        throw new Error('Arguments must be a JSON object, e.g. {"amount": 90}.')
      }
      return api<PolicyTestResult>(`/api/workspaces/${ws}/policy/test`, {
        body: {
          tool: testTool,
          args: parsedArgs,
          name: draft.name.trim() || 'Draft',
          requireIntentCheck: draft.requireIntentCheck,
          maxActionsPerDay: Number(draft.maxActionsPerDay) || 0,
          maxDailyAmount: Number(draft.maxDailyAmount) || 0,
          rules: serializeRules(draft.rules),
        },
      })
    },
    onMutate: () => {
      setTestError(null)
      setTestResult(null)
    },
    onSuccess: (result) => setTestResult(result),
    onError: (err) => setTestError(errorMessage(err)),
  })

  return (
    <div className="grid gap-4 lg:grid-cols-[minmax(0,1fr)_360px]">
      {/* Editor */}
      <div className="space-y-4">
        <Panel className="p-5">
          <div className="mb-4 flex items-center gap-2">
            <SlidersHorizontal className="h-4 w-4 text-violet-300" />
            <h2 className="text-sm font-semibold text-white">Policy settings</h2>
          </div>
          <div className="grid gap-4 sm:grid-cols-2">
            <div className="sm:col-span-2">
              <label className="label" htmlFor="policy-name">
                Policy name
              </label>
              <input
                id="policy-name"
                className="input"
                value={draft.name}
                disabled={!isAdmin}
                onChange={(e) => setDraft((d) => ({ ...d, name: e.target.value }))}
                maxLength={120}
              />
            </div>
            <div>
              <label className="label" htmlFor="max-actions">
                Max actions per day (workspace)
              </label>
              <input
                id="max-actions"
                className="input font-mono"
                type="number"
                min={1}
                value={draft.maxActionsPerDay}
                disabled={!isAdmin}
                onChange={(e) => setDraft((d) => ({ ...d, maxActionsPerDay: Number(e.target.value) }))}
              />
            </div>
            <div>
              <label className="label" htmlFor="max-amount">
                Max spend per day (USD, workspace)
              </label>
              <input
                id="max-amount"
                className="input font-mono"
                type="number"
                min={0}
                step="1"
                value={draft.maxDailyAmount}
                disabled={!isAdmin}
                onChange={(e) => setDraft((d) => ({ ...d, maxDailyAmount: Number(e.target.value) }))}
              />
            </div>
          </div>

          <div className="mt-4 flex items-start gap-3 rounded-xl border border-violet-400/20 bg-violet-400/[0.05] p-3.5">
            <div className="mt-0.5">
              <Toggle
                checked={draft.requireIntentCheck}
                disabled={!isAdmin}
                label="Require intent check"
                onChange={(next) => setDraft((d) => ({ ...d, requireIntentCheck: next }))}
              />
            </div>
            <div className="min-w-0">
              <div className="text-[13px] font-medium text-slate-100">Require Intent Guard on write tools</div>
              <p className="mt-0.5 text-[12.5px] leading-relaxed text-slate-400">
                After a WRITE tool is deterministically allowed (and limits pass), the Intent Guard checks whether the
                human&apos;s stated intent actually covers this exact call. It can only escalate to a human approval
                (ASK) or leave the call alone — it never grants authority.
              </p>
            </div>
          </div>
        </Panel>

        <div className="flex items-center justify-between px-1">
          <div>
            <h2 className="text-sm font-semibold text-white">Rules</h2>
            <p className="mt-0.5 text-xs text-slate-500">
              First matching rule per effect wins; DENY &gt; ASK &gt; ALLOW. No match means default DENY. A rule with no
              tools selected applies to every tool.
            </p>
          </div>
          {isAdmin && (
            <Button variant="secondary" size="sm" onClick={addRule}>
              <Plus className="h-3.5 w-3.5" /> Add rule
            </Button>
          )}
        </div>

        <div className="space-y-3">
          {draft.rules.map((rule, index) => (
            <RuleCard
              key={rule.key}
              index={index}
              rule={rule}
              tools={tools}
              disabled={!isAdmin}
              onChange={(patch) => updateRule(rule.key, patch)}
              onToggleTool={(toolName) => toggleTool(rule.key, toolName)}
              onRemove={() => removeRule(rule.key)}
            />
          ))}
          {draft.rules.length === 0 && (
            <Panel className="p-6 text-center text-sm text-slate-500">
              No rules yet — every call would be denied by default.
            </Panel>
          )}
        </div>

        {saveError && <Alert tone="rose">{saveError}</Alert>}

        {isAdmin ? (
          <div className="sticky bottom-4 z-10 flex flex-wrap items-center justify-between gap-3 rounded-2xl border border-white/10 bg-[#0d1119]/95 px-4 py-3 shadow-2xl shadow-black/50 backdrop-blur">
            <div className="text-[12.5px] text-slate-400">
              {dirty ? (
                <>
                  You have unsaved changes. Publishing creates{' '}
                  <span className="font-medium text-slate-200">version {policy.version + 1}</span> and keeps version{' '}
                  {policy.version} in history.
                </>
              ) : (
                <>Editing version {policy.version}. No unsaved changes.</>
              )}
            </div>
            <div className="flex items-center gap-2">
              <Button variant="ghost" size="sm" onClick={() => setDraft(toDraft(policy))} disabled={!dirty || saveMutation.isPending}>
                Discard
              </Button>
              <Button
                variant="primary"
                loading={saveMutation.isPending}
                disabled={!dirty || saveMutation.isPending}
                onClick={() => saveMutation.mutate()}
              >
                <Save className="h-4 w-4" /> Publish version {policy.version + 1}
              </Button>
            </div>
          </div>
        ) : (
          <Alert tone="zinc">You are viewing the active policy read-only. Only workspace admins can publish changes.</Alert>
        )}
      </div>

      {/* Side rail */}
      <div className="space-y-4">
        <Panel className="p-5">
          <div className="mb-1 flex items-center gap-2">
            <Beaker className="h-4 w-4 text-emerald-300" />
            <h2 className="text-sm font-semibold text-white">Dry run</h2>
          </div>
          <p className="mb-4 text-xs leading-relaxed text-slate-500">
            Evaluates the rules currently in the editor (including unsaved edits). Nothing is executed, counted or
            audited.
          </p>
          <div className="space-y-3">
            <div>
              <label className="label" htmlFor="test-tool">
                Tool
              </label>
              <select
                id="test-tool"
                className="input"
                value={testTool}
                onChange={(e) => {
                  const name = e.target.value
                  setTestTool(name)
                  setTestArgs(sampleArgs(tools.find((t) => t.name === name)))
                }}
              >
                {(tools.length > 0 ? tools.map((t) => t.name) : [testTool]).map((name) => (
                  <option key={name} value={name}>
                    {name}
                  </option>
                ))}
              </select>
            </div>
            <div>
              <label className="label" htmlFor="test-args">
                Arguments (JSON)
              </label>
              <textarea
                id="test-args"
                className="input min-h-28 font-mono text-[12px]"
                value={testArgs}
                onChange={(e) => setTestArgs(e.target.value)}
                spellCheck={false}
              />
            </div>
            <Button
              variant="primary"
              className="w-full"
              loading={testMutation.isPending}
              onClick={() => testMutation.mutate()}
            >
              <Beaker className="h-4 w-4" /> Evaluate against draft policy
            </Button>
            {testError && <Alert tone="rose">{testError}</Alert>}
            {testResult && (
              <div className="animate-fade-up space-y-2.5 rounded-xl border border-white/[0.08] bg-black/25 p-3.5">
                <div className="flex items-center gap-2">
                  <DecisionBadge decision={testResult.effect} />
                  <span className="text-[12.5px] text-slate-400">
                    {testResult.effect === 'ALLOW'
                      ? 'The call would proceed (subject to limits and the Intent Guard).'
                      : testResult.effect === 'ASK'
                        ? 'A human approval would be required.'
                        : 'The call would be blocked.'}
                  </span>
                </div>
                <div className="text-[13px] text-slate-200">{testResult.reason}</div>
                {testResult.ruleName && (
                  <div className="text-[11.5px] text-slate-500">
                    Matched rule: <span className="text-slate-300">{testResult.ruleName}</span>
                    {testResult.ruleId ? ` (${testResult.ruleId})` : ''}
                  </div>
                )}
                {testResult.intentCheckApplies && (
                  <div className="rounded-lg border border-violet-400/20 bg-violet-400/[0.06] px-2.5 py-2 text-[12px] leading-relaxed text-violet-100/90">
                    Because the deterministic result is ALLOW, the Intent Guard would check this write call next. It can
                    escalate to an approval or deny — it can never grant authority.
                  </div>
                )}
                {testResult.notes && testResult.notes.length > 0 && (
                  <ul className="list-disc space-y-1 pl-4 text-[11.5px] leading-relaxed text-slate-500">
                    {testResult.notes.map((n) => (
                      <li key={n}>{n}</li>
                    ))}
                  </ul>
                )}
              </div>
            )}
          </div>
        </Panel>

        <Panel className="p-5">
          <h2 className="mb-2 text-sm font-semibold text-white">Condition syntax</h2>
          <p className="mb-3 text-[12.5px] leading-relaxed text-slate-400">
            Conditions are SpEL expressions. All conditions on a rule must be true for it to match. A condition that
            errors for a call (for example, a missing argument) counts as not matched.
          </p>
          <JsonBlock
            maxHeight=""
            value={`# every condition on the rule must be true\nargs.amount <= 100\nargs.amount > 100 && args.amount <= 500\nargs.orderId == '<ORDER_ID>'\ntool.name == '<TOOL_NAME>'`}
            className="whitespace-pre-wrap"
          />
          <p className="mt-3 text-[12px] leading-relaxed text-slate-500">
            Available variables: <code className="font-mono text-slate-300">args</code> (tool arguments),{' '}
            <code className="font-mono text-slate-300">tool.name</code>,{' '}
            <code className="font-mono text-slate-300">actor.agentId</code>,{' '}
            <code className="font-mono text-slate-300">actor.agentName</code>,{' '}
            <code className="font-mono text-slate-300">principal.userId</code>. Rules cannot call methods or read other
            state.
          </p>
        </Panel>
      </div>
    </div>
  )
}

function RuleCard({
  index,
  rule,
  tools,
  disabled,
  onChange,
  onToggleTool,
  onRemove,
}: {
  index: number
  rule: RuleDraft
  tools: Tool[]
  disabled: boolean
  onChange: (patch: Partial<RuleDraft>) => void
  onToggleTool: (toolName: string) => void
  onRemove: () => void
}) {
  const accent =
    rule.effect === 'ALLOW'
      ? 'border-l-emerald-400/70'
      : rule.effect === 'ASK'
        ? 'border-l-amber-400/70'
        : 'border-l-rose-400/70'

  const effectOptions: { value: Effect; active: string; idle: string }[] = [
    { value: 'ALLOW', active: 'bg-emerald-400/15 text-emerald-200 ring-1 ring-inset ring-emerald-400/30', idle: 'text-slate-400 hover:text-slate-200' },
    { value: 'ASK', active: 'bg-amber-400/15 text-amber-200 ring-1 ring-inset ring-amber-400/30', idle: 'text-slate-400 hover:text-slate-200' },
    { value: 'DENY', active: 'bg-rose-400/15 text-rose-200 ring-1 ring-inset ring-rose-400/30', idle: 'text-slate-400 hover:text-slate-200' },
  ]

  return (
    <Panel className={`border-l-2 ${accent} p-4`}>
      <div className="flex flex-wrap items-start gap-2.5">
        <span className="mt-1.5 w-5 shrink-0 font-mono text-[11px] text-slate-500">{String(index + 1).padStart(2, '0')}</span>
        <div className="min-w-0 flex-1">
          <input
            className="input font-medium"
            value={rule.name}
            disabled={disabled}
            placeholder="Rule name"
            onChange={(e) => onChange({ name: e.target.value })}
            maxLength={120}
            aria-label={`Rule ${index + 1} name`}
          />
        </div>
        <div className="inline-flex shrink-0 rounded-lg border border-white/[0.07] bg-black/20 p-0.75">
          {effectOptions.map((opt) => (
            <button
              key={opt.value}
              type="button"
              disabled={disabled}
              onClick={() => onChange({ effect: opt.value })}
              className={`cursor-pointer rounded-md px-2.5 py-1 text-[11.5px] font-semibold tracking-wide transition-colors disabled:cursor-not-allowed ${
                rule.effect === opt.value ? opt.active : opt.idle
              }`}
            >
              {opt.value}
            </button>
          ))}
        </div>
        {!disabled && (
          <button
            type="button"
            onClick={onRemove}
            title="Remove rule"
            aria-label="Remove rule"
            className="mt-1.5 cursor-pointer rounded-lg p-1 text-slate-500 transition-colors hover:bg-white/[0.06] hover:text-rose-300"
          >
            <Trash2 className="h-3.5 w-3.5" />
          </button>
        )}
      </div>

      <div className="mt-3 pl-7.5">
        <div className="label">Tools</div>
        <div className="flex flex-wrap gap-1.5">
          {tools.map((t) => {
            const selected = rule.tools.includes(t.name)
            return (
              <button
                key={t.name}
                type="button"
                disabled={disabled}
                onClick={() => onToggleTool(t.name)}
                className={`cursor-pointer rounded-lg px-2 py-1 font-mono text-[11px] transition-colors disabled:cursor-not-allowed ${
                  selected
                    ? t.category === 'WRITE'
                      ? 'bg-amber-400/15 text-amber-200 ring-1 ring-inset ring-amber-400/30'
                      : 'bg-sky-400/15 text-sky-200 ring-1 ring-inset ring-sky-400/30'
                    : 'bg-white/[0.03] text-slate-500 ring-1 ring-inset ring-white/[0.07] hover:text-slate-300'
                }`}
              >
                {t.name}
              </button>
            )
          })}
        </div>
        <p className="mt-1.5 text-[11px] text-slate-500">
          {rule.tools.length === 0 ? 'No tools selected — applies to every tool in the workspace.' : `Applies to ${rule.tools.length} selected tool${rule.tools.length === 1 ? '' : 's'}.`}
        </p>

        <div className="mt-3">
          <label className="label" htmlFor={`conds-${rule.key}`}>
            Conditions — one per line (optional)
          </label>
          <textarea
            id={`conds-${rule.key}`}
            className="input min-h-16 font-mono text-[12px] leading-relaxed"
            placeholder={'args.amount <= 100\nargs.amount > 100 && args.amount <= 500'}
            value={rule.conditionsText}
            disabled={disabled}
            onChange={(e) => onChange({ conditionsText: e.target.value })}
            spellCheck={false}
          />
        </div>
      </div>
    </Panel>
  )
}
