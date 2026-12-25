import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { KeyRound, Save, ShieldCheck, SlidersHorizontal } from 'lucide-react'
import type { InstanceSettings, SettingsUpdate } from '@auctora/sdk'
import { client, errorMessage } from '../lib/api'
import { Alert, Badge, Button, Panel, Skeleton } from '../components/ui'

/** Instance-level runtime settings editable from the dashboard (env vars provide initial defaults). */
export function InstanceSettingsPanel({ isAdmin }: { isAdmin: boolean }) {
  const queryClient = useQueryClient()
  const [notice, setNotice] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)

  const query = useQuery({
    queryKey: ['instance-settings'],
    queryFn: () => client().getSettings(),
    enabled: isAdmin,
  })

  const save = useMutation({
    mutationFn: (update: SettingsUpdate) => client().updateSettings(update),
    onMutate: () => { setError(null); setNotice(null) },
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ['instance-settings'] })
      setNotice('Instance settings saved. Changes take effect immediately on every gateway call.')
    },
    onError: (err) => setError(errorMessage(err)),
  })

  return (
    <Panel className="p-5">
      <div className="mb-1 flex flex-wrap items-center gap-2">
        <SlidersHorizontal className="h-4 w-4 text-amber-300" />
        <h2 className="text-sm font-semibold text-white">Instance configuration</h2>
        {isAdmin ? <Badge tone="mint" dot>Admin</Badge> : <Badge tone="zinc">Admin only</Badge>}
      </div>
      <p className="mb-4 max-w-2xl text-[13px] leading-relaxed text-slate-400">
        Runtime limits, TTLs, DPoP and audit-export settings are stored in the database and take effect immediately.
        Deployment secrets (JWT signing key, master key, DB password), Spring profile, CORS origins and PostgreSQL
        RLS remain environment-only and require a restart.
      </p>
      {!isAdmin && <Alert tone="amber">Only workspace admins can view or change instance configuration.</Alert>}
      {isAdmin && query.isLoading && <div className="space-y-3"><Skeleton className="h-10" /><Skeleton className="h-10" /></div>}
      {isAdmin && query.error && <Alert tone="rose">{errorMessage(query.error)}</Alert>}
      {isAdmin && query.data && (
        <InstanceSettingsForm
          key={JSON.stringify(query.data)}
          initial={query.data}
          saving={save.isPending}
          onSave={(update) => save.mutate(update)}
        />
      )}
      {error && <div className="mt-4"><Alert tone="rose">{error}</Alert></div>}
      {notice && <div className="mt-4"><Alert tone="mint">{notice}</Alert></div>}
    </Panel>
  )
}

function InstanceSettingsForm({
  initial,
  saving,
  onSave,
}: {
  initial: InstanceSettings
  saving: boolean
  onSave: (update: SettingsUpdate) => void
}) {
  const [form, setForm] = useState({
    tokenTtlSeconds: String(initial.tokenTtlSeconds),
    approvalTtlSeconds: String(initial.approvalTtlSeconds),
    delegationMaxDepth: String(initial.delegationMaxDepth),
    dpopEnabled: initial.dpopEnabled,
    rateLimitEnabled: initial.rateLimitEnabled,
    rateLimitWindowSeconds: String(initial.rateLimitWindowSeconds),
    authPerMinute: String(initial.authPerMinute),
    tokenExchangePerMinute: String(initial.tokenExchangePerMinute),
    gatewayPerMinute: String(initial.gatewayPerMinute),
    apiPerMinute: String(initial.apiPerMinute),
    maxBodyBytes: String(initial.maxBodyBytes),
    auditExportUrl: initial.auditExportUrl,
    auditExportSecret: '',
    auditExportIntervalSeconds: String(initial.auditExportIntervalSeconds),
    auditExportBatchSize: String(initial.auditExportBatchSize),
  })

  const set = <K extends keyof typeof form>(key: K, value: (typeof form)[K]) =>
    setForm((prev) => ({ ...prev, [key]: value }))

  const num = (value: string) => Number.parseInt(value, 10)
  const submit = () => {
    onSave({
      tokenTtlSeconds: num(form.tokenTtlSeconds),
      approvalTtlSeconds: num(form.approvalTtlSeconds),
      delegationMaxDepth: num(form.delegationMaxDepth),
      dpopEnabled: form.dpopEnabled,
      rateLimitEnabled: form.rateLimitEnabled,
      rateLimitWindowSeconds: num(form.rateLimitWindowSeconds),
      authPerMinute: num(form.authPerMinute),
      tokenExchangePerMinute: num(form.tokenExchangePerMinute),
      gatewayPerMinute: num(form.gatewayPerMinute),
      apiPerMinute: num(form.apiPerMinute),
      maxBodyBytes: num(form.maxBodyBytes),
      auditExportUrl: form.auditExportUrl.trim(),
      ...(form.auditExportSecret.trim() ? { auditExportSecret: form.auditExportSecret.trim() } : {}),
      auditExportIntervalSeconds: num(form.auditExportIntervalSeconds),
      auditExportBatchSize: num(form.auditExportBatchSize),
    })
  }

  return (
    <div className="space-y-5">
      <div className="grid gap-3 sm:grid-cols-3">
        <NumberField id="cfg-token-ttl" label="Agent token TTL (s)" value={form.tokenTtlSeconds} onChange={(v) => set('tokenTtlSeconds', v)} disabled={saving} />
        <NumberField id="cfg-approval-ttl" label="Approval TTL (s)" value={form.approvalTtlSeconds} onChange={(v) => set('approvalTtlSeconds', v)} disabled={saving} />
        <NumberField id="cfg-max-depth" label="Max delegation depth" value={form.delegationMaxDepth} onChange={(v) => set('delegationMaxDepth', v)} disabled={saving} />
      </div>
      <label className="flex items-center gap-2.5 text-[13px] text-slate-200">
        <input
          type="checkbox"
          className="h-4 w-4 accent-emerald-400"
          checked={form.dpopEnabled}
          disabled={saving}
          onChange={(e) => set('dpopEnabled', e.target.checked)}
        />
        Require ES256 DPoP proofs on agent tokens and gateway calls
      </label>

      <div className="border-t border-white/[0.06] pt-4">
        <div className="mb-3 flex items-center justify-between">
          <span className="text-xs font-semibold uppercase tracking-[0.12em] text-slate-400">Edge limits</span>
          <label className="flex items-center gap-2 text-xs text-slate-300">
            <input type="checkbox" className="h-3.5 w-3.5 accent-emerald-400" checked={form.rateLimitEnabled}
              disabled={saving} onChange={(e) => set('rateLimitEnabled', e.target.checked)} />
            Enabled
          </label>
        </div>
        <div className="grid gap-3 sm:grid-cols-3">
          <NumberField id="cfg-window" label="Window (s)" value={form.rateLimitWindowSeconds} onChange={(v) => set('rateLimitWindowSeconds', v)} disabled={saving || !form.rateLimitEnabled} />
          <NumberField id="cfg-auth-rate" label="Auth / window" value={form.authPerMinute} onChange={(v) => set('authPerMinute', v)} disabled={saving || !form.rateLimitEnabled} />
          <NumberField id="cfg-exchange-rate" label="Token exchange / window" value={form.tokenExchangePerMinute} onChange={(v) => set('tokenExchangePerMinute', v)} disabled={saving || !form.rateLimitEnabled} />
          <NumberField id="cfg-gateway-rate" label="Gateway / window" value={form.gatewayPerMinute} onChange={(v) => set('gatewayPerMinute', v)} disabled={saving || !form.rateLimitEnabled} />
          <NumberField id="cfg-api-rate" label="API / window" value={form.apiPerMinute} onChange={(v) => set('apiPerMinute', v)} disabled={saving || !form.rateLimitEnabled} />
          <NumberField id="cfg-max-body" label="Max body bytes" value={form.maxBodyBytes} onChange={(v) => set('maxBodyBytes', v)} disabled={saving} />
        </div>
      </div>

      <div className="border-t border-white/[0.06] pt-4">
        <div className="mb-3 text-xs font-semibold uppercase tracking-[0.12em] text-slate-400">Audit SIEM export</div>
        <div className="grid gap-3 sm:grid-cols-2">
          <div className="sm:col-span-2">
            <label className="label" htmlFor="cfg-export-url">HTTPS endpoint (empty disables)</label>
            <input id="cfg-export-url" className="input font-mono text-[13px]" placeholder="https://siem.example.com/auctora"
              value={form.auditExportUrl} disabled={saving} onChange={(e) => set('auditExportUrl', e.target.value)} />
          </div>
          <div>
            <label className="label" htmlFor="cfg-export-secret">
              HMAC secret {initial.auditExportSecretConfigured ? '(configured; leave blank to keep)' : '(optional)'}
            </label>
            <input id="cfg-export-secret" type="password" className="input" placeholder="Write-only secret"
              value={form.auditExportSecret} disabled={saving} onChange={(e) => set('auditExportSecret', e.target.value)} />
          </div>
          <div className="grid grid-cols-2 gap-3">
            <NumberField id="cfg-export-interval" label="Interval (s)" value={form.auditExportIntervalSeconds} onChange={(v) => set('auditExportIntervalSeconds', v)} disabled={saving} />
            <NumberField id="cfg-export-batch" label="Batch size" value={form.auditExportBatchSize} onChange={(v) => set('auditExportBatchSize', v)} disabled={saving} />
          </div>
        </div>
      </div>

      <div className="flex justify-end">
        <Button variant="primary" loading={saving} onClick={submit}>
          <Save className="h-4 w-4" /> Save instance settings
        </Button>
      </div>
    </div>
  )
}

function NumberField({ id, label, value, onChange, disabled }: {
  id: string
  label: string
  value: string
  onChange: (value: string) => void
  disabled?: boolean
}) {
  return (
    <div>
      <label className="label" htmlFor={id}>{label}</label>
      <input id={id} type="number" className="input font-mono text-[13px]" value={value}
        disabled={disabled} onChange={(e) => onChange(e.target.value)} />
    </div>
  )
}

/** OAuth connector management for configured providers (BYO OAuth apps). */
export function OAuthPanel({ ws, isAdmin }: { ws: string; isAdmin: boolean }) {
  const queryClient = useQueryClient()
  const [error, setError] = useState<string | null>(null)

  const providers = useQuery({
    queryKey: ['oauth-providers'],
    queryFn: () => client().oauthProviders(),
  })
  const connections = useQuery({
    queryKey: ['oauth-connections', ws],
    queryFn: () => client().listOAuthConnections(ws),
  })

  const start = useMutation({
    mutationFn: (provider: string) => client().startOAuth(ws, provider),
    onMutate: () => setError(null),
    onSuccess: (result) => { window.location.assign(result.authorizationUrl) },
    onError: (err) => setError(errorMessage(err)),
  })
  const disconnect = useMutation({
    mutationFn: (provider: string) => client().disconnectOAuth(ws, provider),
    onMutate: () => setError(null),
    onSuccess: () => { void queryClient.invalidateQueries({ queryKey: ['oauth-connections', ws] }) },
    onError: (err) => setError(errorMessage(err)),
  })

  return (
    <Panel className="p-5">
      <div className="mb-1 flex items-center gap-2">
        <KeyRound className="h-4 w-4 text-sky-300" />
        <h2 className="text-sm font-semibold text-white">OAuth connectors</h2>
      </div>
      <p className="mb-4 max-w-2xl text-[13px] leading-relaxed text-slate-400">
        Connect a provider with your own OAuth app to broker third-party access tokens server-side. Refresh tokens are
        encrypted in this workspace&apos;s vault and never exposed to the browser or audit log.
      </p>
      {error && <div className="mb-3"><Alert tone="rose">{error}</Alert></div>}
      {providers.isLoading && <Skeleton className="h-10" />}
      {providers.data?.length === 0 && (
        <Alert tone="amber">No OAuth providers are configured on this deployment. Set AUCTORA_OAUTH_&lt;PROVIDER&gt;_CLIENT_ID and _CLIENT_SECRET to enable GitHub or Google.</Alert>
      )}
      {(providers.data ?? []).map((provider) => (
        <div key={provider} className="mb-3 flex items-center justify-between gap-3 rounded-xl border border-white/[0.07] bg-white/[0.02] px-3.5 py-2.5">
          <div className="flex items-center gap-2">
            <ShieldCheck className="h-4 w-4 text-emerald-300" />
            <span className="text-[13px] font-medium capitalize text-slate-100">{provider}</span>
          </div>
          <Button size="sm" variant="secondary" loading={start.isPending && start.variables === provider}
            disabled={!isAdmin} onClick={() => start.mutate(provider)}>
            Connect
          </Button>
        </div>
      ))}
      {(connections.data ?? []).length > 0 && (
        <div className="mt-4 border-t border-white/[0.06] pt-4">
          <div className="label">Connected accounts</div>
          <div className="space-y-2">
            {(connections.data ?? []).map((c) => (
              <div key={c.credentialId} className="flex items-center justify-between gap-3 rounded-xl border border-white/[0.06] px-3 py-2">
                <div className="min-w-0">
                  <div className="truncate text-[13px] font-medium text-slate-200">{c.name}</div>
                  <div className="text-[11px] text-slate-500">{c.hint}</div>
                </div>
                <Button size="sm" variant="danger" loading={disconnect.isPending && disconnect.variables === c.provider}
                  disabled={!isAdmin} onClick={() => disconnect.mutate(c.provider)}>
                  Disconnect
                </Button>
              </div>
            ))}
          </div>
        </div>
      )}
    </Panel>
  )
}
