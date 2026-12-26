import type { ReactNode } from 'react'
import { Navigate, Route, Routes } from 'react-router-dom'
import Layout, { BrandMark } from './components/Layout'
import { useAuth } from './lib/auth'
import { Spinner } from './components/ui'
import Login from './pages/Login'
import OverviewPage from './pages/Overview'
import PlaygroundPage from './pages/Playground'
import ApprovalsPage from './pages/Approvals'
import AgentsPage from './pages/Agents'
import ToolsPage from './pages/Tools'
import CredentialsPage from './pages/Credentials'
import PolicyPage from './pages/Policy'
import AuditPage from './pages/Audit'
import SettingsPage from './pages/Settings'
import TeamPage from './pages/Team'
import DocsPage from './pages/Docs'

function RequireAuth({ children }: { children: ReactNode }) {
  const { token, user, loading, workspace } = useAuth()

  if (loading) {
    return (
      <div className="flex h-screen flex-col items-center justify-center gap-4 bg-[#07080b]">
        <BrandMark size={44} />
        <div className="flex items-center gap-2 text-sm text-slate-400">
          <Spinner /> Loading your workspace…
        </div>
      </div>
    )
  }
  if (!token || !user) return <Navigate to="/login" replace />
  if (!workspace) {
    return (
      <div className="flex h-screen items-center justify-center bg-[#07080b] px-6 text-center text-sm text-slate-400">
        Your account has no workspace yet. Sign out and sign up again, or create one from the workspace switcher.
      </div>
    )
  }
  return <>{children}</>
}

export default function App() {
  return (
    <Routes>
      <Route path="/login" element={<Login />} />
      <Route
        path="/"
        element={
          <RequireAuth>
            <Layout />
          </RequireAuth>
        }
      >
        <Route index element={<OverviewPage />} />
        <Route path="playground" element={<PlaygroundPage />} />
        <Route path="approvals" element={<ApprovalsPage />} />
        <Route path="agents" element={<AgentsPage />} />
        <Route path="tools" element={<ToolsPage />} />
        <Route path="credentials" element={<CredentialsPage />} />
        <Route path="policy" element={<PolicyPage />} />
        <Route path="audit" element={<AuditPage />} />
        <Route path="settings" element={<SettingsPage />} />
        <Route path="team" element={<TeamPage />} />
        <Route path="docs" element={<DocsPage />} />
        <Route path="*" element={<Navigate to="/" replace />} />
      </Route>
    </Routes>
  )
}
