import { useEffect, useRef, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import {
  ChevronDown,
  ChevronRight,
  KeyRound,
  Pencil,
  Plus,
  ShieldAlert,
  Trash2,
  Wrench,
} from 'lucide-react'
import { api, errorMessage } from '../lib/api'
import { useAuth, useWorkspaceId } from '../lib/auth'
import type { Credential, Tool } from '../lib/types'
import {
  Alert,
  Badge,
  Button,
  EmptyState,
  JsonBlock,
  Modal,
  PageHeader,
  Panel,
  Skeleton,
  Toggle,
} from '../components/ui'

interface ToolFormState {
  name: string
  title: string
  description: string
  category: 'READ' | 'WRITE'
  riskLevel: 'LOW' | 'MEDIUM' | 'HIGH'
  inputSchema: string
  targetUrl: string
  httpMethod: 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE'
  credentialId: string
  enabled: boolean
}

const DEFAULT_SCHEMA = JSON.stringify(
  { type: 'object', properties: {}, required: [] },
  null,
  2,
)

function blankForm(): ToolFormState {
  return {
    name: '',
    title: '',
    description: '',
    category: 'READ',
    riskLevel: 'LOW',
    inputSchema: DEFAULT_SCHEMA,
    targetUrl: '',
    httpMethod: 'POST',
    credentialId: '',
    enabled: true,
  }
}

function formFromTool(tool: Tool): ToolFormState {
  return {
    name: tool.name,
    title: tool.title,
    description: tool.description,
    category: tool.category === 'WRITE' ? 'WRITE' : 'READ',
    riskLevel: (['LOW', 'MEDIUM', 'HIGH'].includes(tool.riskLevel)
      ? tool.riskLevel
      : 'LOW') as ToolFormState['riskLevel'],
    inputSchema: JSON.stringify(tool.inputSchema ?? {}, null, 2),
    targetUrl: tool.targetUrl ?? '',
    httpMethod: (['GET', 'POST', 'PUT', 'PATCH', 'DELETE'].includes(tool.httpMethod ?? '')
      ? tool.httpMethod
      : 'POST') as ToolFormState['httpMethod'],
    credentialId: tool.credentialId ?? '',
    enabled: tool.enabled,
  }
}

export default function ToolsPage() {
  const ws = useWorkspaceId()
  const { isAdmin } = useAuth()
  const queryClient = useQueryClient()
  const [expanded, setExpanded] = useState<Record<string, boolean>>({})
  const [error, setError] = useState<string | null>(null)
  const [editing, setEditing] = useState<Tool | null>(null)
  const [createOpen, setCreateOpen] = useState(false)

  const toolsQuery = useQuery({
    queryKey: ['tools', ws],
    queryFn: () => api<Tool[]>(`/api/workspaces/${ws}/tools`),
  })

  const invalidate = () => {
    void queryClient.invalidateQueries({ queryKey: ['tools', ws] })
    void queryClient.invalidateQueries({ queryKey: ['overview', ws] })
    void queryClient.invalidateQueries({ queryKey: ['audit', ws] })
  }

  const toggleMutation = useMutation({
    mutationFn: (args: { toolId: string; enabled: boolean }) =>
      api<Tool>(`/api/workspaces/${ws}/tools/${args.toolId}`, {
        method: 'PATCH',
        body: { enabled: args.enabled },
      }),
    onMutate: () => setError(null),
    onSuccess: invalidate,
    onError: (err) => setError(errorMessage(err)),
  })

  const deleteMutation = useMutation({
    mutationFn: (toolId: string) =>
      api<{ ok: boolean }>(`/api/workspaces/${ws}/tools/${toolId}`, { method: 'DELETE' }),
    onMutate: () => setError(null),
    onSuccess: () => {
      invalidate()
      setEditing(null)
    },
    onError: (err) => setError(errorMessage(err)),
  })

  const tools = toolsQuery.data ?? []

  return (
    <div>
      <PageHeader
        title="Tools"
        description="The actions agents can request through the gateway. Built-in tools use the demo CRM, billing and helpdesk; custom tools call an HTTP endpoint you own through the same policy, credential broker and audit pipeline."
        actions={
          isAdmin ? (
            <Button variant="primary" onClick={() => setCreateOpen(true)}>
              <Plus className="h-4 w-4" /> New tool
            </Button>
          ) : (
            <Badge tone="zinc">Read-only · admins manage tools</Badge>
          )
        }
      />

      <div className="mb-5">
        <Alert tone="zinc">
          <div className="flex items-start gap-2.5">
            <ShieldAlert className="mt-0.5 h-4 w-4 shrink-0 text-amber-300" />
            <span>
              <span className="font-medium text-slate-200">READ</span> tools never need approval and skip the Intent
              Guard. <span className="font-medium text-slate-200">WRITE</span> tools are checked by the Intent Guard when
              the policy&apos;s intent check is on. Credentials are injected server-side as a Bearer token and never
              reach the agent or the model.
            </span>
          </div>
        </Alert>
      </div>

      {error && (
        <div className="mb-4">
          <Alert tone="rose">{error}</Alert>
        </div>
      )}

      {toolsQuery.isLoading && (
        <div className="space-y-3">
          <Skeleton className="h-28" />
          <Skeleton className="h-28" />
          <Skeleton className="h-28" />
        </div>
      )}
      {toolsQuery.error && <Alert tone="rose">{errorMessage(toolsQuery.error)}</Alert>}

      {!toolsQuery.isLoading && tools.length === 0 && (
        <Panel className="p-5">
          <EmptyState
            icon={<Wrench className="h-5 w-5" />}
            title="No tools registered"
            description="Define a custom tool to let agents call your own HTTP API through Auctora's policy and approval gateway. You can also restore the sample CRM/billing tools from Settings → Demo data."
            action={
              isAdmin ? (
                <Button variant="primary" onClick={() => setCreateOpen(true)}>
                  <Plus className="h-4 w-4" /> New tool
                </Button>
              ) : undefined
            }
          />
        </Panel>
      )}

      <div className="space-y-3">
        {tools.map((tool) => {
          const isOpen = Boolean(expanded[tool.id])
          const toggling = toggleMutation.isPending && toggleMutation.variables?.toolId === tool.id
          const deleting = deleteMutation.isPending && deleteMutation.variables === tool.id
          return (
            <Panel key={tool.id} className={`p-4 sm:p-5 ${tool.enabled ? '' : 'opacity-70'}`}>
              <div className="flex items-start gap-3.5">
                <div
                  className={`mt-0.5 flex h-10 w-10 shrink-0 items-center justify-center rounded-xl ring-1 ring-inset ${
                    tool.category === 'WRITE'
                      ? 'bg-amber-400/[0.08] text-amber-300 ring-amber-400/20'
                      : 'bg-sky-400/[0.08] text-sky-300 ring-sky-400/20'
                  }`}
                >
                  <Wrench className="h-4.5 w-4.5" strokeWidth={1.9} />
                </div>
                <div className="min-w-0 flex-1">
                  <div className="flex flex-wrap items-center gap-2">
                    <code className="font-mono text-[13.5px] font-medium text-white">{tool.name}</code>
                    <Badge tone={tool.category === 'WRITE' ? 'amber' : 'sky'}>{tool.category}</Badge>
                    {tool.riskLevel && tool.riskLevel !== 'LOW' && (
                      <Badge tone={tool.riskLevel === 'HIGH' ? 'rose' : 'zinc'}>{tool.riskLevel} RISK</Badge>
                    )}
                    {tool.credentialId && (
                      <Badge tone="violet">
                        <KeyRound className="h-3 w-3" /> brokered credential
                      </Badge>
                    )}
                    <Badge tone={tool.builtin ? 'zinc' : 'mint'}>{tool.builtin ? 'built-in' : 'custom'}</Badge>
                    {!tool.enabled && <Badge tone="zinc">disabled</Badge>}
                  </div>
                  <div className="mt-1 text-sm font-medium text-slate-300">{tool.title}</div>
                  <p className="mt-1 max-w-3xl text-[13px] leading-relaxed text-slate-400">{tool.description}</p>

                  <button
                    type="button"
                    onClick={() => setExpanded((prev) => ({ ...prev, [tool.id]: !isOpen }))}
                    className="mt-2.5 inline-flex cursor-pointer items-center gap-1.5 text-xs font-medium text-slate-400 hover:text-slate-200"
                  >
                    {isOpen ? <ChevronDown className="h-3.5 w-3.5" /> : <ChevronRight className="h-3.5 w-3.5" />}
                    Input schema{tool.targetUrl ? ' & endpoint' : ''}
                  </button>
                  {isOpen && (
                    <div className="mt-2 max-w-2xl space-y-2">
                      {tool.targetUrl && (
                        <div className="min-w-0 break-all rounded-lg border border-white/[0.06] bg-white/[0.02] px-3 py-2 font-mono text-[11.5px] text-slate-300">
                          <span className="mr-2 rounded bg-emerald-400/10 px-1.5 py-0.5 text-emerald-300">
                            {tool.httpMethod ?? 'POST'}
                          </span>
                          {tool.targetUrl}
                        </div>
                      )}
                      <JsonBlock value={tool.inputSchema} maxHeight="max-h-64" />
                    </div>
                  )}
                </div>
                <div className="flex shrink-0 flex-col items-end gap-1.5">
                  <Toggle
                    checked={tool.enabled}
                    disabled={!isAdmin || toggling}
                    label={`Enable ${tool.name}`}
                    onChange={(next) => toggleMutation.mutate({ toolId: tool.id, enabled: next })}
                  />
                  <span className="text-[10.5px] uppercase tracking-[0.08em] text-slate-500">
                    {tool.enabled ? 'Enabled' : 'Disabled'}
                  </span>
                  {isAdmin && !tool.builtin && (
                    <div className="mt-1 flex items-center gap-1">
                      <button
                        type="button"
                        className="flex h-9 w-9 cursor-pointer items-center justify-center rounded-md text-slate-400 hover:bg-white/[0.06] hover:text-white"
                        aria-label={`Edit ${tool.name}`}
                        title="Edit tool"
                        onClick={() => setEditing(tool)}
                      >
                        <Pencil className="h-3.5 w-3.5" />
                      </button>
                      <button
                        type="button"
                        className="flex h-9 w-9 cursor-pointer items-center justify-center rounded-md text-slate-400 hover:bg-rose-500/10 hover:text-rose-300"
                        aria-label={`Delete ${tool.name}`}
                        title="Delete tool"
                        disabled={deleting}
                        onClick={() => deleteMutation.mutate(tool.id)}
                      >
                        <Trash2 className="h-3.5 w-3.5" />
                      </button>
                    </div>
                  )}
                </div>
              </div>
            </Panel>
          )
        })}
      </div>

      {createOpen && (
        <ToolFormModal
          ws={ws}
          tool={null}
          onClose={() => setCreateOpen(false)}
          onSaved={invalidate}
        />
      )}
      {editing && (
        <ToolFormModal
          ws={ws}
          tool={editing}
          onClose={() => setEditing(null)}
          onSaved={invalidate}
        />
      )}
    </div>
  )
}

function ToolFormModal({
  ws,
  tool,
  onClose,
  onSaved,
}: {
  ws: string
  tool: Tool | null
  onClose: () => void
  onSaved: () => void
}) {
  const queryClient = useQueryClient()
  const [form, setForm] = useState<ToolFormState>(() => (tool ? formFromTool(tool) : blankForm()))
  const [formError, setFormError] = useState<string | null>(null)
  const errorRef = useRef<HTMLDivElement>(null)
  useEffect(() => {
    if (formError) errorRef.current?.focus()
  }, [formError])
  const credentialsQuery = useQuery({
    queryKey: ['credentials', ws],
    queryFn: () => api<Credential[]>(`/api/workspaces/${ws}/credentials`),
  })

  const save = useMutation({
    mutationFn: () => {
      let schema: unknown
      try {
        schema = JSON.parse(form.inputSchema)
      } catch {
        throw new Error('Input schema must be valid JSON.')
      }
      return api<Tool>(tool ? `/api/workspaces/${ws}/tools/${tool.id}` : `/api/workspaces/${ws}/tools`, {
        method: tool ? 'PUT' : 'POST',
        body: {
          name: form.name.trim(),
          title: form.title.trim(),
          description: form.description.trim(),
          category: form.category,
          riskLevel: form.riskLevel,
          inputSchema: schema,
          targetUrl: form.targetUrl.trim(),
          httpMethod: form.httpMethod,
          credentialId: form.credentialId || null,
          enabled: form.enabled,
        },
      })
    },
    onMutate: () => setFormError(null),
    onSuccess: () => {
      onSaved()
      void queryClient.invalidateQueries({ queryKey: ['credentials', ws] })
      onClose()
    },
    onError: (err) => setFormError(errorMessage(err)),
  })

  const set = <K extends keyof ToolFormState>(key: K, value: ToolFormState[K]) =>
    setForm((prev) => ({ ...prev, [key]: value }))

  return (
    <Modal
      open
      onClose={onClose}
      title={tool ? `Edit ${tool.name}` : 'Define a custom tool'}
      subtitle="Agents call this through Auctora's gateway, so policy rules, approvals, credential brokering and audit apply."
      wide
    >
      <form
        className="space-y-4"
        onSubmit={(e) => {
          e.preventDefault()
          save.mutate()
        }}
      >
        {formError && (
          <div ref={errorRef} tabIndex={-1} className="mb-4 outline-none">
            <Alert tone="rose">{formError}</Alert>
          </div>
        )}
        <div className="grid gap-4 sm:grid-cols-2">
          <div>
            <label className="label" htmlFor="tool-name">Tool name</label>
            <input
              id="tool-name"
              className="input font-mono text-[13px]"
              placeholder="orders.get_status"
              value={form.name}
              aria-invalid={Boolean(formError) && !form.name.trim()}
              disabled={Boolean(tool) || save.isPending}
              onChange={(e) => set('name', e.target.value)}
              spellCheck={false}
            />
            <p className="mt-1 text-[11px] text-slate-500">Unique in this workspace; letters, digits, dots, dashes and underscores.</p>
          </div>
          <div>
            <label className="label" htmlFor="tool-title">Display title</label>
            <input
              id="tool-title"
              className="input"
              placeholder="Get order status"
              value={form.title}
              aria-invalid={Boolean(formError) && !form.title.trim()}
              disabled={save.isPending}
              onChange={(e) => set('title', e.target.value)}
            />
          </div>
          <div className="sm:col-span-2">
            <label className="label" htmlFor="tool-description">Description</label>
            <input
              id="tool-description"
              className="input"
              placeholder="What this tool does, for the agent and the Intent Guard"
              value={form.description}
              disabled={save.isPending}
              onChange={(e) => set('description', e.target.value)}
            />
          </div>
          <div>
            <label className="label" htmlFor="tool-category">Category</label>
            <select
              id="tool-category"
              className="input"
              value={form.category}
              disabled={save.isPending}
              onChange={(e) => set('category', e.target.value as ToolFormState['category'])}
            >
              <option value="READ">READ (no approval)</option>
              <option value="WRITE">WRITE (policy / approval / intent check)</option>
            </select>
          </div>
          <div>
            <label className="label" htmlFor="tool-risk">Risk level</label>
            <select
              id="tool-risk"
              className="input"
              value={form.riskLevel}
              disabled={save.isPending}
              onChange={(e) => set('riskLevel', e.target.value as ToolFormState['riskLevel'])}
            >
              <option value="LOW">LOW</option>
              <option value="MEDIUM">MEDIUM</option>
              <option value="HIGH">HIGH</option>
            </select>
          </div>
          <div className="sm:col-span-2">
            <label className="label" htmlFor="tool-url">Execution endpoint (HTTPS)</label>
            <input
              id="tool-url"
              className="input font-mono text-[13px]"
              placeholder="https://api.example.com/v1/orders/status"
              value={form.targetUrl}
              aria-invalid={Boolean(formError) && !form.targetUrl.trim()}
              disabled={save.isPending}
              onChange={(e) => set('targetUrl', e.target.value)}
              spellCheck={false}
            />
            <p className="mt-1 text-[11px] text-slate-500">
              Args are sent as a JSON body (or query params for GET/DELETE). In dev, http://localhost is also allowed.
            </p>
          </div>
          <div>
            <label className="label" htmlFor="tool-method">HTTP method</label>
            <select
              id="tool-method"
              className="input"
              value={form.httpMethod}
              disabled={save.isPending}
              onChange={(e) => set('httpMethod', e.target.value as ToolFormState['httpMethod'])}
            >
              {['POST', 'GET', 'PUT', 'PATCH', 'DELETE'].map((m) => (
                <option key={m} value={m}>{m}</option>
              ))}
            </select>
          </div>
          <div>
            <label className="label" htmlFor="tool-credential">Brokered credential</label>
            <select
              id="tool-credential"
              className="input"
              value={form.credentialId}
              disabled={save.isPending}
              onChange={(e) => set('credentialId', e.target.value)}
            >
              <option value="">None</option>
              {(credentialsQuery.data ?? []).map((c) => (
                <option key={c.id} value={c.id}>{c.name} ({c.kind})</option>
              ))}
            </select>
          </div>
          <div className="sm:col-span-2">
            <label className="label" htmlFor="tool-schema">Input schema (JSON Schema)</label>
            <textarea
              id="tool-schema"
              className="input min-h-28 font-mono text-[12.5px]"
              value={form.inputSchema}
              aria-invalid={Boolean(formError) && !form.inputSchema.trim()}
              disabled={save.isPending}
              onChange={(e) => set('inputSchema', e.target.value)}
              spellCheck={false}
            />
          </div>
          <div className="sm:col-span-2">
            <Toggle checked={form.enabled} onChange={(next) => set('enabled', next)} label="Enabled on creation" />
          </div>
        </div>

        <div className="flex justify-end gap-2">
          <Button type="button" variant="ghost" onClick={onClose}>Cancel</Button>
          <Button
            type="submit"
            variant="primary"
            loading={save.isPending}
            disabled={!form.name.trim() || !form.title.trim() || !form.targetUrl.trim()}
          >
            {tool ? 'Save changes' : 'Create tool'}
          </Button>
        </div>
      </form>
    </Modal>
  )
}
