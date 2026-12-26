import { expect, test } from '@playwright/test'
import { ApiClient } from '../support/api'

/**
 * Verifies the deployed artifact itself: prod-profile image, PostgreSQL/Flyway startup,
 * bundled SPA with deep links and cache headers, and structured auth errors.
 */
test('deployment serves a healthy prod app and bundled dashboard', async ({ request }) => {
  const api = new ApiClient(request)

  const health = await api.get('/actuator/health')
  expect(health.status, health.text).toBe(200)
  expect(health.body.status).toBe('UP')

  const htmlRes = await request.get('/')
  expect(htmlRes.status()).toBe(200)
  const html = await htmlRes.text()
  expect(html).toContain('<title>Auctora')
  expect(html).toContain('never your keys.')
  expect(htmlRes.headers()['cache-control']).toContain('no-cache')

  const asset = html.match(/src="(\/assets\/[^"]+)"/)?.[1]
  expect(asset, 'bundled /assets entrypoint in index.html').toBeTruthy()
  const assetRes = await request.get(asset!)
  expect(assetRes.status()).toBe(200)
  expect(assetRes.headers()['cache-control']).toMatch(/public/)
  expect(assetRes.headers()['cache-control']).toMatch(/max-age=31536000/)

  // SPA deep links fall back to index.html with no-cache, not 404.
  for (const route of ['/login', '/playground', '/approvals', '/team', '/audit', '/docs']) {
    const res = await request.get(route)
    expect(res.status(), `GET ${route}`).toBe(200)
    expect(await res.text()).toContain('<div id="root"></div>')
    expect(res.headers()['cache-control']).toContain('no-cache')
  }
})

test('unauthenticated requests get structured 401 errors', async ({ request }) => {
  const api = new ApiClient(request)

  const me = await api.get('/api/me')
  expect(me.status).toBe(401)
  expect(me.body.error).toBe('unauthorized')

  const gw = await api.post('/gateway/v1/actions', {
    tool: 'billing.get_order',
    arguments: { orderId: '1042' },
  })
  expect(gw.status).toBe(401)
  expect(gw.body.error).toBe('missing_token')

  const mcp = await api.post('/gateway/mcp', {
    jsonrpc: '2.0',
    id: 1,
    method: 'tools/list',
    params: {},
  })
  expect(mcp.status).toBe(401)
})
