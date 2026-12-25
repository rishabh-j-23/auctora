import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Eye, Sparkles, Trash2 } from 'lucide-react'
import type { CopilotSuggestion } from '@auctora/sdk'
import { client, errorMessage } from '../lib/api'
import { Alert, Badge, Button, DecisionBadge, Panel, Skeleton } from '../components/ui'

/** Draft-only Policy Copilot: shows validated rules and dry-run effects; never auto-publishes. */
export function CopilotPanel({ ws, isAdmin }: {
  ws: string
  isAdmin: boolean
}) {
  const [description, setDescription] = useState('')
  const [result, setResult] = useState<CopilotSuggestion | null>(null)
  const [error, setError] = useState<string | null>(null)

  const generate = useMutation({
    mutationFn: () => client().copilot(ws, description),
    onMutate: () => { setError(null); setResult(null) },
    onSuccess: (data) => setResult(data),
    onError: (err) => setError(errorMessage(err)),
  })

  return (
    <Panel className="p-5">
      <div className="mb-1 flex items-center gap-2">
        <Sparkles className="h-4 w-4 text-emerald-300" />
        <h2 className="text-sm font-semibold text-white">Policy Copilot</h2>
      </div>
      <p className="mb-3 text-[12.5px] leading-relaxed text-slate-400">
        Describe the policy in plain language. Copilot drafts validated rules and dry-runs representative calls
        without saving or publishing anything.
      </p>
      <textarea
        className="input min-h-20 resize-y text-[13px]"
        placeholder="Allow read lookups and refunds up to $80, ask for larger ones, deny over $400"
        value={description}
        disabled={!isAdmin || generate.isPending}
        onChange={(e) => setDescription(e.target.value)}
      />
      <div className="mt-3 flex justify-end">
        <Button variant="secondary" size="sm" loading={generate.isPending}
          disabled={!isAdmin || !description.trim()} onClick={() => generate.mutate()}>
          Draft policy
        </Button>
      </div>
      {error && <div className="mt-3"><Alert tone="rose">{error}</Alert></div>}
      {result && (
        <div className="mt-4 space-y-3 border-t border-white/[0.06] pt-4">
          <div className="flex items-center gap-2">
            <Badge tone="zinc">{result.engine}</Badge>
            <span className="text-[12px] text-slate-400">{result.draft.rules.length} rules drafted</span>
          </div>
          <div className="space-y-1.5">
            {result.dryRun.map((sample, i) => (
              <div key={i} className="flex items-center justify-between gap-2 rounded-lg border border-white/[0.05] bg-white/[0.02] px-2.5 py-1.5 text-[11.5px]">
                <span className="truncate font-mono text-slate-300">{sample.tool}</span>
                <DecisionBadge decision={sample.effect === 'ALLOW' ? 'ALLOW' : sample.effect === 'ASK' ? 'ASK' : 'DENY'} />
              </div>
            ))}
          </div>
          <p className="text-[11.5px] text-slate-500">{result.notes.join(' ')}</p>
        </div>
      )}
    </Panel>
  )
}

/** Observational shadow mode: evaluate a draft alongside the active policy, never enforce it. */
export function ShadowPanel({ ws, isAdmin }: {
  ws: string
  isAdmin: boolean
}) {
  const queryClient = useQueryClient()
  const [error, setError] = useState<string | null>(null)
  const query = useQuery({
    queryKey: ['shadow', ws],
    queryFn: () => client().getShadow(ws),
  })
  const activePolicy = useQuery({
    queryKey: ['policy', ws],
    queryFn: () => client().getPolicy(ws),
  })

  const enable = useMutation({
    mutationFn: () => {
      const p = activePolicy.data
      if (!p) throw new Error('Active policy not loaded')
      return client().updateShadow(ws, {
        name: p.name,
        requireIntentCheck: p.requireIntentCheck,
        maxActionsPerDay: p.maxActionsPerDay,
        maxDailyAmount: p.maxDailyAmount,
        rules: p.rules,
      })
    },
    onMutate: () => setError(null),
    onSuccess: () => { void queryClient.invalidateQueries({ queryKey: ['shadow', ws] }) },
    onError: (err) => setError(errorMessage(err)),
  })
  const clear = useMutation({
    mutationFn: () => client().clearShadow(ws),
    onMutate: () => setError(null),
    onSuccess: () => { void queryClient.invalidateQueries({ queryKey: ['shadow', ws] }) },
    onError: (err) => setError(errorMessage(err)),
  })

  return (
    <Panel className="p-5">
      <div className="mb-1 flex items-center gap-2">
        <Eye className="h-4 w-4 text-sky-300" />
        <h2 className="text-sm font-semibold text-white">Shadow mode</h2>
      </div>
      <p className="mb-3 text-[12.5px] leading-relaxed text-slate-400">
        Evaluate your editor draft on every real gateway call and record disagreements in the audit chain
        (<code className="font-mono text-slate-300">policy.shadow_decided</code>) without changing enforcement.
      </p>
      {query.isLoading && <Skeleton className="h-10" />}
      {query.data && (
        <div className="mb-3 flex items-center justify-between gap-2 rounded-xl border border-white/[0.07] bg-white/[0.02] px-3 py-2">
          <div className="min-w-0">
            <div className="truncate text-[12.5px] font-medium text-slate-200">{query.data.name}</div>
            <div className="text-[11px] text-slate-500">{query.data.rules.length} rules shadowed</div>
          </div>
          <Button size="sm" variant="danger" loading={clear.isPending} disabled={!isAdmin}
            onClick={() => clear.mutate()}>
            <Trash2 className="h-3.5 w-3.5" /> Clear
          </Button>
        </div>
      )}
      {!query.isLoading && !query.data && (
        <Button size="sm" variant="secondary" loading={enable.isPending} disabled={!isAdmin}
          onClick={() => enable.mutate()}>
          Shadow current draft
        </Button>
      )}
      {error && <div className="mt-3"><Alert tone="rose">{error}</Alert></div>}
    </Panel>
  )
}
