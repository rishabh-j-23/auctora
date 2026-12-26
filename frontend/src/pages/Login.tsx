import { useEffect, useState } from 'react'
import { Navigate, useNavigate } from 'react-router-dom'
import { ArrowRight, Eye, EyeOff, KeyRound, Layers, ShieldCheck, Sparkles } from 'lucide-react'
import { api, errorMessage } from '../lib/api'
import { useAuth } from '../lib/auth'
import type { AuthResult } from '../lib/types'
import { BrandMark } from '../components/Layout'
import { Alert, Button } from '../components/ui'

const highlights = [
  {
    icon: ShieldCheck,
    title: 'Deterministic policy in front of every tool call',
    body: 'Allow, ask or deny by default. Structured rules, daily limits and a tamper-evident audit chain.',
  },
  {
    icon: KeyRound,
    title: 'Credentials never reach the model',
    body: 'Secrets live in an encrypted vault and are injected server-side only after a call is authorized.',
  },
  {
    icon: Sparkles,
    title: 'Intent Guard catches what policy cannot',
    body: 'When a prompt injection hijacks the agent, an unauthorized action is escalated to a human — not executed.',
  },
]

export default function Login() {
  const { token, authenticate } = useAuth()
  const navigate = useNavigate()
  const [mode, setMode] = useState<'signin' | 'signup'>('signup')
  const [name, setName] = useState('')
  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [workspaceName, setWorkspaceName] = useState('')
  const [showPassword, setShowPassword] = useState(false)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [sso, setSso] = useState<{ oidcEnabled: boolean; oidcLabel: string; oidcStartUrl: string } | null>(null)

  useEffect(() => {
    void api<{ oidcEnabled: boolean; oidcLabel: string; oidcStartUrl: string }>('/api/public/auth-options')
      .then(setSso)
      .catch(() => undefined)
  }, [])

  useEffect(() => {
    const code = new URLSearchParams(window.location.search).get('oidc')
    if (!code) return
    setBusy(true)
    void api<AuthResult>('/api/auth/oidc/exchange', { method: 'POST', body: { code } })
      .then((result) => {
        window.history.replaceState({}, '', '/login')
        authenticate(result)
        navigate('/', { replace: true })
      })
      .catch((err) => setError(errorMessage(err)))
      .finally(() => setBusy(false))
  }, [authenticate, navigate])

  if (token) return <Navigate to="/" replace />

  const submit = async (e: React.FormEvent) => {
    e.preventDefault()
    setError(null)
    setBusy(true)
    try {
      const result =
        mode === 'signup'
          ? await api<AuthResult>('/api/auth/signup', {
              method: 'POST',
              body: {
                name: name.trim(),
                email: email.trim(),
                password,
                ...(workspaceName.trim() ? { workspaceName: workspaceName.trim() } : {}),
              },
              token: null,
            })
          : await api<AuthResult>('/api/auth/login', {
              method: 'POST',
              body: { email: email.trim(), password },
              token: null,
            })
      authenticate(result)
      navigate('/', { replace: true })
    } catch (err) {
      setError(errorMessage(err))
    } finally {
      setBusy(false)
    }
  }

  const switchMode = (next: 'signin' | 'signup') => {
    setMode(next)
    setError(null)
  }

  return (
    <div className="grid min-h-screen lg:grid-cols-[1.1fr_1fr]">
      {/* Hero */}
      <div className="grid-glow relative hidden flex-col justify-between overflow-hidden border-r border-white/[0.07] p-10 lg:flex xl:p-14">
        <div className="flex items-center gap-3">
          <BrandMark size={38} />
          <span className="text-lg font-semibold tracking-tight text-white">Auctora</span>
          <span className="ml-2 rounded-full border border-white/10 bg-white/[0.03] px-2.5 py-0.5 text-[10px] font-semibold uppercase tracking-[0.14em] text-slate-400">
            Open source · Apache-2.0
          </span>
        </div>

        <div className="max-w-xl">
          <h1 className="text-[42px] font-semibold leading-[1.08] tracking-[-0.03em] text-white xl:text-[52px]">
            Your agents act with your authority —
            <span className="bg-gradient-to-r from-emerald-300 via-emerald-200 to-sky-300 bg-clip-text text-transparent"> never your keys.</span>
          </h1>
          <p className="mt-5 max-w-lg text-[15px] leading-relaxed text-slate-400">
            Auctora is a delegated-authority layer between your AI agents and the tools they call. Every action is
            checked against policy, scoped to what the human actually asked for, and recorded in an auditable chain.
          </p>

          <div className="mt-9 space-y-5">
            {highlights.map((h) => (
              <div key={h.title} className="flex gap-3.5">
                <div className="mt-0.5 flex h-9 w-9 shrink-0 items-center justify-center rounded-xl bg-emerald-400/[0.08] text-emerald-300 ring-1 ring-inset ring-emerald-400/20">
                  <h.icon className="h-4.5 w-4.5" strokeWidth={1.9} />
                </div>
                <div>
                  <div className="text-sm font-medium text-slate-100">{h.title}</div>
                  <div className="mt-0.5 text-[13px] leading-relaxed text-slate-400">{h.body}</div>
                </div>
              </div>
            ))}
          </div>
        </div>

        <div className="flex items-center gap-2 text-xs text-slate-500">
          <Layers className="h-3.5 w-3.5" />
          Self-host with Docker — multi-tenant from day one, bring your own LLM key.
        </div>
      </div>

      {/* Form */}
      <div className="flex items-center justify-center p-6 sm:p-10">
        <div className="w-full max-w-sm">
          <div className="mb-8 flex items-center gap-3 lg:hidden">
            <BrandMark size={36} />
            <span className="text-lg font-semibold tracking-tight text-white">Auctora</span>
          </div>

          <div className="mb-6">
            <h2 className="text-2xl font-semibold tracking-tight text-white">
              {mode === 'signup' ? 'Create your workspace' : 'Welcome back'}
            </h2>
            <p className="mt-1.5 text-sm text-slate-400">
              {mode === 'signup'
                ? 'Sign up for a blank workspace, then define your own tools or restore the demo template in Settings.'
                : 'Sign in to manage agents, approvals and your audit trail.'}
            </p>
          </div>

          <div className="mb-5 grid grid-cols-2 gap-1 rounded-xl border border-white/[0.07] bg-white/[0.02] p-1">
            <button
              type="button"
              onClick={() => switchMode('signup')}
              className={`cursor-pointer rounded-lg py-1.5 text-[13px] font-medium transition-colors ${
                mode === 'signup' ? 'bg-white/[0.08] text-white' : 'text-slate-400 hover:text-slate-200'
              }`}
            >
              Create account
            </button>
            <button
              type="button"
              onClick={() => switchMode('signin')}
              className={`cursor-pointer rounded-lg py-1.5 text-[13px] font-medium transition-colors ${
                mode === 'signin' ? 'bg-white/[0.08] text-white' : 'text-slate-400 hover:text-slate-200'
              }`}
            >
              Sign in
            </button>
          </div>

          <form onSubmit={submit} className="space-y-4">
            {mode === 'signup' && (
              <div>
                <label className="label" htmlFor="name">
                  Full name
                </label>
                <input
                  id="name"
                  className="input"
                  placeholder="Priya Sharma"
                  value={name}
                  onChange={(e) => setName(e.target.value)}
                  autoComplete="name"
                  required
                  maxLength={120}
                />
              </div>
            )}
            {mode === 'signup' && (
              <div>
                <label className="label" htmlFor="workspace-name">
                  Workspace name <span className="normal-case tracking-normal text-slate-500">(optional)</span>
                </label>
                <input
                  id="workspace-name"
                  className="input"
                  placeholder="My Workspace"
                  value={workspaceName}
                  onChange={(e) => setWorkspaceName(e.target.value)}
                  maxLength={100}
                />
              </div>
            )}
            <div>
              <label className="label" htmlFor="email">
                Work email
              </label>
              <input
                id="email"
                className="input"
                type="email"
                placeholder="you@company.com"
                value={email}
                onChange={(e) => setEmail(e.target.value)}
                autoComplete="email"
                required
              />
            </div>
            <div>
              <label className="label" htmlFor="password">
                Password
              </label>
              <div className="relative">
                <input
                  id="password"
                  className="input pr-10"
                  type={showPassword ? 'text' : 'password'}
                  placeholder={mode === 'signup' ? 'At least 8 characters' : 'Your password'}
                  value={password}
                  onChange={(e) => setPassword(e.target.value)}
                  autoComplete={mode === 'signup' ? 'new-password' : 'current-password'}
                  required
                  minLength={mode === 'signup' ? 8 : undefined}
                />
                <button
                  type="button"
                  onClick={() => setShowPassword((v) => !v)}
                  className="absolute right-2.5 top-1/2 -translate-y-1/2 cursor-pointer text-slate-500 hover:text-slate-300"
                  aria-label={showPassword ? 'Hide password' : 'Show password'}
                >
                  {showPassword ? <EyeOff className="h-4 w-4" /> : <Eye className="h-4 w-4" />}
                </button>
              </div>
            </div>

            {error && <Alert tone="rose">{error}</Alert>}

            <Button type="submit" variant="primary" size="lg" loading={busy} className="w-full">
              {mode === 'signup' ? 'Create workspace' : 'Sign in'}
              {!busy && <ArrowRight className="h-4 w-4" />}
            </Button>
          </form>

          {sso?.oidcEnabled && (
            <div className="mt-4">
              <div className="mb-3 flex items-center gap-3 text-[11px] uppercase tracking-[0.12em] text-slate-500">
                <span className="h-px flex-1 bg-white/[0.07]" /> or <span className="h-px flex-1 bg-white/[0.07]" />
              </div>
              <a
                href={sso.oidcStartUrl}
                className="inline-flex h-11 w-full items-center justify-center gap-2 rounded-lg border border-white/10 bg-white/[0.06] px-5 text-sm font-medium text-slate-100 transition-colors hover:bg-white/[0.1]"
              >
                <ShieldCheck className="h-4 w-4 text-emerald-300" /> {sso.oidcLabel}
              </a>
            </div>
          )}

          <div className="mt-6 rounded-xl border border-white/[0.07] bg-white/[0.02] px-3.5 py-3 text-[12px] leading-relaxed text-slate-400">
            <span className="font-medium text-slate-300">No LLM key? No problem.</span> The Playground ships with
            scripted scenarios — including a prompt-injection demo — that run through the real gateway pipeline with
            no external API calls.
          </div>
        </div>
      </div>
    </div>
  )
}
