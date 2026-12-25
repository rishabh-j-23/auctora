import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { KeyRound, Save, ShieldCheck, SlidersHorizontal } from 'lucide-react'
import type { InstanceSettings, SettingsUpdate } from '@auctora/sdk'
import { client, errorMessage } from '../lib/api'
import { Alert, Badge, Button, Panel, Skeleton } from '../components/ui'

/** Instance-level runtime settings editable from the dashboard (env vars provide initial defaults). */
export function InstanceSettingsPanel({ isOwner }: { isOwner: boolean }) {
  const queryClient = useQueryClient()
  const [notice, setNotice] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)

  const query = useQuery({
    queryKey: ['instance-settings'],
    queryFn: () => client().getSettings(),
    enabled: isOwner,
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
        {isOwner ? <Badge tone="mint" dot>OWNER</Badge> : <Badge tone="zinc">OWNER only</Badge>}
      </div>
      <p className="mb-4 max-w-2xl text-[13px] leading-relaxed text-slate-400">
        Runtime limits, TTLs, DPoP and audit-export settings are stored in the database and take effect immediately.
        Deployment secrets (JWT signing key, master key, DB password), Spring profile, CORS origins and PostgreSQL
        RLS remain environment-only and require a restart.
      </p>
      {!isOwner && <Alert tone="amber">Only an OWNER can view or change instance configuration.</Alert>}
      {isOwner && query.isLoading && <div className="space-y-3"><Skeleton className="h-10" /><Skeleton className="h-10" /></div>}
      {isOwner && query.error && <Alert tone="rose">{errorMessage(query.error)}</Alert>}
      {isOwner && query.data && (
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
    oauthRedirectUri: initial.oauthRedirectUri,
    oauthStateTtlSeconds: String(initial.oauthStateTtlSeconds),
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
      oauthRedirectUri: form.oauthRedirectUri.trim(),
      oauthStateTtlSeconds: num(form.oauthStateTtlSeconds),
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

      <div className="border-t border-white/[0.06] pt-4">
        <div className="mb-3 text-xs font-semibold uppercase tracking-[0.12em] text-slate-400">OAuth callback</div>
        <div className="grid gap-3 sm:grid-cols-2">
          <div>
            <label className="label" htmlFor="cfg-oauth-redirect">Redirect URI (empty = derived from request)</label>
            <input id="cfg-oauth-redirect" className="input font-mono text-[13px]" placeholder="https://your-host/api/oauth/callback"
              value={form.oauthRedirectUri} disabled={saving} onChange={(e) => set('oauthRedirectUri', e.target.value)} />
          </div>
          <NumberField id="cfg-oauth-state-ttl" label="State TTL (s)" value={form.oauthStateTtlSeconds} onChange={(v) => set('oauthStateTtlSeconds', v)} disabled={saving} />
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

/** OWNER-managed OAuth provider configuration and workspace connections. */
export function OAuthPanel({ ws, isAdmin, isOwner }: { ws: string; isAdmin: boolean; isOwner: boolean }) {
  const queryClient = useQueryClient()
  const [error, setError] = useState<string | null>(null)
  const [name, setName] = useState('')
  const [clientId, setClientId] = useState('')
  const [clientSecret, setClientSecret] = useState('')
  const [authorizeUrl, setAuthorizeUrl] = useState('')
  const [tokenUrl, setTokenUrl] = useState('')
  const [userInfoUrl, setUserInfoUrl] = useState('')
  const [scopes, setScopes] = useState('')

  const providers = useQuery({
    queryKey: ['oauth-providers'],
    queryFn: () => client().oauthProviders(),
    enabled: isOwner,
  })
  const connections = useQuery({
    queryKey: ['oauth-connections', ws],
    queryFn: () => client().listOAuthConnections(ws),
  })

  const invalidate = () => {
    void queryClient.invalidateQueries({ queryKey: ['oauth-providers'] })
    void queryClient.invalidateQueries({ queryKey: ['oauth-connections', ws] })
  }
  const saveProvider = useMutation({
    mutationFn: () => client().upsertOAuthProvider(name.trim(), {
      clientId: clientId.trim(),
      clientSecret: clientSecret.trim() || undefined,
      scopes: scopes.trim() || undefined,
      authorizeUrl: authorizeUrl.trim(),
      tokenUrl: tokenUrl.trim(),
      userInfoUrl: userInfoUrl.trim() || undefined,
    }),
    onMutate: () => setError(null),
    onSuccess: () => { setName(''); setClientId(''); setClientSecret(''); setAuthorizeUrl(''); setTokenUrl(''); setUserInfoUrl(''); setScopes(''); invalidate() },
    onError: (err) => setError(errorMessage(err)),
  })
  const deleteProvider = useMutation({
    mutationFn: (provider: string) => client().deleteOAuthProvider(provider),
    onMutate: () => setError(null),
    onSuccess: invalidate,
    onError: (err) => setError(errorMessage(err)),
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
        An OWNER registers OAuth providers with your own app credentials; no provider presets are bundled.
        Refresh tokens are encrypted in this workspace&apos;s vault and never exposed to the browser or audit log.
      </p>
      {error && <div className="mb-3"><Alert tone="rose">{error}</Alert></div>}
      {isOwner && providers.isLoading && <Skeleton className="h-10" />}
      {isOwner && providers.data?.length === 0 && (
        <Alert tone="amber">No OAuth providers configured yet. Add one below with your own OAuth app credentials and endpoints.</Alert>
      )}
      {(providers.data ?? []).map((provider) => (
        <div key={provider.name} className="mb-3 flex items-center justify-between gap-3 rounded-xl border border-white/[0.07] bg-white/[0.02] px-3.5 py-2.5">
          <div className="flex items-center gap-2">
            <ShieldCheck className="h-4 w-4 text-emerald-300" />
            <div>
              <div className="text-[13px] font-medium text-slate-100">{provider.name}</div>
              <div className="text-[11px] text-slate-500">{provider.clientId} · {provider.scopes || 'default scopes'}</div>
            </div>
          </div>
          <div className="flex items-center gap-2">
            <Button size="sm" variant="secondary" loading={start.isPending && start.variables === provider.name}
              disabled={!isAdmin} onClick={() => start.mutate(provider.name)}>
              Connect
            </Button>
            {isOwner && (
              <Button size="sm" variant="danger" loading={deleteProvider.isPending && deleteProvider.variables === provider.name}
                onClick={() => deleteProvider.mutate(provider.name)}>
                Delete
              </Button>
            )}
          </div>
        </div>
      ))}

      {isOwner && (
        <div className="mt-4 border-t border-white/[0.06] pt-4">
          <div className="mb-3 flex items-center gap-2 text-xs font-semibold uppercase tracking-[0.12em] text-slate-400">
            <Save className="h-3.5 w-3.5" /> Register OAuth provider (OWNER)
          </div>
          <div className="grid gap-3 sm:grid-cols-2">
            <div>
              <label className="label" htmlFor="oauth-name">Provider name</label>
              <input id="oauth-name" className="input font-mono text-[13px]" placeholder="github" value={name} onChange={(e) => setName(e.target.value)} />
            </div>
            <div>
              <label className="label" htmlFor="oauth-client-id">Client ID</label>
              <input id="oauth-client-id" className="input font-mono text-[13px]" value={clientId} onChange={(e) => setClientId(e.target.value)} />
            </div>
            <div>
              <label className="label" htmlFor="oauth-client-secret">Client secret (write-only)</label>
              <input id="oauth-client-secret" type="password" className="input" value={clientSecret} onChange={(e) => setClientSecret(e.target.value)} />
            </div>
            <div>
              <label className="label" htmlFor="oauth-scopes">Scopes</label>
              <input id="oauth-scopes" className="input font-mono text-[13px]" placeholder="read:user" value={scopes} onChange={(e) => setScopes(e.target.value)} />
            </div>
            <div>
              <label className="label" htmlFor="oauth-authorize">Authorize URL (HTTPS)</label>
              <input id="oauth-authorize" className="input font-mono text-[12px]" placeholder="https://provider.example/authorize" value={authorizeUrl} onChange={(e) => setAuthorizeUrl(e.target.value)} />
            </div>
            <div>
              <label className="label" htmlFor="oauth-token">Token URL (HTTPS)</label>
              <input id="oauth-token" className="input font-mono text-[12px]" placeholder="https://provider.example/token" value={tokenUrl} onChange={(e) => setTokenUrl(e.target.value)} />
            </div>
            <div className="sm:col-span-2">
              <label className="label" htmlFor="oauth-userinfo">User info URL (optional)</label>
              <input id="oauth-userinfo" className="input font-mono text-[12px]" placeholder="https://provider.example/user" value={userInfoUrl} onChange={(e) => setUserInfoUrl(e.target.value)} />
            </div>
          </div>
          <div className="mt-3 flex justify-end">
            <Button size="sm" variant="primary" loading={saveProvider.isPending}
              disabled={!name.trim() || !clientId.trim() || !authorizeUrl.trim() || !tokenUrl.trim()}
              onClick={() => saveProvider.mutate()}>
              Save provider
            </Button>
          </div>
        </div>
      )}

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