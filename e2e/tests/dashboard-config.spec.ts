import { randomUUID } from 'node:crypto'
import { expect, test } from '@playwright/test'
import { ApiClient, TEST_PASSWORD } from '../support/api'

test('dashboard exposes instance settings, OAuth connectors, copilot and shadow mode', async ({ page, request }) => {
  const email = `cfg-${randomUUID().slice(0, 10)}@example.com`
  await page.goto('/login')
  await page.getByLabel('Full name').fill('Config Tester')
  await page.getByLabel('Work email').fill(email)
  await page.locator('#password').fill(TEST_PASSWORD)
  await page.locator('form button[type="submit"]').click()
  await expect(page).toHaveURL('/')

  await page.getByRole('link', { name: 'Settings' }).click()
  await expect(page.getByRole('heading', { name: 'Instance configuration' })).toBeVisible()
  await expect(page.getByText('No OAuth providers are configured')).toBeVisible()

  await page.getByLabel('Agent token TTL (s)').fill('120')
  await page.getByRole('button', { name: 'Save instance settings' }).click()
  await expect(page.getByText('Instance settings saved.')).toBeVisible()

  const login = await request.post('/api/auth/login', { data: { email, password: TEST_PASSWORD } })
  const human = new ApiClient(request, (await login.json()).token)
  const settings = await human.get('/api/settings')
  expect(settings.status).toBe(200)
  expect(settings.body.tokenTtlSeconds).toBe(120)
  expect(settings.body.auditExportSecretConfigured).toBe(false)
  await human.put('/api/settings', { tokenTtlSeconds: 900 })

  await page.getByRole('link', { name: 'Policy' }).click()
  await expect(page.getByRole('heading', { name: 'Policy Copilot' })).toBeVisible()
  await expect(page.getByRole('heading', { name: 'Shadow mode' })).toBeVisible()
  await page.getByPlaceholder(/Allow read lookups/).fill('Allow read lookups and refunds up to $80, deny over $400')
  await page.getByRole('button', { name: 'Draft policy', exact: true }).click()
  await expect(page.getByText('rules drafted')).toBeVisible()
  await page.getByRole('button', { name: 'Shadow current draft' }).click()
  await expect(page.getByText('rules shadowed')).toBeVisible()
})
