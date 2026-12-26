import { randomUUID } from 'node:crypto'
import { expect, test } from '@playwright/test'
import { ApiClient, createTenant, TEST_PASSWORD } from '../support/api'

test('demo data can be deleted and restored without auto-reseeding', async ({ request }) => {
  const t = await createTenant(request, 'demo-clean')
  const ws = t.workspaceId
  const agents = await t.api.get(`/api/workspaces/${ws}/agents`)
  const rotated = await t.api.post(`/api/workspaces/${ws}/agents/${agents.body[0].id}/rotate-secret`)
  const exchange = await new ApiClient(request).post('/api/v1/tokens', {
    clientId: rotated.body.agent.clientId,
    clientSecret: rotated.body.clientSecret,
    intent: 'Check order 1042',
  })
  const agent = new ApiClient(request, exchange.body.accessToken)

  expect((await t.api.get(`/api/workspaces/${ws}/demo`)).body.demoDataPresent).toBe(true)
  const deleted = await t.api.delete(`/api/workspaces/${ws}/demo`)
  expect(deleted.status, deleted.text).toBe(200)
  const status = await t.api.get(`/api/workspaces/${ws}/demo`)
  expect(status.body.demoDataPresent).toBe(false)
  expect(status.body.seededCredentialPresent).toBe(false)
  expect((await t.api.get(`/api/workspaces/${ws}/credentials`)).body).toEqual([])

  const lookup = await agent.post('/gateway/v1/actions', {
    tool: 'billing.get_order',
    arguments: { orderId: '1042' },
  })
  expect(lookup.status, lookup.text).toBe(200)
  expect(lookup.body.result.found).toBe(false)
  expect((await t.api.get(`/api/workspaces/${ws}/audit?limit=300`)).text).toContain('demo.deleted')

  const reset = await t.api.post(`/api/workspaces/${ws}/demo/reset`, {})
  expect(reset.status, reset.text).toBe(200)
  const restored = await t.api.get(`/api/workspaces/${ws}/demo`)
  expect(restored.body.demoDataPresent).toBe(true)
  expect(restored.body.seededCredentialPresent).toBe(true)
  expect((await t.api.post(`/api/workspaces/${ws}/audit/verify`)).body.valid).toBe(true)
})

test('dashboard shows demo status and can delete demo data', async ({ page }) => {
  const email = `ui-demo-${randomUUID().slice(0, 10)}@example.com`
  await page.goto('/login')
  await page.getByLabel('Full name').fill('Demo UI Tester')
  await page.getByLabel('Work email').fill(email)
  await page.locator('#password').fill(TEST_PASSWORD)
  await page.locator('form button[type="submit"]').click()
  await expect(page).toHaveURL('/')

  await expect(page.getByText('Demo data deleted').first()).toBeVisible()
  await page.getByRole('button', { name: 'Reset demo data' }).click()
  await expect(page.getByText('Demo data present').first()).toBeVisible()

  await page.getByRole('link', { name: 'Settings' }).click()
  await expect(page.getByText('Demo data present').first()).toBeVisible()
  await page.getByRole('button', { name: 'Delete demo data' }).click()
  await expect(page.getByText('Demo data deleted').first()).toBeVisible()
})
