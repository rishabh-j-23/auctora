import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import {
  Bot,
  CheckCircle2,
  KeyRound,
  RefreshCw,
  Save,
  Sparkles,
  Trash2,
  Users,
} from 'lucide-react'
import { api, errorMessage } from '../lib/api'
import { useAuth, useWorkspaceId } from '../lib/auth'
import { relativeTime } from '../lib/format'
import type { LlmSettings } from '../lib/types'
import { Alert, Badge, Button, PageHeader, Panel, Skeleton } from '../components/ui'
import type { Tone } from '../components/ui'
import { InstanceSettingsPanel, OAuthPanel } from './SettingsConfig'
import { OidcPanel } from './OidcConfig'

interface Member {
  id: string
  email: string
  name: string
  role: string
  createdAt: string
}

interface Notice {
  tone: Tone
  text: string
}

const PROVIDERS = [
  { value: 'OPENAI', label: 'OpenAI', placeholder: 'gpt-4o-mini' },
  { value: 'ANTHROPIC', label: 'Anthropic', placeholder: 'claude-sonnet-4-5' },
  { value: 'OPENCODE_GO', label: 'OpenCode Go', placeholder: 'glm-5.2' },
  { value: 'OPENAI_COMPATIBLE', label: 'OpenAI-compatible endpoint', placeholder: 'model id served by your endpoint' },
]

function providerLabel(provider: string | null | undefined): string {
  return PROVIDERS.find((p) => p.value === provider)?.label ?? provider ?? '—'
}

export default function SettingsPage() {
  const ws = useWorkspaceId()
  const { workspace, isAdmin, refresh } = useAuth()
  const queryClient = useQueryClient()
  const [llmNotice, setLlmNotice] = useState<Notice | null>(null)

  const llmQuery = useQuery({
    queryKey: ['llm', ws],
    queryFn: () => api<LlmSettings>(`/api/workspaces/${ws}/llm`),
  })

  const detailsQuery = useQuery({
    queryKey: ['workspace', ws],
    queryFn: () => api<{ members: Member[] }>(`/api/workspaces/${ws}`),
  })

  return (
    <div>
      <PageHeader
        title="Settings"
        description="Bring your own LLM key for live Playground chat and the LLM-backed Intent Guard judge. Keys are encrypted per workspace and never shared across tenants."
      />

      <div className="grid gap-4 lg:grid-cols-[minmax(0,1fr)_360px]">
        {/* LLM */}
        <div className="space-y-4">
          <Panel className="p-5">
            <div className="mb-1 flex flex-wrap items-center gap-2">
              <Sparkles className="h-4 w-4 text-emerald-300" />
              <h2 className="text-sm font-semibold text-white">LLM provider (BYOK)</h2>
              {llmQuery.data &&
                (llmQuery.data.configured ? (
                  <Badge tone="mint" dot>
                    Configured
                  </Badge>
                ) : (
                  <Badge tone="amber">Not configured</Badge>
                ))}
            </div>
            <p className="mb-4 max-w-2xl text-[13px] leading-relaxed text-slate-400">
              Auctora ships no shared API key. Add your own so the Playground can run live tool-calling conversations and
              the Intent Guard can use an LLM judge. Without a key, scripted demos and the deterministic heuristic still
              work.
            </p>

            {llmQuery.isLoading && (
              <div className="space-y-3">
                <Skeleton className="h-10" />
                <Skeleton className="h-10" />
                <Skeleton className="h-10" />
              </div>
            )}
            {llmQuery.error && <Alert tone="rose">{errorMessage(llmQuery.error)}</Alert>}
            {llmQuery.data && (
              <LlmForm key={`${llmQuery.data.provider}:${llmQuery.data.model}:${llmQuery.data.configured}:${llmQuery.data.updatedAt}`} ws={ws} settings={llmQuery.data} isAdmin={isAdmin} onNotice={setLlmNotice} />
            )}

            {llmNotice && (
              <div className="mt-4">
                <Alert tone={llmNotice.tone}>{llmNotice.text}</Alert>
              </div>
            )}

            <div className="mt-4 border-t border-white/[0.08] pt-3 text-[12px] leading-relaxed text-slate-500">
              <span className="font-medium text-slate-300">How your key is handled.</span> It is encrypted with
              AES-256-GCM using a key derived from the server master key and this workspace&apos;s id. The API only ever
              returns a masked hint. It is decrypted in memory for provider calls, and provider error messages are
              sanitized before they reach the browser or the audit log.
            </div>
          </Panel>

          <InstanceSettingsPanel isOwner={workspace?.role === 'OWNER'} />
          <OidcPanel isOwner={workspace?.role === 'OWNER'} />
          <OAuthPanel ws={ws} isAdmin={isAdmin} isOwner={workspace?.role === 'OWNER'} />
        </div>

        {/* Right column */}
        <div className="space-y-4">
          <Panel className="p-5">
            <div className="mb-3 flex items-center justify-between gap-2">
              <div className="flex items-center gap-2">
                <Users className="h-4 w-4 text-sky-300" />
                <h2 className="text-sm font-semibold text-white">Workspace</h2>
              </div>
              <Badge tone="zinc">{workspace?.role}</Badge>
            </div>
            {workspace && (
              <WorkspaceNameForm
                key={workspace.id + workspace.name}
                ws={ws}
                initialName={workspace.name}
                isAdmin={isAdmin}
                onRenamed={async () => {
                  await refresh()
                  void queryClient.invalidateQueries({ queryKey: ['overview', ws] })
                  void queryClient.invalidateQueries({ queryKey: ['workspace', ws] })
                  void queryClient.invalidateQueries({ queryKey: ['audit', ws] })
                }}
              />
            )}
            <div className="mt-4 border-t border-white/[0.06] pt-4">
              <div className="label">Members</div>
              {detailsQuery.isLoading && <Skeleton className="h-14" />}
              {detailsQuery.error && <Alert tone="rose">{errorMessage(detailsQuery.error)}</Alert>}
              <ul className="space-y-2.5">
                {(detailsQuery.data?.members ?? []).map((m) => (
                  <li key={m.id} className="flex items-center gap-2.5">
                    <span className="flex h-7 w-7 shrink-0 items-center justify-center rounded-full bg-white/[0.06] text-[10.5px] font-semibold text-slate-300 ring-1 ring-inset ring-white/10">
                      {(m.name || m.email)
                        .split(/\s+/)
                        .map((p) => p[0])
                        .slice(0, 2)
                        .join('')
                        .toUpperCase()}
                    </span>
                    <span className="min-w-0 flex-1">
                      <span className="block truncate text-[13px] font-medium text-slate-200">{m.name}</span>
                      <span className="block truncate text-[11.5px] text-slate-500">{m.email}</span>
                    </span>
                    <Badge tone={m.role === 'ADMIN' || m.role === 'OWNER' ? 'mint' : 'zinc'}>{m.role}</Badge>
                  </li>
                ))}
              </ul>
            </div>
          </Panel>

          <Panel className="p-5">
            <div className="mb-2 flex items-center gap-2">
              <Bot className="h-4 w-4 text-violet-300" />
              <h2 className="text-sm font-semibold text-white">Demo data</h2>
            </div>
            <p className="mb-3 text-[12.5px] leading-relaxed text-slate-400">
              Sample customers, orders, tickets and the seeded demo billing credential belong to this workspace and are
              stored in PostgreSQL. Deleting removes all demo records and the seeded credential; Reset restores them.
              Scripted Playground scenarios reset demo data automatically each run.
            </p>
            <DemoReset ws={ws} isAdmin={isAdmin} />
          </Panel>
        </div>
      </div>
    </div>
  )
}

function LlmForm({
  ws,
  settings,
  isAdmin,
  onNotice,
}: {
  ws: string
  settings: LlmSettings
  isAdmin: boolean
  onNotice: (notice: Notice | null) => void
}) {
  const queryClient = useQueryClient()
  const [provider, setProvider] = useState(settings.provider || 'OPENAI')
  const [model, setModel] = useState(settings.model ?? '')
  const [baseUrl, setBaseUrl] = useState(settings.baseUrl ?? '')
  const [apiKey, setApiKey] = useState('')
  const [error, setError] = useState<string | null>(null)

  const invalidate = () => {
    void queryClient.invalidateQueries({ queryKey: ['llm', ws] })
    void queryClient.invalidateQueries({ queryKey: ['overview', ws] })
    void queryClient.invalidateQueries({ queryKey: ['playground', ws] })
    void queryClient.invalidateQueries({ queryKey: ['audit', ws] })
  }

  const saveMutation = useMutation({
    mutationFn: () =>
      api<LlmSettings>(`/api/workspaces/${ws}/llm`, {
        method: 'PUT',
        body: {
          provider,
          model: model.trim(),
          apiKey: apiKey.trim() || undefined,
          baseUrl: provider === 'OPENAI_COMPATIBLE' || provider === 'OPENCODE_GO' ? baseUrl.trim() || undefined : undefined,
        },
      }),
    onMutate: () => {
      setError(null)
      onNotice(null)
    },
    onSuccess: (saved) => {
      setApiKey('')
      invalidate()
      onNotice({
        tone: 'mint',
        text: `Saved ${providerLabel(saved.provider)} with model ${saved.model}. Use “Test connection” to verify the key.`,
      })
    },
    onError: (err) => setError(errorMessage(err)),
  })

  const testMutation = useMutation({
    mutationFn: () => api<{ ok: boolean; reply: string }>(`/api/workspaces/${ws}/llm/test`, { method: 'POST' }),
    onMutate: () => {
      setError(null)
      onNotice(null)
    },
    onSuccess: (result) => {
      onNotice({
        tone: 'mint',
        text: `Connection works. The model replied: “${result.reply}”`,
      })
      void queryClient.invalidateQueries({ queryKey: ['audit', ws] })
    },
    onError: (err) => setError(errorMessage(err)),
  })

  const clearMutation = useMutation({
    mutationFn: () => api<{ ok: boolean }>(`/api/workspaces/${ws}/llm`, { method: 'DELETE' }),
    onMutate: () => {
      setError(null)
      onNotice(null)
    },
    onSuccess: () => {
      invalidate()
      onNotice({ tone: 'zinc', text: 'Removed the stored LLM key. Scripted demos and the heuristic Intent Guard still work.' })
    },
    onError: (err) => setError(errorMessage(err)),
  })

  const busy = saveMutation.isPending || testMutation.isPending || clearMutation.isPending
  const selectedProvider = PROVIDERS.find((p) => p.value === provider)

  return (
    <div className="space-y-4">
      <div className="grid gap-4 sm:grid-cols-2">
        <div>
          <label className="label" htmlFor="llm-provider">
            Provider
          </label>
          <select
            id="llm-provider"
            className="input"
            value={provider}
            disabled={!isAdmin || busy}
            onChange={(e) => {
              const next = e.target.value
              const prevDefault = PROVIDERS.find((p) => p.value === provider)?.placeholder
              setProvider(next)
              if (!model.trim() || model === prevDefault) {
                const newDefault = PROVIDERS.find((p) => p.value === next)?.placeholder ?? ''
                setModel(next === 'OPENAI_COMPATIBLE' ? '' : newDefault)
              }
            }}
          >
            {PROVIDERS.map((p) => (
              <option key={p.value} value={p.value}>
                {p.label}
              </option>
            ))}
          </select>
        </div>
        <div>
          <label className="label" htmlFor="llm-model">
            Model
          </label>
          <input
            id="llm-model"
            className="input font-mono text-[13px]"
            placeholder={selectedProvider?.placeholder ?? 'model id'}
            value={model}
            disabled={!isAdmin || busy}
            onChange={(e) => setModel(e.target.value)}
            spellCheck={false}
          />
        </div>
        {(provider === 'OPENAI_COMPATIBLE' || provider === 'OPENCODE_GO') && (
          <div className="sm:col-span-2">
            <label className="label" htmlFor="llm-base-url">
              Base URL{provider === 'OPENCODE_GO' ? ' (optional override)' : ''}
            </label>
            <input
              id="llm-base-url"
              className="input font-mono text-[13px]"
              placeholder={
                provider === 'OPENCODE_GO'
                  ? 'https://opencode.ai/inference/go/openai/v1 (default)'
                  : 'https://your-proxy.example.com/v1'
              }
              value={baseUrl}
              disabled={!isAdmin || busy}
              onChange={(e) => setBaseUrl(e.target.value)}
              spellCheck={false}
            />
            <p className="mt-1.5 text-[11.5px] text-slate-500">
              {provider === 'OPENCODE_GO'
                ? 'OpenCode Go’s OpenAI-compatible chat-completions endpoint. Leave blank to use the default; Auctora sends a stable x-opencode-session header automatically. Models requiring the Responses or Anthropic Messages API are not supported here.'
                : 'Any server that speaks the OpenAI chat-completions API. Requests go to /chat/completions under this URL.'}
            </p>
          </div>
        )}
        <div className="sm:col-span-2">
          <label className="label" htmlFor="llm-key">
            API key {settings.configured ? `— currently stored: ${settings.keyHint ?? '••••'}` : ''}
          </label>
          <div className="relative">
            <KeyRound className="pointer-events-none absolute left-3 top-1/2 h-3.5 w-3.5 -translate-y-1/2 text-slate-500" />
            <input
              id="llm-key"
              className="input pl-8 font-mono text-[13px]"
              type="password"
              autoComplete="off"
              placeholder={
                settings.configured
                  ? 'Leave blank to keep the stored key'
                  : provider === 'OPENAI'
                    ? 'sk-…'
                    : provider === 'ANTHROPIC'
                      ? 'sk-ant-…'
                      : provider === 'OPENCODE_GO'
                        ? 'oc_sk_… (OpenCode Console key)'
                        : 'Your provider API key'
              }
              value={apiKey}
              disabled={!isAdmin || busy}
              onChange={(e) => setApiKey(e.target.value)}
            />
          </div>
          {settings.configured && settings.updatedAt && (
            <p className="mt-1.5 text-[11.5px] text-slate-500">
              Last updated {relativeTime(settings.updatedAt)} · {providerLabel(settings.provider)} · {settings.model}
            </p>
          )}
        </div>
      </div>

      {!isAdmin && <Alert tone="zinc">Only workspace admins can change LLM settings.</Alert>}
      {error && <Alert tone="rose">{error}</Alert>}

      {isAdmin && (
        <div className="flex flex-wrap items-center justify-end gap-2 border-t border-white/[0.08] pt-4">
          <Button variant="primary" loading={saveMutation.isPending} disabled={busy} onClick={() => saveMutation.mutate()}>
            <Save className="h-4 w-4" /> {settings.configured ? 'Save changes' : 'Save key'}
          </Button>
          <Button
            variant="secondary"
            loading={testMutation.isPending}
            disabled={busy || !settings.configured}
            onClick={() => testMutation.mutate()}
            title={settings.configured ? 'Send a tiny prompt to the provider' : 'Save a key first'}
          >
            <CheckCircle2 className="h-4 w-4" /> Test connection
          </Button>
          {settings.configured && (
            <Button variant="danger" loading={clearMutation.isPending} disabled={busy} onClick={() => clearMutation.mutate()}>
              <Trash2 className="h-4 w-4" /> Remove key
            </Button>
          )}
        </div>
      )}
    </div>
  )
}

function WorkspaceNameForm({
  ws,
  initialName,
  isAdmin,
  onRenamed,
}: {
  ws: string
  initialName: string
  isAdmin: boolean
  onRenamed: () => Promise<void>
}) {
  const [name, setName] = useState(initialName)
  const [error, setError] = useState<string | null>(null)
  const rename = useMutation({
    mutationFn: () => api<{ workspace: { id: string; name: string } }>(`/api/workspaces/${ws}`, { method: 'PATCH', body: { name: name.trim() } }),
    onMutate: () => setError(null),
    onSuccess: onRenamed,
    onError: (err) => setError(errorMessage(err)),
  })

  return (
    <div>
      <label className="label" htmlFor="ws-name">
        Workspace name
      </label>
      <div className="flex gap-2">
        <input
          id="ws-name"
          className="input"
          value={name}
          disabled={!isAdmin || rename.isPending}
          onChange={(e) => setName(e.target.value)}
          maxLength={80}
        />
        {isAdmin && (
          <Button
            variant="secondary"
            loading={rename.isPending}
            disabled={!name.trim() || name.trim() === initialName}
            onClick={() => rename.mutate()}
          >
            Save
          </Button>
        )}
      </div>
      {error && (
        <div className="mt-2">
          <Alert tone="rose">{error}</Alert>
        </div>
      )}
    </div>
  )
}

interface DemoStatus {
  demoDataPresent: boolean
  seededCredentialPresent: boolean
}

function DemoReset({ ws, isAdmin }: { ws: string; isAdmin: boolean }) {
  const queryClient = useQueryClient()
  const [message, setMessage] = useState<string | null>(null)
  const status = useQuery({
    queryKey: ['demo', ws],
    queryFn: () => api<DemoStatus>(`/api/workspaces/${ws}/demo`),
  })
  const invalidate = () => {
    void queryClient.invalidateQueries({ queryKey: ['demo', ws] })
    void queryClient.invalidateQueries({ queryKey: ['overview', ws] })
    void queryClient.invalidateQueries({ queryKey: ['audit', ws] })
    void queryClient.invalidateQueries({ queryKey: ['credentials', ws] })
    void queryClient.invalidateQueries({ queryKey: ['tools', ws] })
  }
  const reset = useMutation({
    mutationFn: () => api<{ ok: boolean; message: string }>(`/api/workspaces/${ws}/demo/reset`, { method: 'POST' }),
    onMutate: () => setMessage(null),
    onSuccess: (result) => { setMessage(result.message); invalidate() },
    onError: (err) => setMessage(errorMessage(err)),
  })
  const remove = useMutation({
    mutationFn: () => api<{ ok: boolean; message: string }>(`/api/workspaces/${ws}/demo`, { method: 'DELETE' }),
    onMutate: () => setMessage(null),
    onSuccess: (result) => { setMessage(result.message); invalidate() },
    onError: (err) => setMessage(errorMessage(err)),
  })
  return (
    <div>
      <div className="mb-3 flex items-center gap-2">
        <span className="text-xs text-slate-400">Status:</span>
        {status.data ? (
          <Badge tone={status.data.demoDataPresent ? 'mint' : 'zinc'}>
            {status.data.demoDataPresent ? 'Demo data present' : 'Demo data deleted'}
          </Badge>
        ) : (
          <Skeleton className="h-5 w-28" />
        )}
      </div>
      <div className="flex flex-wrap items-center justify-end gap-2">
        {isAdmin && (
          <Button variant="secondary" size="sm" loading={reset.isPending} onClick={() => reset.mutate()}>
            <RefreshCw className="h-3.5 w-3.5" /> Reset demo data
          </Button>
        )}
        {isAdmin && status.data?.demoDataPresent && (
          <Button variant="danger" size="sm" loading={remove.isPending} onClick={() => remove.mutate()}>
            <Trash2 className="h-3.5 w-3.5" /> Delete demo data
          </Button>
        )}
      </div>
      {message && <p className="mt-2 text-xs text-slate-400">{message}</p>}
    </div>
  )
}
