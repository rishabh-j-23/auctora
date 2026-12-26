import { useEffect, useRef, useState } from 'react'
import { NavLink, Outlet, useLocation, useNavigate } from 'react-router-dom'
import { useQuery, useQueryClient } from '@tanstack/react-query'
import {
  BookOpen,
  Bot,
  Check,
  ChevronsUpDown,
  FlaskConical,
  Inbox,
  KeyRound,
  LayoutDashboard,
  LogOut,
  Menu,
  Plus,
  ScrollText,
  Settings,
  SlidersHorizontal,
  Users,
  Wrench,
  X,
} from 'lucide-react'
import { api, errorMessage, getToken } from '../lib/api'
import { useAuth } from '../lib/auth'
import type { Approval } from '../lib/types'
import { Button, Modal } from './ui'

interface NavItem {
  to: string
  label: string
  icon: typeof LayoutDashboard
  end?: boolean
  badge?: number
  adminOnly?: boolean
}

function useWorkspaceEvents(workspaceId: string | undefined, onEvent: () => void) {
  const handlerRef = useRef(onEvent)
  useEffect(() => {
    handlerRef.current = onEvent
  }, [onEvent])

  useEffect(() => {
    if (!workspaceId) return
    let cancelled = false
    const controller = new AbortController()
    const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms))

    async function connect() {
      while (!cancelled) {
        try {
          const token = getToken()
          const res = await fetch(`/api/workspaces/${workspaceId}/events`, {
            headers: {
              Accept: 'text/event-stream',
              ...(token ? { Authorization: `Bearer ${token}` } : {}),
            },
            signal: controller.signal,
          })
          if (!res.ok || !res.body) {
            await sleep(6000)
            continue
          }
          const reader = res.body.getReader()
          const decoder = new TextDecoder()
          let buffer = ''
          while (!cancelled) {
            const { value, done } = await reader.read()
            if (done) break
            buffer += decoder.decode(value, { stream: true })
            let boundary = buffer.indexOf('\n\n')
            while (boundary !== -1) {
              const frame = buffer.slice(0, boundary)
              buffer = buffer.slice(boundary + 2)
              boundary = buffer.indexOf('\n\n')
              if (frame.includes('data:')) {
                handlerRef.current()
              }
            }
          }
        } catch {
          if (cancelled) break
        }
        await sleep(4000)
      }
    }

    void connect()
    return () => {
      cancelled = true
      controller.abort()
    }
  }, [workspaceId])
}

interface WorkspaceSummary {
  id: string
  name: string
  role?: string
}

function WorkspaceSwitcher({
  workspace,
  workspaces,
  onSwitch,
  onCreate,
}: {
  workspace: WorkspaceSummary | null
  workspaces: WorkspaceSummary[]
  onSwitch: (id: string) => void
  onCreate: () => void
}) {
  const [open, setOpen] = useState(false)
  const ref = useRef<HTMLDivElement>(null)

  useEffect(() => {
    if (!open) return
    const onDown = (e: MouseEvent) => {
      if (ref.current && !ref.current.contains(e.target as Node)) setOpen(false)
    }
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') setOpen(false)
    }
    window.addEventListener('mousedown', onDown)
    window.addEventListener('keydown', onKey)
    return () => {
      window.removeEventListener('mousedown', onDown)
      window.removeEventListener('keydown', onKey)
    }
  }, [open])

  return (
    <div className="relative" ref={ref}>
      <button
        type="button"
        aria-haspopup="menu"
        aria-expanded={open}
        onClick={() => setOpen((v) => !v)}
        className="flex w-full cursor-pointer items-center gap-2.5 rounded-xl border border-white/[0.07] bg-white/[0.03] px-3 py-2.5 text-left transition-colors hover:bg-white/[0.06]"
      >
        <span className="flex h-7 w-7 shrink-0 items-center justify-center rounded-lg bg-gradient-to-br from-emerald-400/25 to-sky-400/20 text-[11px] font-semibold text-emerald-200 ring-1 ring-inset ring-emerald-400/25">
          {(workspace?.name ?? 'W').slice(0, 1).toUpperCase()}
        </span>
        <span className="min-w-0 flex-1">
          <span className="block truncate text-[13px] font-medium text-slate-100">{workspace?.name ?? 'No workspace'}</span>
          <span className="block text-[10px] font-semibold uppercase tracking-[0.1em] text-slate-500">
            {workspace?.role ?? '—'}
          </span>
        </span>
        <ChevronsUpDown className="h-3.5 w-3.5 shrink-0 text-slate-500" />
      </button>
      {open && (
        <div
          role="menu"
          className="animate-fade-up absolute left-0 right-0 top-[calc(100%+6px)] z-40 overflow-hidden rounded-xl border border-white/10 bg-[#10141d] p-1.5 shadow-2xl shadow-black/60"
        >
          <div className="px-2 pb-1 pt-1.5 text-[10px] font-semibold uppercase tracking-[0.1em] text-slate-500">
            Workspaces
          </div>
          {workspaces.map((w) => (
            <button
              key={w.id}
              type="button"
              role="menuitem"
              onClick={() => {
                onSwitch(w.id)
                setOpen(false)
              }}
              className="flex w-full cursor-pointer items-center justify-between gap-2 rounded-lg px-2 py-1.5 text-left text-[13px] text-slate-200 hover:bg-white/[0.06]"
            >
              <span className="truncate">{w.name}</span>
              {w.id === workspace?.id && <Check className="h-3.5 w-3.5 shrink-0 text-emerald-300" />}
            </button>
          ))}
          <div className="my-1 h-px bg-white/[0.07]" />
          <button
            type="button"
            role="menuitem"
            onClick={() => {
              setOpen(false)
              onCreate()
            }}
            className="flex w-full cursor-pointer items-center gap-2 rounded-lg px-2 py-1.5 text-left text-[13px] text-emerald-300 hover:bg-emerald-400/10"
          >
            <Plus className="h-3.5 w-3.5" /> New workspace
          </button>
        </div>
      )}
    </div>
  )
}

function NavGroups({
  groups,
  onNavigate,
}: {
  groups: { label: string; items: NavItem[] }[]
  onNavigate?: () => void
}) {
  return (
    <div className="space-y-5">
      {groups.map((group) => (
        <div key={group.label}>
          <div className="px-3 pb-1.5 text-[11px] font-semibold uppercase tracking-[0.12em] text-slate-500">
            {group.label}
          </div>
          <div className="space-y-0.5">
            {group.items.map((item) => (
              <NavLink
                key={item.to}
                to={item.to}
                end={item.end}
                onClick={onNavigate}
                className={({ isActive }) =>
                  `group flex items-center gap-2.5 rounded-lg px-3 py-2 text-[13px] font-medium transition-colors ${
                    isActive
                      ? 'bg-emerald-400/[0.1] text-emerald-200 ring-1 ring-inset ring-emerald-400/20'
                      : 'text-slate-400 hover:bg-white/[0.04] hover:text-slate-200'
                  }`
                }
              >
                <item.icon className="h-4 w-4 shrink-0" strokeWidth={1.9} />
                <span className="flex-1">{item.label}</span>
                {item.badge ? (
                  <span className="rounded-full bg-amber-400/15 px-1.5 py-0.5 text-[10px] font-semibold text-amber-300 ring-1 ring-inset ring-amber-400/25">
                    {item.badge}
                  </span>
                ) : null}
              </NavLink>
            ))}
          </div>
        </div>
      ))}
    </div>
  )
}

export default function Layout() {
  const { user, workspace, workspaces, logout, switchWorkspace, refresh } = useAuth()
  const navigate = useNavigate()
  const location = useLocation()
  const queryClient = useQueryClient()
  const [createOpen, setCreateOpen] = useState(false)
  const [mobileOpen, setMobileOpen] = useState(false)
  const [newName, setNewName] = useState('')
  const [createError, setCreateError] = useState<string | null>(null)
  const [creating, setCreating] = useState(false)
  const wsId = workspace?.id

  const { data: pending } = useQuery({
    queryKey: ['approvals', wsId, 'pending-count'],
    queryFn: () => api<Approval[]>(`/api/workspaces/${wsId}/approvals?status=PENDING`),
    enabled: Boolean(wsId),
    refetchInterval: 5000,
  })
  const pendingCount = pending?.length ?? 0

  useWorkspaceEvents(wsId, () => {
    void queryClient.invalidateQueries({ queryKey: ['approvals'] })
    void queryClient.invalidateQueries({ queryKey: ['overview'] })
    void queryClient.invalidateQueries({ queryKey: ['audit'] })
    void queryClient.invalidateQueries({ queryKey: ['playground'] })
  })

  useEffect(() => setMobileOpen(false), [location.pathname])

  useEffect(() => {
    if (!mobileOpen) return
    const previousOverflow = document.body.style.overflow
    document.body.style.overflow = 'hidden'
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') setMobileOpen(false)
    }
    window.addEventListener('keydown', onKey)
    return () => {
      document.body.style.overflow = previousOverflow
      window.removeEventListener('keydown', onKey)
    }
  }, [mobileOpen])

  const groups: { label: string; items: NavItem[] }[] = [
    {
      label: 'Operate',
      items: [
        { to: '/', label: 'Overview', icon: LayoutDashboard, end: true },
        { to: '/playground', label: 'Playground', icon: FlaskConical },
        { to: '/approvals', label: 'Approvals', icon: Inbox, badge: pendingCount },
      ],
    },
    {
      label: 'Configure',
      items: [
        { to: '/agents', label: 'Agents', icon: Bot },
        { to: '/tools', label: 'Tools', icon: Wrench },
        { to: '/credentials', label: 'Credentials', icon: KeyRound },
        { to: '/policy', label: 'Policy', icon: SlidersHorizontal },
        { to: '/team', label: 'Team', icon: Users },
      ],
    },
    {
      label: 'Trust',
      items: [{ to: '/audit', label: 'Audit log', icon: ScrollText }],
    },
    {
      label: 'Help',
      items: [{ to: '/docs', label: 'Guide & docs', icon: BookOpen }],
    },
  ]

  const handleCreateWorkspace = async () => {
    if (!newName.trim()) return
    setCreating(true)
    setCreateError(null)
    try {
      const created = await api<{ id: string; name: string }>('/api/workspaces', { body: { name: newName.trim() } })
      await refresh()
      switchWorkspace(created.id)
      setCreateOpen(false)
      setNewName('')
      queryClient.clear()
      navigate('/')
    } catch (err) {
      setCreateError(errorMessage(err))
    } finally {
      setCreating(false)
    }
  }

  const doLogout = () => {
    logout()
    navigate('/login')
  }

  const switcherProps = {
    workspace,
    workspaces,
    onSwitch: switchWorkspace,
    onCreate: () => setCreateOpen(true),
  }

  const initials = (user?.name || user?.email || '?')
    .split(/\s+/)
    .map((p) => p[0])
    .slice(0, 2)
    .join('')
    .toUpperCase()

  return (
    <div className="flex h-full min-h-screen bg-[#07080b] text-slate-200">
      {/* Desktop sidebar */}
      <aside className="hidden w-60 shrink-0 flex-col border-r border-white/[0.08] bg-[#0d1016] lg:flex">
        <div className="flex h-16 items-center gap-2.5 px-5">
          <BrandMark />
          <div className="leading-tight">
            <div className="text-[15px] font-semibold tracking-tight text-white">Auctora</div>
            <div className="text-[10px] font-medium uppercase tracking-[0.14em] text-slate-500">Agent authority</div>
          </div>
        </div>

        <div className="px-3">
          <WorkspaceSwitcher {...switcherProps} />
        </div>

        <nav aria-label="Main navigation" className="mt-5 flex-1 space-y-5 overflow-y-auto px-3 pb-4">
          <NavGroups groups={groups} />
        </nav>

        <div className="border-t border-white/[0.07] p-3">
          <NavLink
            to="/settings"
            className={({ isActive }) =>
              `mb-1 flex items-center gap-2.5 rounded-lg px-3 py-2 text-[13px] font-medium transition-colors ${
                isActive
                  ? 'bg-emerald-400/[0.1] text-emerald-200 ring-1 ring-inset ring-emerald-400/20'
                  : 'text-slate-400 hover:bg-white/[0.04] hover:text-slate-200'
              }`
            }
          >
            <Settings className="h-4 w-4" strokeWidth={1.9} /> Settings
          </NavLink>
          <div className="mt-1 flex items-center gap-2.5 rounded-xl px-2 py-2">
            <span className="flex h-8 w-8 shrink-0 items-center justify-center rounded-full bg-white/[0.07] text-[11px] font-semibold text-slate-200 ring-1 ring-inset ring-white/10">
              {initials}
            </span>
            <span className="min-w-0 flex-1">
              <span className="block truncate text-[13px] font-medium text-slate-200">{user?.name}</span>
              <span className="block truncate text-[11px] text-slate-500">{user?.email}</span>
            </span>
            <button
              type="button"
              onClick={doLogout}
              className="flex h-9 w-9 cursor-pointer items-center justify-center rounded-lg text-slate-500 transition-colors hover:bg-white/[0.06] hover:text-white"
              title="Sign out"
              aria-label="Sign out"
            >
              <LogOut className="h-4 w-4" />
            </button>
          </div>
        </div>
      </aside>

      {/* Main column */}
      <div className="flex min-w-0 flex-1 flex-col">
        {/* Mobile top bar */}
        <header className="flex items-center gap-3 border-b border-white/[0.08] bg-[#0d1016] px-4 py-3 lg:hidden">
          <BrandMark />
          <span className="text-sm font-semibold text-white">Auctora</span>
          <span className="min-w-0 max-w-[35vw] truncate rounded-lg bg-white/[0.04] px-2 py-1 text-xs text-slate-300">
            {workspace?.name ?? 'No workspace'}
          </span>
          <div className="ml-auto flex items-center gap-1.5">
            {pendingCount > 0 && (
              <NavLink
                to="/approvals"
                aria-label={`${pendingCount} pending approvals`}
                className="flex items-center gap-1 rounded-full bg-amber-400/15 px-2 py-1 text-[11px] font-semibold text-amber-300 ring-1 ring-inset ring-amber-400/25"
              >
                <Inbox className="h-3.5 w-3.5" /> {pendingCount}
              </NavLink>
            )}
            <button
              type="button"
              onClick={() => setMobileOpen(true)}
              aria-label="Open navigation"
              aria-expanded={mobileOpen}
              className="flex h-11 w-11 cursor-pointer items-center justify-center rounded-lg text-slate-300 transition-colors hover:bg-white/[0.06] hover:text-white"
            >
              <Menu className="h-5 w-5" />
            </button>
          </div>
        </header>

        <main className="min-w-0 flex-1 overflow-y-auto bg-[#090b10]">
          <div className="mx-auto w-full max-w-[1320px] px-4 py-6 sm:px-6 lg:px-8 lg:py-8">
            <Outlet />
          </div>
        </main>
      </div>

      {/* Mobile navigation drawer */}
      {mobileOpen && (
        <div className="fixed inset-0 z-40 lg:hidden">
          <div className="absolute inset-0 bg-black/70 backdrop-blur-sm" onClick={() => setMobileOpen(false)} />
          <div className="animate-fade-up relative flex h-full w-[min(86vw,18rem)] flex-col border-r border-white/10 bg-[#0b0e14] shadow-2xl">
            <div className="flex h-16 items-center gap-2.5 px-5">
              <BrandMark />
              <span className="text-[15px] font-semibold text-white">Auctora</span>
              <button
                type="button"
                onClick={() => setMobileOpen(false)}
                aria-label="Close navigation"
                className="ml-auto flex h-9 w-9 cursor-pointer items-center justify-center rounded-lg text-slate-400 hover:bg-white/[0.06] hover:text-white"
              >
                <X className="h-4 w-4" />
              </button>
            </div>
            <div className="px-3">
              <WorkspaceSwitcher {...switcherProps} />
            </div>
            <nav aria-label="Mobile navigation" className="mt-5 flex-1 space-y-5 overflow-y-auto px-3 pb-4">
              <NavGroups groups={groups} onNavigate={() => setMobileOpen(false)} />
              <div>
                <div className="px-3 pb-1.5 text-[10px] font-semibold uppercase tracking-[0.14em] text-slate-500">
                  Account
                </div>
                <NavLink
                  to="/settings"
                  onClick={() => setMobileOpen(false)}
                  className={({ isActive }) =>
                    `flex items-center gap-2.5 rounded-lg px-3 py-2 text-[13px] font-medium transition-colors ${
                      isActive
                        ? 'bg-emerald-400/[0.1] text-emerald-200 ring-1 ring-inset ring-emerald-400/20'
                        : 'text-slate-400 hover:bg-white/[0.04] hover:text-slate-200'
                    }`
                  }
                >
                  <Settings className="h-4 w-4" strokeWidth={1.9} /> Settings
                </NavLink>
              </div>
            </nav>
            <div className="border-t border-white/[0.07] p-3">
              <div className="flex items-center gap-2.5 rounded-xl px-2 py-2">
                <span className="flex h-8 w-8 shrink-0 items-center justify-center rounded-full bg-white/[0.07] text-[11px] font-semibold text-slate-200 ring-1 ring-inset ring-white/10">
                  {initials}
                </span>
                <span className="min-w-0 flex-1">
                  <span className="block truncate text-[13px] font-medium text-slate-200">{user?.name}</span>
                  <span className="block truncate text-[11px] text-slate-500">{user?.email}</span>
                </span>
                <button
                  type="button"
                  onClick={doLogout}
                  aria-label="Sign out"
                  className="flex h-9 w-9 cursor-pointer items-center justify-center rounded-lg text-slate-500 hover:bg-white/[0.06] hover:text-white"
                >
                  <LogOut className="h-4 w-4" />
                </button>
              </div>
            </div>
          </div>
        </div>
      )}

      <Modal
        open={createOpen}
        onClose={() => setCreateOpen(false)}
        title="Create a workspace"
        subtitle="Workspaces are isolated tenants: separate agents, tools, policies, credentials and audit logs."
      >
        <form
          onSubmit={(e) => {
            e.preventDefault()
            void handleCreateWorkspace()
          }}
          className="space-y-4"
        >
          <div>
            <label className="label" htmlFor="new-workspace-name">
              Workspace name
            </label>
            <input
              id="new-workspace-name"
              className="input"
              placeholder="e.g. Support Team"
              value={newName}
              onChange={(e) => setNewName(e.target.value)}
              autoFocus
              maxLength={80}
            />
          </div>
          {createError && <div className="text-[13px] text-rose-300" role="alert">{createError}</div>}
          <div className="flex justify-end gap-2">
            <Button type="button" variant="ghost" onClick={() => setCreateOpen(false)}>
              Cancel
            </Button>
            <Button type="submit" variant="primary" loading={creating} disabled={!newName.trim()}>
              Create workspace
            </Button>
          </div>
        </form>
      </Modal>
    </div>
  )
}

export function BrandMark({ size = 34 }: { size?: number }) {
  return (
    <span
      className="relative flex shrink-0 items-center justify-center overflow-hidden rounded-[10px] bg-gradient-to-br from-emerald-300 via-emerald-400 to-sky-500 shadow-[0_6px_20px_-8px_rgba(52,211,153,0.8)]"
      style={{ width: size, height: size }}
    >
      <svg viewBox="0 0 24 24" width={size * 0.62} height={size * 0.62} fill="none" aria-hidden="true">
        <path d="M12 3.5 20 20h-3.6l-1.5-3.4H9.1L7.6 20H4L12 3.5Zm0 5.9-2 4.6h4l-2-4.6Z" fill="#04120d" />
      </svg>
    </span>
  )
}
