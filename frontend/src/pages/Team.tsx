import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { KeyRound, Trash2, UserPlus, Users } from 'lucide-react'
import { client, errorMessage } from '../lib/api'
import { useAuth, useWorkspaceId } from '../lib/auth'
import { relativeTime } from '../lib/format'
import { Alert, Badge, Button, PageHeader, Panel, Skeleton } from '../components/ui'

type Role = 'OWNER' | 'ADMIN' | 'MEMBER'

const ROLE_DESCRIPTIONS: Record<Role, string> = {
  OWNER: 'Global admin — all workspaces, members and instance settings',
  ADMIN: 'Team admin — manage members and resources in this workspace',
  MEMBER: 'Read-only access to workspace data and the audit log',
}

export default function TeamPage() {
  const ws = useWorkspaceId()
  const { isAdmin } = useAuth()
  const queryClient = useQueryClient()
  const [email, setEmail] = useState('')
  const [name, setName] = useState('')
  const [password, setPassword] = useState('')
  const [role, setRole] = useState<Role>('MEMBER')
  const [error, setError] = useState<string | null>(null)
  const [generatedPassword, setGeneratedPassword] = useState<string | null>(null)

  const query = useQuery({
    queryKey: ['team', ws],
    queryFn: () => client().getTeam(ws),
  })

  const invalidate = () => {
    void queryClient.invalidateQueries({ queryKey: ['team', ws] })
    void queryClient.invalidateQueries({ queryKey: ['overview', ws] })
    void queryClient.invalidateQueries({ queryKey: ['workspace', ws] })
  }

  const add = useMutation({
    mutationFn: () => client().addTeamMember(ws, {
      email: email.trim(),
      name: name.trim() || undefined,
      password: password || undefined,
      role,
    }),
    onMutate: () => { setError(null); setGeneratedPassword(null) },
    onSuccess: (result) => {
      setEmail(''); setName(''); setPassword('')
      if (result.generatedPassword) setGeneratedPassword(result.generatedPassword)
      invalidate()
    },
    onError: (err) => setError(errorMessage(err)),
  })

  const changeRole = useMutation({
    mutationFn: ({ userId, role }: { userId: string; role: Role }) => client().changeMemberRole(ws, userId, role),
    onMutate: () => setError(null),
    onSuccess: invalidate,
    onError: (err) => setError(errorMessage(err)),
  })

  const remove = useMutation({
    mutationFn: (userId: string) => client().removeTeamMember(ws, userId),
    onMutate: () => setError(null),
    onSuccess: invalidate,
    onError: (err) => setError(errorMessage(err)),
  })

  return (
    <div>
      <PageHeader
        title="Team & access"
        description="Manage who belongs to this workspace and what they can do. OWNER is the global admin, ADMIN manages this team, and MEMBER has read-only access."
      />

      {error && <div className="mb-4"><Alert tone="rose">{error}</Alert></div>}
      {generatedPassword && (
        <div className="mb-4">
          <Alert tone="amber">
            <span className="font-medium">One-time password for the new account (copy it now): </span>
            <code className="font-mono text-slate-100">{generatedPassword}</code>
          </Alert>
        </div>
      )}

      <div className="grid gap-4 lg:grid-cols-[minmax(0,1fr)_340px]">
        <Panel className="p-5">
          <div className="mb-4 flex items-center gap-2">
            <Users className="h-4 w-4 text-sky-300" />
            <h2 className="text-sm font-semibold text-white">Members</h2>
            {query.data && <Badge tone="zinc">{query.data.members.length}</Badge>}
          </div>
          {query.isLoading && <div className="space-y-3"><Skeleton className="h-12" /><Skeleton className="h-12" /></div>}
          {query.error && <Alert tone="rose">{errorMessage(query.error)}</Alert>}
          <div className="space-y-2">
            {(query.data?.members ?? []).map((m) => (
              <div key={m.userId} className="flex flex-wrap items-center gap-3 rounded-xl border border-white/[0.07] bg-white/[0.02] px-3.5 py-2.5">
                <div className="min-w-0 flex-1">
                  <div className="truncate text-[13px] font-medium text-slate-100">{m.name}</div>
                  <div className="truncate text-[11.5px] text-slate-500">{m.email} · joined {relativeTime(m.createdAt)}</div>
                </div>
                {isAdmin ? (
                  <select
                    className="input h-8 w-28 text-xs"
                    aria-label={`Role for ${m.email}`}
                    value={m.role}
                    disabled={changeRole.isPending || remove.isPending}
                    onChange={(e) => changeRole.mutate({ userId: m.userId, role: e.target.value as Role })}
                  >
                    {(['OWNER', 'ADMIN', 'MEMBER'] as Role[]).map((r) => (
                      <option key={r} value={r}>{r}</option>
                    ))}
                  </select>
                ) : (
                  <Badge tone={m.role === 'OWNER' ? 'mint' : m.role === 'ADMIN' ? 'sky' : 'zinc'}>{m.role}</Badge>
                )}
                {isAdmin && (
                  <Button size="sm" variant="danger" loading={remove.isPending && remove.variables === m.userId}
                    onClick={() => remove.mutate(m.userId)} aria-label={`Remove ${m.email}`}>
                    <Trash2 className="h-3.5 w-3.5" />
                  </Button>
                )}
              </div>
            ))}
          </div>
        </Panel>

        <div className="space-y-4">
          {isAdmin && (
            <Panel className="p-5">
              <div className="mb-3 flex items-center gap-2">
                <UserPlus className="h-4 w-4 text-emerald-300" />
                <h2 className="text-sm font-semibold text-white">Add member</h2>
              </div>
              <div className="space-y-3">
                <div>
                  <label className="label" htmlFor="team-email">Email</label>
                  <input id="team-email" type="email" className="input" placeholder="teammate@company.com"
                    value={email} onChange={(e) => setEmail(e.target.value)} />
                </div>
                <div>
                  <label className="label" htmlFor="team-name">Name (new accounts only)</label>
                  <input id="team-name" className="input" placeholder="Full name"
                    value={name} onChange={(e) => setName(e.target.value)} />
                </div>
                <div>
                  <label className="label" htmlFor="team-password">Password (new accounts; generated if blank)</label>
                  <input id="team-password" type="password" className="input" placeholder="Leave blank to generate"
                    value={password} onChange={(e) => setPassword(e.target.value)} />
                </div>
                <div>
                  <label className="label" htmlFor="team-role">Role</label>
                  <select id="team-role" className="input" value={role} onChange={(e) => setRole(e.target.value as Role)}>
                    {(['MEMBER', 'ADMIN', 'OWNER'] as Role[]).map((r) => (
                      <option key={r} value={r}>{r} — {ROLE_DESCRIPTIONS[r].split('—')[0].trim()}</option>
                    ))}
                  </select>
                </div>
                <Button variant="primary" loading={add.isPending} disabled={!email.trim()}
                  onClick={() => add.mutate()}>
                  <KeyRound className="h-4 w-4" /> Add to team
                </Button>
              </div>
            </Panel>
          )}
          <Panel className="p-5">
            <h2 className="mb-3 text-sm font-semibold text-white">Roles</h2>
            <div className="space-y-2.5">
              {(['OWNER', 'ADMIN', 'MEMBER'] as Role[]).map((r) => (
                <div key={r} className="text-[12.5px] leading-relaxed text-slate-400">
                  <Badge tone={r === 'OWNER' ? 'mint' : r === 'ADMIN' ? 'sky' : 'zinc'}>{r}</Badge>
                  <div className="mt-1">{ROLE_DESCRIPTIONS[r]}</div>
                </div>
              ))}
            </div>
          </Panel>
        </div>
      </div>
    </div>
  )
}
