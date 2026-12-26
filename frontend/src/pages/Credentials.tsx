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
    mutationFn: () =>
      api<Credential>(`/api/workspaces/${ws}/credentials`, {
        body: { name: name.trim(), kind, value },
      }),
    onMutate: () => {
      setFormError(null)
      setSuccess(null)
    },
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
        description="Secrets your agents' tools need — billing keys, API tokens, OAuth tokens. Auctora encrypts them at rest with AES-256-GCM and injects them server-side only after the gateway authorizes a call. Agents, models and the audit log never see the plaintext."
      />

      <div className="grid gap-4 lg:grid-cols-[minmax(0,1fr)_360px]">
        <div>
          {actionError && (
            <div className="mb-4">
              <Alert tone="rose">{actionError}</Alert>
            </div>
          )}
          {credsQuery.isLoading && (
            <div className="space-y-3">
              <Skeleton className="h-24" />
              <Skeleton className="h-24" />
            </div>
          )}
          {credsQuery.error && <Alert tone="rose">{errorMessage(credsQuery.error)}</Alert>}
          {!credsQuery.isLoading && creds.length === 0 && (
            <Panel>
              <EmptyState
                icon={<KeyRound className="h-5 w-5" />}
                title="No credentials stored"
                description="Add a credential for a tool to use. Tools mapped to a credential cannot have it deleted until they are unmapped."
              />
            </Panel>
          )}
          <div className="space-y-3">
            {creds.map((c) => (
              <Panel key={c.id} className="p-4 sm:p-5">
                <div className="flex items-start gap-3.5">
                  <div className="flex h-10 w-10 shrink-0 items-center justify-center rounded-xl bg-violet-400/[0.08] text-violet-300 ring-1 ring-inset ring-violet-400/20">
                    <KeyRound className="h-4.5 w-4.5" strokeWidth={1.9} />
                  </div>
                  <div className="min-w-0 flex-1">
                    <div className="flex flex-wrap items-center gap-2">
                      <h3 className="text-[14.5px] font-semibold text-white">{c.name}</h3>
                      <Badge tone="violet">{c.kind}</Badge>
                      <Badge tone="zinc">
                        <Lock className="h-3 w-3" /> encrypted
                      </Badge>
                    </div>
                    <div className="mt-2 flex flex-wrap items-center gap-x-5 gap-y-1 text-xs text-slate-500">
                      <span>
                        Hint: <code className="font-mono text-slate-300">{c.hint}</code>
                      </span>
                      <span>Stored {relativeTime(c.createdAt)}</span>
                      {c.rotatedAt && <span>Rotated {relativeTime(c.rotatedAt)}</span>}
                      <span className="font-mono text-[11px] text-slate-500">{c.id}</span>
                    </div>
                    <p className="mt-2 text-[12px] leading-relaxed text-slate-500">
                      The plaintext is never returned by any API. It is decrypted only in memory for the moment of an
                      authorized tool call, and the audit log records only the fact that the credential was used.
                    </p>
                  </div>
                  {isAdmin && (
                    <Button
                      size="sm"
                      variant="danger"
                      loading={deleteMutation.isPending && deleteMutation.variables === c.id}
                      onClick={() => deleteMutation.mutate(c.id)}
                    >
                      <Trash2 className="h-3.5 w-3.5" /> Delete
                    </Button>
                  )}
                </div>
              </Panel>
            ))}
          </div>
        </div>

        <div>
          <Panel className="p-5">
            <div className="mb-1 flex items-center gap-2">
              <Plus className="h-4 w-4 text-emerald-300" />
              <h2 className="text-sm font-semibold text-white">Add a credential</h2>
            </div>
            <p className="mb-4 text-xs leading-relaxed text-slate-500">
              Write-only. Once stored, only a masked hint is shown.
            </p>
            {isAdmin ? (
              <form
                onSubmit={(e) => {
                  e.preventDefault()
                  if (!name.trim() || !value.trim()) return
                  createMutation.mutate()
                }}
                className="space-y-4"
              >
                <div>
                  <label className="label" htmlFor="cred-name">
                    Name
                  </label>
                  <input
                    id="cred-name"
                    className="input"
                    placeholder="e.g. Stripe live key"
                    value={name}
                    onChange={(e) => setName(e.target.value)}
                    maxLength={100}
                  />
                </div>
                <div>
                  <label className="label" htmlFor="cred-kind">
                    Kind
                  </label>
                  <select id="cred-kind" className="input" value={kind} onChange={(e) => setKind(e.target.value)}>
                    <option value="API_KEY">API key</option>
                    <option value="BEARER">Bearer token</option>
                    <option value="OAUTH2">OAuth 2.0 token</option>
                  </select>
                </div>
                <div>
                  <label className="label" htmlFor="cred-value">
                    Secret value
                  </label>
                  <input
                    id="cred-value"
                    className="input font-mono"
                    type="password"
                    autoComplete="off"
                    placeholder="Paste the secret"
                    value={value}
                    onChange={(e) => setValue(e.target.value)}
                  />
                  <p className="mt-1.5 text-[11.5px] leading-relaxed text-slate-500">
                    Encrypted before it touches the database. Never logged, never returned.
                  </p>
                </div>
                {formError && <Alert tone="rose">{formError}</Alert>}
                {success && <Alert tone="mint">{success}</Alert>}
                <Button
                  type="submit"
                  variant="primary"
                  className="w-full"
                  loading={createMutation.isPending}
                  disabled={!name.trim() || !value.trim()}
                >
                  <Lock className="h-4 w-4" /> Store encrypted credential
                </Button>
              </form>
            ) : (
              <Alert tone="zinc">Only workspace admins can add or delete credentials.</Alert>
            )}
          </Panel>
        </div>
      </div>
    </div>
  )
}
