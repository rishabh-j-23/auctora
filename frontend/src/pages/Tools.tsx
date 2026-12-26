import { Fragment, useEffect, useRef, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { ChevronDown, ChevronRight, KeyRound, Pencil, Plus, Trash2, Wrench } from 'lucide-react'
import { api, errorMessage } from '../lib/api'
import { useAuth, useWorkspaceId } from '../lib/auth'
import type { Credential, Tool } from '../lib/types'
import { Alert, Badge, Button, EmptyState, JsonBlock, Modal, PageHeader, Panel, Skeleton, Toggle } from '../components/ui'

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

const DEFAULT_SCHEMA = JSON.stringify({ type: 'object', properties: {}, required: [] }, null, 2)

function blankForm(): ToolFormState {
  return {
    name: '', title: '', description: '', category: 'READ', riskLevel: 'LOW',
    inputSchema: DEFAULT_SCHEMA, targetUrl: '', httpMethod: 'POST', credentialId: '', enabled: true,
  }
}

function formFromTool(tool: Tool): ToolFormState {
  return {
    name: tool.name,
    title: tool.title,
    description: tool.description,
    category: tool.category === 'WRITE' ? 'WRITE' : 'READ',
    riskLevel: (['LOW', 'MEDIUM', 'HIGH'].includes(tool.riskLevel) ? tool.riskLevel : 'LOW') as ToolFormState['riskLevel'],
    inputSchema: JSON.stringify(tool.inputSchema ?? {}, null, 2),
    targetUrl: tool.targetUrl ?? '',
    httpMethod: (['GET', 'POST', 'PUT', 'PATCH', 'DELETE'].includes(tool.httpMethod ?? '')
      ? tool.httpMethod : 'POST') as ToolFormState['httpMethod'],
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
      api<Tool>(`/api/workspaces/${ws}/tools/${args.toolId}`, { method: 'PATCH', body: { enabled: args.enabled } }),
    onMutate: () => setError(null),
    onSuccess: invalidate,
    onError: (err) => setError(errorMessage(err)),
  })

  const deleteMutation = useMutation({
    mutationFn: (toolId: string) => api<{ ok: boolean }>(`/api/workspaces/${ws}/tools/${toolId}`, { method: 'DELETE' }),
    onMutate: () => setError(null),
    onSuccess: () => { invalidate(); setEditing(null) },
    onError: (err) => setError(errorMessage(err)),
  })

  const tools = toolsQuery.data ?? []

  return (
    <div>
      <PageHeader
        title="Tools"
        description="Actions agents can request through the gateway. Every call passes policy, approvals, credential brokering and audit."
        actions={isAdmin ? (
          <Button variant="primary" onClick={() => setCreateOpen(true)}>
            <Plus className="h-4 w-4" /> New tool
          </Button>
        ) : <Badge tone="zinc">Read-only</Badge>}
      />

      {error && <div className="mb-4"><Alert tone="rose">{error}</Alert></div>}

      <Panel>
        <div className="card-header">
          <div className="flex items-center gap-2">
            <Wrench className="h-4 w-4 text-slate-400" />
            <h2 className="text-sm font-semibold text-white">Tool registry</h2>
            <Badge tone="zinc">{tools.length}</Badge>
          </div>
          {!isAdmin && <span className="text-xs text-slate-500">Admins manage tools</span>}
        </div>

        {toolsQuery.isLoading && <div className="card-body space-y-3"><Skeleton className="h-10" /><Skeleton className="h-10" /></div>}
        {toolsQuery.error && <div className="card-body"><Alert tone="rose">{errorMessage(toolsQuery.error)}</Alert></div>}

        {!toolsQuery.isLoading && tools.length === 0 && (
          <EmptyState
            icon={<Wrench className="h-5 w-5" />}
            title="No tools registered"
            description="Define a custom tool to let agents call your own HTTP API through Auctora's policy and approval gateway."
            action={isAdmin ? (
              <Button variant="primary" onClick={() => setCreateOpen(true)}><Plus className="h-4 w-4" /> New tool</Button>
            ) : undefined}
          />
        )}

        {tools.length > 0 && (
          <div className="table-wrap">
            <table className="data-table">
              <thead>
                <tr>
                  <th>Tool</th>
                  <th>Category</th>
                  <th>Risk</th>
                  <th>Source</th>
                  <th>Enabled</th>
                  <th className="actions">Actions</th>
                </tr>
              </thead>
              <tbody>
                {tools.map((tool) => {
                  const isOpen = Boolean(expanded[tool.id])
                  const toggling = toggleMutation.isPending && toggleMutation.variables?.toolId === tool.id
                  const deleting = deleteMutation.isPending && deleteMutation.variables === tool.id
                  return (
                    <Fragment key={tool.id}>
                      <tr className={tool.enabled ? '' : 'opacity-60'}>
                        <td>
                          <div className="flex items-center gap-2">
                            <button type="button" onClick={() => setExpanded((p) => ({ ...p, [tool.id]: !isOpen }))}
                              aria-label={`${isOpen ? 'Collapse' : 'Expand'} ${tool.name}`}
                              className="flex h-7 w-7 cursor-pointer items-center justify-center rounded text-slate-500 hover:text-white">
                              {isOpen ? <ChevronDown className="h-3.5 w-3.5" /> : <ChevronRight className="h-3.5 w-3.5" />}
                            </button>
                            <div className="min-w-0">
                              <div className="font-mono text-[13px] font-medium text-white">{tool.name}</div>
                              <div className="max-w-sm truncate text-[12px] text-slate-500" title={tool.description}>{tool.title}</div>
                            </div>
                          </div>
                        </td>
                        <td><Badge tone={tool.category === 'WRITE' ? 'amber' : 'sky'}>{tool.category}</Badge></td>
                        <td>
                          {tool.riskLevel !== 'LOW'
                            ? <Badge tone={tool.riskLevel === 'HIGH' ? 'rose' : 'zinc'}>{tool.riskLevel}</Badge>
                            : <span className="text-slate-500">Low</span>}
                        </td>
                        <td>
                          <div className="flex flex-wrap items-center gap-1.5">
                            <Badge tone={tool.builtin ? 'zinc' : 'mint'}>{tool.builtin ? 'Demo' : 'Custom'}</Badge>
                            {tool.credentialId && (
                              <Badge tone="violet"><KeyRound className="h-3 w-3" /> Brokered</Badge>
                            )}
                          </div>
                        </td>
                        <td>
                          <Toggle checked={tool.enabled} disabled={!isAdmin || toggling}
                            label={`Enable ${tool.name}`}
                            onChange={(next) => toggleMutation.mutate({ toolId: tool.id, enabled: next })} />
                        </td>
                        <td className="actions">
                          {isAdmin && !tool.builtin && (
                            <div className="inline-flex items-center gap-1">
                              <button type="button" onClick={() => setEditing(tool)}
                                aria-label={`Edit ${tool.name}`} title="Edit tool"
                                className="flex h-8 w-8 cursor-pointer items-center justify-center rounded text-slate-400 hover:bg-white/[0.06] hover:text-white">
                                <Pencil className="h-3.5 w-3.5" />
                              </button>
                              <button type="button" onClick={() => deleteMutation.mutate(tool.id)} disabled={deleting}
                                aria-label={`Delete ${tool.name}`} title="Delete tool"
                                className="flex h-8 w-8 cursor-pointer items-center justify-center rounded text-slate-400 hover:bg-rose-500/10 hover:text-rose-300">
                                <Trash2 className="h-3.5 w-3.5" />
                              </button>
                            </div>
                          )}
                        </td>
                      </tr>
                      {isOpen && (
                        <tr>
                          <td colSpan={6} className="bg-white/[0.015]">
                            <div className="grid gap-4 py-2 pl-10 lg:grid-cols-[minmax(0,1fr)_minmax(0,1fr)]">
                              <div>
                                <div className="label mb-1.5">Input schema</div>
                                <JsonBlock value={tool.inputSchema} maxHeight="max-h-56" />
                              </div>
                              <div>
                                {tool.targetUrl ? (
                                  <>
                                    <div className="label mb-1.5">Execution endpoint</div>
                                    <div className="min-w-0 break-all rounded-lg border border-white/[0.08] bg-black/30 px-3 py-2 font-mono text-[12px] text-slate-300">
                                      <span className="mr-2 rounded bg-emerald-400/10 px-1.5 py-0.5 text-emerald-300">
                                        {tool.httpMethod ?? 'POST'}
                                      </span>
                                      {tool.targetUrl}
                                    </div>
                                  </>
                                ) : (
                                  <>
                                    <div className="label mb-1.5">Description</div>
                                    <p className="text-[12.5px] leading-relaxed text-slate-400">{tool.description}</p>
                                  </>
                                )}
                              </div>
                            </div>
                          </td>
                        </tr>
                      )}
                    </Fragment>
                  )
                })}
              </tbody>
            </table>
          </div>
        )}
      </Panel>

      {createOpen && <ToolFormModal ws={ws} tool={null} onClose={() => setCreateOpen(false)} onSaved={invalidate} />}
      {editing && <ToolFormModal ws={ws} tool={editing} onClose={() => setEditing(null)} onSaved={invalidate} />}
    </div>
  )
}

function ToolFormModal({ ws, tool, onClose, onSaved }: {
  ws: string
  tool: Tool | null
  onClose: () => void
  onSaved: () => void
}) {
  const queryClient = useQueryClient()
  const [form, setForm] = useState<ToolFormState>(() => (tool ? formFromTool(tool) : blankForm()))
  const [formError, setFormError] = useState<string | null>(null)
  const errorRef = useRef<HTMLDivElement>(null)
  useEffect(() => { if (formError) errorRef.current?.focus() }, [formError])
  const credentialsQuery = useQuery({
    queryKey: ['credentials', ws],
    queryFn: () => api<Credential[]>(`/api/workspaces/${ws}/credentials`),
  })

  const save = useMutation({
    mutationFn: () => {
      let schema: unknown
      try { schema = JSON.parse(form.inputSchema) } catch { throw new Error('Input schema must be valid JSON.') }
      return api<Tool>(tool ? `/api/workspaces/${ws}/tools/${tool.id}` : `/api/workspaces/${ws}/tools`, {
        method: tool ? 'PUT' : 'POST',
        body: {
          name: form.name.trim(), title: form.title.trim(), description: form.description.trim(),
          category: form.category, riskLevel: form.riskLevel, inputSchema: schema,
          targetUrl: form.targetUrl.trim(), httpMethod: form.httpMethod,
          credentialId: form.credentialId || null, enabled: form.enabled,
        },
      })
    },
    onMutate: () => setFormError(null),
    onSuccess: () => { onSaved(); void queryClient.invalidateQueries({ queryKey: ['credentials', ws] }); onClose() },
    onError: (err) => setFormError(errorMessage(err)),
  })

  const set = <K extends keyof ToolFormState>(key: K, value: ToolFormState[K]) =>
    setForm((prev) => ({ ...prev, [key]: value }))

  return (
    <Modal open onClose={onClose} title={tool ? `Edit ${tool.name}` : 'Define a custom tool'}
      subtitle="Agents call this through Auctora's gateway, so policy rules, approvals, credential brokering and audit apply." wide>
      <form onSubmit={(e) => { e.preventDefault(); save.mutate() }} className="space-y-4">
        {formError && (
          <div ref={errorRef} tabIndex={-1} className="outline-none"><Alert tone="rose">{formError}</Alert></div>
        )}
        <div className="grid gap-4 sm:grid-cols-2">
          <div>
            <label className="label" htmlFor="tool-name">Tool name</label>
            <input id="tool-name" className="input font-mono text-[13px]" placeholder="orders.get_status"
              value={form.name} aria-invalid={Boolean(formError) && !form.name.trim()}
              disabled={Boolean(tool) || save.isPending} onChange={(e) => set('name', e.target.value)} spellCheck={false} />
          </div>
          <div>
            <label className="label" htmlFor="tool-title">Display title</label>
            <input id="tool-title" className="input" placeholder="Get order status"
              value={form.title} aria-invalid={Boolean(formError) && !form.title.trim()}
              disabled={save.isPending} onChange={(e) => set('title', e.target.value)} />
          </div>
          <div className="sm:col-span-2">
            <label className="label" htmlFor="tool-description">Description</label>
            <input id="tool-description" className="input" placeholder="What this tool does, for the agent and the Intent Guard"
              value={form.description} disabled={save.isPending} onChange={(e) => set('description', e.target.value)} />
          </div>
          <div>
            <label className="label" htmlFor="tool-category">Category</label>
            <select id="tool-category" className="input" value={form.category} disabled={save.isPending}
              onChange={(e) => set('category', e.target.value as ToolFormState['category'])}>
              <option value="READ">READ (no approval)</option>
              <option value="WRITE">WRITE (policy / approval / intent check)</option>
            </select>
          </div>
          <div>
            <label className="label" htmlFor="tool-risk">Risk level</label>
            <select id="tool-risk" className="input" value={form.riskLevel} disabled={save.isPending}
              onChange={(e) => set('riskLevel', e.target.value as ToolFormState['riskLevel'])}>
              <option value="LOW">LOW</option><option value="MEDIUM">MEDIUM</option><option value="HIGH">HIGH</option>
            </select>
          </div>
          <div className="sm:col-span-2">
            <label className="label" htmlFor="tool-url">Execution endpoint (HTTPS)</label>
            <input id="tool-url" className="input font-mono text-[13px]" placeholder="https://api.example.com/v1/orders/status"
              value={form.targetUrl} aria-invalid={Boolean(formError) && !form.targetUrl.trim()}
              disabled={save.isPending} onChange={(e) => set('targetUrl', e.target.value)} spellCheck={false} />
            <p className="mt-1 text-[11px] text-slate-500">Args are sent as a JSON body (or query params for GET/DELETE). In dev, http://localhost is also allowed.</p>
          </div>
          <div>
            <label className="label" htmlFor="tool-method">HTTP method</label>
            <select id="tool-method" className="input" value={form.httpMethod} disabled={save.isPending}
              onChange={(e) => set('httpMethod', e.target.value as ToolFormState['httpMethod'])}>
              {['POST', 'GET', 'PUT', 'PATCH', 'DELETE'].map((m) => <option key={m} value={m}>{m}</option>)}
            </select>
          </div>
          <div>
            <label className="label" htmlFor="tool-credential">Brokered credential</label>
            <select id="tool-credential" className="input" value={form.credentialId} disabled={save.isPending}
              onChange={(e) => set('credentialId', e.target.value)}>
              <option value="">None</option>
              {(credentialsQuery.data ?? []).map((c) => <option key={c.id} value={c.id}>{c.name} ({c.kind})</option>)}
            </select>
          </div>
          <div className="sm:col-span-2">
            <label className="label" htmlFor="tool-schema">Input schema (JSON Schema)</label>
            <textarea id="tool-schema" className="input min-h-28 font-mono text-[12.5px]"
              value={form.inputSchema} aria-invalid={Boolean(formError) && !form.inputSchema.trim()}
              disabled={save.isPending} onChange={(e) => set('inputSchema', e.target.value)} spellCheck={false} />
          </div>
          <div className="sm:col-span-2">
            <Toggle checked={form.enabled} onChange={(next) => set('enabled', next)} label="Enabled on creation" />
          </div>
        </div>
        <div className="flex justify-end gap-2 border-t border-white/[0.08] pt-4">
          <Button type="button" variant="ghost" onClick={onClose}>Cancel</Button>
          <Button type="submit" variant="primary" loading={save.isPending}
            disabled={!form.name.trim() || !form.title.trim() || !form.targetUrl.trim()}>
            {tool ? 'Save changes' : 'Create tool'}
          </Button>
        </div>
      </form>
    </Modal>
  )
}
