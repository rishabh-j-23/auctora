import { createContext, useCallback, useContext, useEffect, useMemo, useState } from 'react'
import type { ReactNode } from 'react'
import { api, getToken, setToken } from './api'
import { getStoredWorkspaceId, setStoredWorkspaceId } from './format'
import type { AuthResult, MeView, User, Workspace } from './types'

interface AuthContextValue {
  token: string | null
  user: User | null
  workspaces: Workspace[]
  workspace: Workspace | null
  isAdmin: boolean
  loading: boolean
  authenticate: (result: AuthResult) => void
  logout: () => void
  switchWorkspace: (workspaceId: string) => void
  refresh: () => Promise<void>
}

const AuthContext = createContext<AuthContextValue | null>(null)

export function AuthProvider({ children }: { children: ReactNode }) {
  const [token, setTokenState] = useState<string | null>(() => getToken())
  const [user, setUser] = useState<User | null>(null)
  const [workspaces, setWorkspaces] = useState<Workspace[]>([])
  const [workspaceId, setWorkspaceId] = useState<string | null>(() => getStoredWorkspaceId())
  const [loading, setLoading] = useState<boolean>(() => Boolean(getToken()))

  const clearSession = useCallback(() => {
    setToken(null)
    setTokenState(null)
    setUser(null)
    setWorkspaces([])
    setWorkspaceId(null)
    setStoredWorkspaceId(null)
    setLoading(false)
  }, [])

  const loadMe = useCallback(
    async (activeToken: string) => {
      try {
        const me = await api<MeView>('/api/me', { token: activeToken })
        setUser(me.user)
        setWorkspaces(me.workspaces)
        const stored = getStoredWorkspaceId()
        const next = me.workspaces.find((w) => w.id === stored) ?? me.workspaces[0] ?? null
        setWorkspaceId(next?.id ?? null)
        if (next) setStoredWorkspaceId(next.id)
      } catch {
        clearSession()
      } finally {
        setLoading(false)
      }
    },
    [clearSession],
  )

  useEffect(() => {
    if (token) {
      void loadMe(token)
    } else {
      setLoading(false)
    }
    // Only run on mount / token identity changes from login.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [token])

  useEffect(() => {
    const onUnauthorized = () => clearSession()
    window.addEventListener('auctora:unauthorized', onUnauthorized)
    return () => window.removeEventListener('auctora:unauthorized', onUnauthorized)
  }, [clearSession])

  const authenticate = useCallback((result: AuthResult) => {
    setToken(result.token)
    setTokenState(result.token)
    setUser(result.user)
    setWorkspaces(result.workspaces)
    const stored = getStoredWorkspaceId()
    const next = result.workspaces.find((w) => w.id === stored) ?? result.workspaces.find((w) => w.id === result.activeWorkspaceId) ?? result.workspaces[0] ?? null
    setWorkspaceId(next?.id ?? null)
    if (next) setStoredWorkspaceId(next.id)
    setLoading(false)
  }, [])

  const logout = useCallback(() => {
    if (token) {
      void api('/api/auth/logout', { method: 'POST', token }).catch(() => undefined)
    }
    clearSession()
  }, [clearSession, token])

  const switchWorkspace = useCallback(
    (id: string) => {
      setWorkspaceId(id)
      setStoredWorkspaceId(id)
    },
    [],
  )

  const refresh = useCallback(async () => {
    const active = getToken()
    if (active) await loadMe(active)
  }, [loadMe])

  const workspace = useMemo(
    () => workspaces.find((w) => w.id === workspaceId) ?? workspaces[0] ?? null,
    [workspaces, workspaceId],
  )

  const value = useMemo<AuthContextValue>(
    () => ({
      token,
      user,
      workspaces,
      workspace,
      isAdmin: workspace?.role === 'ADMIN' || workspace?.role === 'OWNER',
      loading,
      authenticate,
      logout,
      switchWorkspace,
      refresh,
    }),
    [token, user, workspaces, workspace, loading, authenticate, logout, switchWorkspace, refresh],
  )

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>
}

export function useAuth(): AuthContextValue {
  const ctx = useContext(AuthContext)
  if (!ctx) throw new Error('useAuth must be used within AuthProvider')
  return ctx
}

/** Returns the active workspace id, throwing if used outside an authenticated layout. */
export function useWorkspaceId(): string {
  const { workspace } = useAuth()
  if (!workspace) throw new Error('No active workspace')
  return workspace.id
}
