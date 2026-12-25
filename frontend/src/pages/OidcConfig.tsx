import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Save, ShieldCheck } from 'lucide-react'
import type { OidcSettings, OidcSettingsUpdate } from '@auctora/sdk'
import { client, errorMessage } from '../lib/api'
import { Alert, Badge, Button, Panel, Skeleton } from '../components/ui'

/** OWNER-managed OIDC IdP configuration; no restart or environment variables required. */
export function OidcPanel({ isOwner }: { isOwner: boolean }) {
  const queryClient = useQueryClient()
  const [notice, setNotice] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)

  const query = useQuery({
    queryKey: ['oidc-settings'],
    queryFn: () => client().getOidcSettings(),
    enabled: isOwner,
  })

  const save = useMutation({
    mutationFn: (update: OidcSettingsUpdate) => client().updateOidcSettings(update),
    onMutate: () => { setError(null); setNotice(null) },
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ['oidc-settings'] })
      setNotice('OIDC settings saved. The Sign in with SSO button updates immediately.')
    },
    onError: (err) => setError(errorMessage(err)),
  })

  return (
    <Panel className="p-5">
      <div className="mb-1 flex flex-wrap items-center gap-2">
        <ShieldCheck className="h-4 w-4 text-violet-300" />
        <h2 className="text-sm font-semibold text-white">OIDC / SSO identity provider</h2>
        {isOwner ? <Badge tone="mint" dot>OWNER</Badge> : <Badge tone="zinc">OWNER only</Badge>}
      </div>
      <p className="mb-4 max-w-2xl text-[13px] leading-relaxed text-slate-400">
        Configure your organization&apos;s OIDC issuer and OAuth client so dashboard users can sign in with SSO.
        The client secret is encrypted at rest and never returned to the browser.
      </p>
      {!isOwner && <Alert tone="amber">Only an OWNER can configure the identity provider.</Alert>}
      {isOwner && query.isLoading && <div className="space-y-3"><Skeleton className="h-10" /><Skeleton className="h-10" /></div>}
      {isOwner && query.error && <Alert tone="rose">{errorMessage(query.error)}</Alert>}
      {isOwner && query.data && (
        <OidcForm key={JSON.stringify(query.data)} initial={query.data} saving={save.isPending}
          onSave={(update) => save.mutate(update)} />
      )}
      {error && <div className="mt-4"><Alert tone="rose">{error}</Alert></div>}
      {notice && <div className="mt-4"><Alert tone="mint">{notice}</Alert></div>}
    </Panel>
  )
}

function OidcForm({ initial, saving, onSave }: {
  initial: OidcSettings
  saving: boolean
  onSave: (update: OidcSettingsUpdate) => void
}) {
  const [form, setForm] = useState({
    enabled: initial.enabled,
    issuerUri: initial.issuerUri,
    clientId: initial.clientId,
    clientSecret: '',
    scopes: initial.scopes,
    emailClaim: initial.emailClaim,
    nameClaim: initial.nameClaim,
    autoProvision: initial.autoProvision,
    loginLabel: initial.loginLabel,
  })
  const set = <K extends keyof typeof form>(key: K, value: (typeof form)[K]) =>
    setForm((prev) => ({ ...prev, [key]: value }))

  return (
    <div className="space-y-4">
      <label className="flex items-center gap-2.5 text-[13px] text-slate-200">
        <input type="checkbox" className="h-4 w-4 accent-emerald-400" checked={form.enabled}
          disabled={saving} onChange={(e) => set('enabled', e.target.checked)} />
        Enable OIDC/SSO on the login page
      </label>
      <div className="grid gap-3 sm:grid-cols-2">
        <div className="sm:col-span-2">
          <label className="label" htmlFor="oidc-issuer">Issuer URL (HTTPS)</label>
          <input id="oidc-issuer" className="input font-mono text-[12px]" placeholder="https://idp.example.com"
            value={form.issuerUri} disabled={saving} onChange={(e) => set('issuerUri', e.target.value)} />
        </div>
        <div>
          <label className="label" htmlFor="oidc-client-id">Client ID</label>
          <input id="oidc-client-id" className="input font-mono text-[13px]" value={form.clientId}
            disabled={saving} onChange={(e) => set('clientId', e.target.value)} />
        </div>
        <div>
          <label className="label" htmlFor="oidc-client-secret">
            Client secret {initial.clientSecretConfigured ? '(configured; leave blank to keep)' : '(required when enabled)'}
          </label>
          <input id="oidc-client-secret" type="password" className="input" placeholder="Write-only secret"
            value={form.clientSecret} disabled={saving} onChange={(e) => set('clientSecret', e.target.value)} />
        </div>
        <div>
          <label className="label" htmlFor="oidc-scopes">Scopes</label>
          <input id="oidc-scopes" className="input font-mono text-[12px]" value={form.scopes}
            disabled={saving} onChange={(e) => set('scopes', e.target.value)} />
        </div>
        <div>
          <label className="label" htmlFor="oidc-label">Login button label</label>
          <input id="oidc-label" className="input" value={form.loginLabel}
            disabled={saving} onChange={(e) => set('loginLabel', e.target.value)} />
        </div>
        <div>
          <label className="label" htmlFor="oidc-email-claim">Email claim</label>
          <input id="oidc-email-claim" className="input font-mono text-[12px]" value={form.emailClaim}
            disabled={saving} onChange={(e) => set('emailClaim', e.target.value)} />
        </div>
        <div>
          <label className="label" htmlFor="oidc-name-claim">Name claim</label>
          <input id="oidc-name-claim" className="input font-mono text-[12px]" value={form.nameClaim}
            disabled={saving} onChange={(e) => set('nameClaim', e.target.value)} />
        </div>
      </div>
      <label className="flex items-center gap-2.5 text-[13px] text-slate-200">
        <input type="checkbox" className="h-4 w-4 accent-emerald-400" checked={form.autoProvision}
          disabled={saving} onChange={(e) => set('autoProvision', e.target.checked)} />
        Automatically create a workspace for first-time SSO users
      </label>
      <div className="flex justify-end">
        <Button variant="primary" loading={saving}
          onClick={() => onSave({
            ...form,
            ...(form.clientSecret.trim() ? { clientSecret: form.clientSecret.trim() } : { clientSecret: undefined }),
          })}>
          <Save className="h-4 w-4" /> Save OIDC settings
        </Button>
      </div>
    </div>
  )
}
