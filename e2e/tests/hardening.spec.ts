import { expect, test } from '@playwright/test'

/** Verifies M2 edge hardening on the deployed prod image. */
test('security headers and rate-limit headers are present on deployed responses', async ({ request }) => {
  for (const path of ['/', '/playground', '/api/me', '/actuator/health']) {
    const res = await request.get(path)
    const headers = res.headers()
    expect(headers['x-content-type-options'], `${path} nosniff`).toBe('nosniff')
    expect(headers['x-frame-options'], `${path} frame-options`).toBe('DENY')
    expect(headers['referrer-policy'], `${path} referrer-policy`).toBe('no-referrer')
    expect(headers['content-security-policy'], `${path} csp`).toContain("frame-ancestors 'none'")
    expect(headers['permissions-policy'], `${path} permissions-policy`).toContain('camera=()')
  }

  const loginRes = await request.post('/api/auth/login', {
    data: { email: 'nobody@example.com', password: 'wrong' },
  })
  expect(loginRes.status()).toBe(401)
  expect(loginRes.headers()['x-ratelimit-limit']).toBeTruthy()
  expect(Number(loginRes.headers()['x-ratelimit-remaining'])).toBeGreaterThanOrEqual(0)
  expect(loginRes.headers()['x-ratelimit-reset']).toBeTruthy()

  const gw = await request.post('/gateway/v1/actions', {
    data: { tool: 'billing.get_order', arguments: { orderId: '1042' } },
  })
  expect(gw.status()).toBe(401)
  expect(gw.headers()['x-ratelimit-limit']).toBeTruthy()
})

test('oversized request bodies are rejected with 413 payload_too_large', async ({ request }) => {
  const res = await request.post('/api/auth/signup', {
    data: JSON.stringify({ padding: 'x'.repeat(300_000) }),
    headers: { 'Content-Type': 'application/json' },
  })
  expect(res.status()).toBe(413)
  expect((await res.json()).error).toBe('payload_too_large')
})
