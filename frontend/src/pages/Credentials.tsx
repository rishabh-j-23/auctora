import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { KeyRound, Lock, Plus, Trash2 } from 'lucide-react'
import { api, errorMessage } from '../lib/api'
import { useAuth, useWorkspaceId } from '../lib/auth'
import { relativeTime } from '../lib/format'
import type { Credential } from '../lib/types'
import { Alert, Badge, Button, EmptyState, PageHeader, Panel, Skeleton } from '../components/ui'

export default function CredentialsPage() {
  const ws = useWorkspaceId()
  const { isAdmin } = useAuth()
  const queryClient = useQueryClient()
  const [name, setName] = useState('')
  const [kind, setKind] = useState('API_KEY')
  const [value, setValue] = useState('')
  const [formError, setFormError] = useState<string | null>(null)
  const [success, setSuccess] = useState<string | null>(null)
  const [actionError, setActionError] = useState<string | null>(null)

  const credsQuery = useQuery({
    queryKey: ['credentials', ws],
    queryFn: () => api<Credential[]>(`/api/workspaces/${ws}/credentials`),
  })

  const invalidate = () => {
    void queryClient.invalidateQueries({ queryKey: ['credentials', ws] })
    void queryClient.invalidateQueries({ queryKey: ['audit', ws] })
    void queryClient.invalidateQueries({ queryKey: ['overview', ws] })
  }

  const createMutation = useMutation({
    mutationFn: () => api<Credential>(`/api/workspaces/${ws}/credentials`, {
      body: { name: name.trim(), kind, value },
    }),
    onMutate: () => { setFormError(null); setSuccess(null) },
    onSuccess: (created) => {
      setName('')
      setValue('')
      setSuccess(`Stored “${created.name}”. Only the encrypted ciphertext and hint (${created.hint}) are kept.`)
      invalidate()
    },
    onError: (err) => setFormError(errorMessage(err)),
  })

  const deleteMutation = useMutation({
    mutationFn: (credentialId: string) =>
      api<void>(`/api/workspaces/${ws}/credentials/${credentialId}`, { method: 'DELETE' }),
    onMutate: () => setActionError(null),
    onSuccess: invalidate,
    onError: (err) => setActionError(errorMessage(err)),
  })

  const creds = credsQuery.data ?? []

  return (
    <div>
      <PageHeader
        title="Credentials"
        description="Write-only secrets encrypted at rest with AES-256-GCM and injected server-side only after the gateway authorizes a call."
      />

      <div className="grid gap-4 lg:grid-cols-[minmax(0,1fr)_340px]">
        <div className="space-y-4">
          {actionError && <Alert tone="rose">{actionError}</Alert>}
          {success && <Alert tone="mint">{success}</Alert>}
          <Panel>
            <div className="card-header">
              <div className="flex items-center gap-2">
                <KeyRound className="h-4 w-4 text-slate-400" />
                <h2 className="text-sm font-semibold text-white">Stored credentials</h2>
                <Badge tone="zinc">{creds.length}</Badge>
              </div>
            </div>
            {credsQuery.isLoading && <div className="card-body space-y-3"><Skeleton className="h-10" /><Skeleton className="h-10" /></div>}
            {credsQuery.error && <div className="card-body"><Alert tone="rose">{errorMessage(credsQuery.error)}</Alert></div>}
            {!credsQuery.isLoading && creds.length === 0 && (
              <EmptyState icon={<KeyRound className="h-5 w-5" />} title="No credentials stored"
                description="Add a credential for a tool to use. Credentials mapped to a tool cannot be deleted until unmapped." />
            )}
            {creds.length > 0 && (
              <div className="table-wrap">
                <table className="data-table">
                  <thead>
                    <tr>
                      <th>Name</th>
                      <th>Kind</th>
                      <th>Hint</th>
                      <th>Stored</th>
                      <th className="actions">Actions</th>
                    </tr>
                  </thead>
                  <tbody>
                    {creds.map((c) => (
                      <tr key={c.id}>
                        <td className="font-medium text-white">{c.name}</td>
                        <td><Badge tone="violet">{c.kind}</Badge></td>
                        <td className="font-mono text-[12px] text-slate-300">
                          <span className="inline-flex items-center gap-1.5"><Lock className="h-3 w-3 text-slate-500" />{c.hint}</span>
                        </td>
                        <td className="whitespace-nowrap" title={c.id}>{relativeTime(c.createdAt)}</td>
                        <td className="actions">
                          {isAdmin && (
                            <Button size="sm" variant="danger"
                              loading={deleteMutation.isPending && deleteMutation.variables === c.id}
                              onClick={() => deleteMutation.mutate(c.id)}>
                              <Trash2 className="h-3.5 w-3.5" /> Delete
                            </Button>
                          )}
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
          </Panel>
        </div>

        <Panel>
          <div className="card-header">
            <div className="flex items-center gap-2">
              <Plus className="h-4 w-4 text-emerald-300" />
              <h2 className="text-sm font-semibold text-white">Add a credential</h2>
            </div>
          </div>
          <form onSubmit={(e) => {
            e.preventDefault()
            if (!name.trim() || !value.trim()) return
            createMutation.mutate()
          }}>
            <div className="card-body space-y-4">
              {formError && <Alert tone="rose">{formError}</Alert>}
              <div>
                <label className="label" htmlFor="cred-name">Name</label>
                <input id="cred-name" className="input" placeholder="e.g. Stripe live key"
                  value={name} disabled={!isAdmin || createMutation.isPending}
                  onChange={(e) => setName(e.target.value)} maxLength={100} />
              </div>
              <div>
                <label className="label" htmlFor="cred-kind">Kind</label>
                <select id="cred-kind" className="input" value={kind} disabled={!isAdmin || createMutation.isPending}
                  onChange={(e) => setKind(e.target.value)}>
                  <option value="API_KEY">API key</option>
                  <option value="BEARER">Bearer token</option>
                  <option value="OAUTH2">OAuth 2.0 token</option>
                </select>
              </div>
              <div>
                <label className="label" htmlFor="cred-value">Secret value</label>
                <input id="cred-value" className="input font-mono" type="password" autoComplete="off"
                  placeholder="Paste the secret" value={value} disabled={!isAdmin || createMutation.isPending}
                  onChange={(e) => setValue(e.target.value)} />
                <p className="mt-1.5 text-[11.5px] text-slate-500">Encrypted before storage; never returned by the API.</p>
              </div>
            </div>
            <div className="card-footer">
              <Button type="submit" variant="primary" loading={createMutation.isPending}
                disabled={!isAdmin || !name.trim() || !value.trim()}>
                <Lock className="h-3.5 w-3.5" /> Store credential
              </Button>
            </div>
          </form>
        </Panel>
      </div>
    </div>
  )
}
