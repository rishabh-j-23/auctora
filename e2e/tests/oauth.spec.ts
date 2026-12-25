import { expect, test } from '@playwright/test'
import { createTenant } from '../support/api'

test('OAuth connector endpoints are tenant-scoped and gated on BYO provider config', async ({ request }) => {
  const t = await createTenant(request, 'oauth')
  const ws = t.workspaceId

  const list = await t.api.get(`/api/workspaces/${ws}/oauth`)
  expect(list.status, list.text).toBe(200)
  expect(list.body).toEqual([])

  // No OAuth app credentials configured on the E2E stack -> provider is not active.
  const start = await t.api.post(`/api/workspaces/${ws}/oauth/github/start`, {})
  expect(start.status, start.text).toBe(400)
  expect(start.body.error).toBe('oauth_not_configured')

  // Callback is public and rejects forged state without leaking details.
  const callback = await request.get('/api/oauth/callback?code=forged&state=unknown', {
    maxRedirects: 0,
  })
  expect(callback.status()).toBe(302)
  expect(callback.headers()['location']).toContain('oauth_invalid_state')
})
