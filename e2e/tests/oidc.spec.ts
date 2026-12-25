import { expect, test } from '@playwright/test'
import { ApiClient } from '../support/api'

test('OIDC SSO is opt-in and exchange rejects invalid one-time codes', async ({ request }) => {
  const api = new ApiClient(request)
  const options = await api.get('/api/public/auth-options')
  expect(options.status, options.text).toBe(200)
  expect(options.body.oidcEnabled).toBe(false)
  expect(options.body.oidcStartUrl).toBe('/oauth2/authorization/oidc')

  const exchange = await api.post('/api/auth/oidc/exchange', { code: 'forged-code' })
  expect(exchange.status).toBe(401)
  expect(exchange.body.error).toBe('invalid_oidc_code')
})
