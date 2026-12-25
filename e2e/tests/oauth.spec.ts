import { spawnSync } from 'node:child_process'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { expect, test } from '@playwright/test'
import { createTenant } from '../support/api'

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..')
const project = process.env.AUCTORA_E2E_PROJECT || 'auctora-e2e'

test('OAuth providers are OWNER-configured and callback rejects forged state', async ({ request }) => {
  const owner = await createTenant(request, 'oauth-owner')
  const other = await createTenant(request, 'oauth-other')
  const sql = `UPDATE memberships SET role = 'OWNER' WHERE user_id = (SELECT id FROM users WHERE email = '${owner.email}')`
  const res = spawnSync('docker',
    ['compose', '-p', project, '-f', path.join(root, 'docker-compose.yml'),
      'exec', '-T', 'postgres', 'psql', '-U', 'auctora', '-d', 'auctora', '-c', sql],
    { cwd: root, encoding: 'utf8' })
  expect(res.status, res.stderr).toBe(0)

  // First signup on a fresh stack is OWNER; later ones are ADMIN.
  const providers = await owner.api.get('/api/oauth/providers')
  expect(providers.status, providers.text).toBe(200)
  expect(providers.body).toEqual([])
  expect((await other.api.get('/api/oauth/providers')).status).toBe(403)
  expect((await other.api.put('/api/oauth/providers/custom', {
    clientId: 'x', authorizeUrl: 'https://example.com/authorize', tokenUrl: 'https://example.com/token',
  })).status).toBe(403)

  const created = await owner.api.put('/api/oauth/providers/custom', {
    clientId: 'client-123',
    clientSecret: 'secret-456',
    scopes: 'read',
    authorizeUrl: 'https://example.com/authorize',
    tokenUrl: 'https://example.com/token',
  })
  expect(created.status, created.text).toBe(200)
  expect(created.body.name).toBe('custom')
  expect(created.text).not.toContain('secret-456')
  expect((await owner.api.get('/api/oauth/providers')).body).toHaveLength(1)
  expect((await owner.api.delete('/api/oauth/providers/custom')).status).toBe(200)
  expect((await owner.api.get('/api/oauth/providers')).body).toEqual([])

  // Callback is public and rejects forged state without leaking details.
  const callback = await request.get('/api/oauth/callback?code=forged&state=unknown', {
    maxRedirects: 0,
  })
  expect(callback.status()).toBe(302)
  expect(callback.headers()['location']).toContain('oauth_invalid_state')
})
