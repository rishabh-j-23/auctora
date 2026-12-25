import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { ChevronDown, ChevronRight, KeyRound, ShieldAlert, Wrench } from 'lucide-react'
import { api, errorMessage } from '../lib/api'
import { useAuth, useWorkspaceId } from '../lib/auth'
import type { Tool } from '../lib/types'
import { Alert, Badge, JsonBlock, PageHeader, Panel, Skeleton, Toggle } from '../components/ui'

export default function ToolsPage() {
  const ws = useWorkspaceId()
  const { isAdmin } = useAuth()
  const queryClient = useQueryClient()
  const [expanded, setExpanded] = useState<Record<string, boolean>>({})
  const [error, setError] = useState<string | null>(null)

  const toolsQuery = useQuery({
    queryKey: ['tools', ws],
    queryFn: () => api<Tool[]>(`/api/workspaces/${ws}/tools`),
  })

  const toggleMutation = useMutation({
    mutationFn: (args: { toolId: string; enabled: boolean }) =>
      api<Tool>(`/api/workspaces/${ws}/tools/${args.toolId}`, {
        method: 'PATCH',
        body: { enabled: args.enabled },
      }),
    onMutate: () => setError(null),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ['tools', ws] })
      void queryClient.invalidateQueries({ queryKey: ['overview', ws] })
    },
    onError: (err) => setError(errorMessage(err)),
  })

  const tools = toolsQuery.data ?? []

  return (
    <div>
      <PageHeader
        title="Tools"
        description="The actions agents can request through the gateway. Disabled tools disappear from MCP tools/list and are rejected on call. Built-in tools are backed by an in-memory demo CRM, billing and helpdesk for this workspace."
      />

      <div className="mb-5">
        <Alert tone="zinc">
          <div className="flex items-start gap-2.5">
            <ShieldAlert className="mt-0.5 h-4 w-4 shrink-0 text-amber-300" />
            <span>
              <span className="font-medium text-slate-200">READ</span> tools never need approval and skip the Intent
              Guard. <span className="font-medium text-slate-200">WRITE</span> tools are checked by the Intent Guard when
              the policy&apos;s intent check is on, and the billing tool requires the brokered credential — it is injected
              server-side and never shown to the agent or the model.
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

      <div className="space-y-3">
        {tools.map((tool) => {
          const isOpen = Boolean(expanded[tool.id])
          const toggling = toggleMutation.isPending && toggleMutation.variables?.toolId === tool.id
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
                    {tool.builtin && <Badge tone="zinc">built-in</Badge>}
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
                    Input schema
                  </button>
                  {isOpen && (
                    <div className="mt-2 max-w-2xl">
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
                </div>
              </div>
            </Panel>
          )
        })}
      </div>
      {!isAdmin && tools.length > 0 && (
        <p className="mt-4 text-xs text-slate-500">Only workspace admins can enable or disable tools.</p>
      )}
    </div>
  )
}
