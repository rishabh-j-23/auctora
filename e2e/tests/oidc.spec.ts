import { spawnSync } from 'node:child_process'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { expect, test } from '@playwright/test'
import { ApiClient, createTenant } from '../support/api'

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..')
const project = process.env.AUCTORA_E2E_PROJECT || 'auctora-e2e'

test('OIDC SSO is OWNER-configured and exchange rejects invalid codes', async ({ request }) => {
  const api = new ApiClient(request)
  const options = await api.get('/api/public/auth-options')
  expect(options.status, options.text).toBe(200)
  expect(options.body.oidcEnabled).toBe(false)
  expect(options.body.oidcStartUrl).toBe('/oauth2/authorization/oidc')

  const owner = await createTenant(request, 'oidc-owner')
  const other = await createTenant(request, 'oidc-other')
  const sql = `UPDATE memberships SET role = 'OWNER' WHERE user_id = (SELECT id FROM users WHERE email = '${owner.email}')`
  const res = spawnSync('docker',
    ['compose', '-p', project, '-f', path.join(root, 'docker-compose.yml'),
      'exec', '-T', 'postgres', 'psql', '-U', 'auctora', '-d', 'auctora', '-c', sql],
    { cwd: root, encoding: 'utf8' })
  expect(res.status, res.stderr).toBe(0)

  expect((await owner.api.get('/api/oidc/settings')).body.enabled).toBe(false)
  expect((await other.api.get('/api/oidc/settings')).status).toBe(403)
  expect((await other.api.put('/api/oidc/settings', { enabled: true })).status).toBe(403)

  const saved = await owner.api.put('/api/oidc/settings', {
    enabled: true,
    issuerUri: 'https://idp.example.com',
    clientId: 'client-123',
    clientSecret: 'secret-456',
    loginLabel: 'Acme SSO',
  })
  expect(saved.status, saved.text).toBe(200)
  expect(saved.body.clientSecretConfigured).toBe(true)
  expect(saved.text).not.toContain('secret-456')
  const liveOptions = await api.get('/api/public/auth-options')
  expect(liveOptions.body.oidcEnabled).toBe(true)
  expect(liveOptions.body.oidcLabel).toBe('Acme SSO')
  expect((await owner.api.put('/api/oidc/settings', { enabled: false })).status).toBe(200)

  const exchange = await api.post('/api/auth/oidc/exchange', { code: 'forged-code' })
  expect(exchange.status).toBe(401)
  expect(exchange.body.error).toBe('invalid_oidc_code')
})
