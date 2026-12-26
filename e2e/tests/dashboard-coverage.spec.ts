import { spawnSync } from 'node:child_process'
import { randomUUID } from 'node:crypto'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { expect, test } from '@playwright/test'
import { createTenant, TEST_PASSWORD } from '../support/api'

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..')
const project = process.env.AUCTORA_E2E_PROJECT || 'auctora-e2e'

function promoteToOwner(email: string) {
  const sql = `UPDATE memberships SET role = 'OWNER' WHERE user_id = (SELECT id FROM users WHERE email = '${email}')`
  const res = spawnSync('docker',
    ['compose', '-p', project, '-f', path.join(root, 'docker-compose.yml'),
      'exec', '-T', 'postgres', 'psql', '-U', 'auctora', '-d', 'auctora', '-c', sql],
    { cwd: root, encoding: 'utf8' })
  expect(res.status, res.stderr).toBe(0)
}

async function signupInBrowser(page: import('@playwright/test').Page, email: string) {
  await page.goto('/login')
  await page.getByLabel('Full name').fill('UI Coverage Tester')
  await page.getByLabel('Work email').fill(email)
  await page.locator('#password').fill(TEST_PASSWORD)
  await page.locator('form button[type="submit"]').click()
  await expect(page).toHaveURL('/')
}

test('agents page manages agents and delegates scoped tokens', async ({ page }) => {
  await signupInBrowser(page, `agents-ui-${randomUUID().slice(0, 10)}@example.com`)
  await page.getByRole('link', { name: 'Agents', exact: true }).click()

  await page.getByRole('button', { name: 'New agent' }).click()
  await page.locator('#agent-name').fill('Parent Agent')
  await page.getByRole('button', { name: 'Create agent' }).click()
  await expect(page.getByText('Parent Agent').first()).toBeVisible()
  await page.getByRole('button', { name: "I've stored the secret" }).click()

  await page.getByRole('button', { name: 'New agent' }).click()
  await page.locator('#agent-name').fill('Child Agent')
  await page.getByRole('button', { name: 'Create agent' }).click()
  await expect(page.getByText('Child Agent').first()).toBeVisible()
  await page.getByRole('button', { name: "I've stored the secret" }).click()

  await page.getByRole('button', { name: 'Delegate scoped token' }).click()
  await expect(page.getByText('depth 2')).toBeVisible()
  await page.getByRole('button', { name: 'Revoke subtree' }).click()
  await expect(page.getByText(/Revoked \d+ token/)).toBeVisible()
})

test('credentials page stores and deletes an encrypted credential', async ({ page }) => {
  await signupInBrowser(page, `creds-ui-${randomUUID().slice(0, 10)}@example.com`)
  await page.getByRole('link', { name: 'Credentials', exact: true }).click()
  await page.locator('#cred-name').fill('Orders API')
  await page.locator('#cred-value').fill('super-secret-credential-value')
  await page.getByRole('button', { name: 'Store credential' }).click()
  await expect(page.getByText('Orders API').first()).toBeVisible()
  await expect(page.getByText(/••••/).first()).toBeVisible()
  await page.getByRole('button', { name: 'Delete' }).click()
  await expect(page.getByText('No credentials stored')).toBeVisible()
})

test('policy editor, copilot apply and shadow draft work end to end', async ({ page, request }) => {
  const tenant = await createTenant(request, 'ui-policy')
  await page.goto('/login')
  await page.getByRole('button', { name: 'Sign in' }).click()
  await page.getByLabel('Work email').fill(tenant.email)
  await page.locator('#password').fill(tenant.password)
  await page.locator('form button[type="submit"]').click()
  await expect(page).toHaveURL('/')

  await page.getByRole('link', { name: 'Policy', exact: true }).click()
  await expect(page.getByRole('heading', { name: 'Policy Copilot' })).toBeVisible()

  await page.getByPlaceholder(/Allow read lookups/).fill('Allow read lookups and refunds up to $80, deny over $400')
  await page.getByRole('button', { name: 'Draft policy', exact: true }).click()
  await expect(page.getByText(/rules drafted/)).toBeVisible()
  await page.getByRole('button', { name: 'Apply to editor' }).click()

  await page.getByRole('button', { name: 'Shadow current draft' }).click()
  await expect(page.getByText(/rules shadowed/)).toBeVisible()
  await page.getByRole('button', { name: 'Update shadow with current draft' }).click()
  await page.getByRole('button', { name: 'Clear' }).click()

  await page.getByRole('button', { name: 'Evaluate against draft policy' }).click()
  await expect(page.getByText(/decision|ALLOW|DENY|ASK/i).first()).toBeVisible()
})

test('audit page issues and verifies a signed head-hash anchor', async ({ page, request }) => {
  const tenant = await createTenant(request, 'ui-anchor')
  await page.goto('/login')
  await page.getByRole('button', { name: 'Sign in' }).click()
  await page.getByLabel('Work email').fill(tenant.email)
  await page.locator('#password').fill(tenant.password)
  await page.locator('form button[type="submit"]').click()
  await expect(page).toHaveURL('/')

  await page.getByRole('link', { name: 'Audit log', exact: true }).click()
  await page.getByRole('button', { name: 'Issue anchor' }).click()
  await expect(page.getByText('Signed head-hash anchor')).toBeVisible()
  await page.getByRole('button', { name: 'Verify anchor' }).click()
  await expect(page.getByText(/Anchor signature valid/)).toBeVisible()
})

test('OWNER can register an OAuth provider with all fields', async ({ page }) => {
  const email = `oauth-ui-${randomUUID().slice(0, 10)}@example.com`
  await signupInBrowser(page, email)
  promoteToOwner(email)
  await page.getByRole('link', { name: 'Settings', exact: true }).click()
  await page.reload()
  await expect(page.getByText('Register OAuth provider (OWNER)')).toBeVisible()

  await page.locator('#oauth-name').fill('custom-idp')
  await page.locator('#oauth-client-id').fill('client-123')
  await page.locator('#oauth-client-secret').fill('client-secret-456')
  await page.locator('#oauth-authorize').fill('https://idp.example.com/authorize')
  await page.locator('#oauth-token').fill('https://idp.example.com/token')
  await page.locator('#oauth-revoke').fill('https://idp.example.com/revoke')
  await page.locator('#oauth-api-base').fill('https://api.idp.example.com')
  await page.getByRole('button', { name: 'Save provider' }).click()
  await expect(page.getByText('custom-idp').first()).toBeVisible()
  await page.getByRole('button', { name: 'Delete' }).click()
  await expect(page.getByText(/No OAuth providers configured/)).toBeVisible()
})

test('clean signup leads to built-in setup guide', async ({ page }) => {
  await signupInBrowser(page, `clean-ui-${randomUUID().slice(0, 10)}@example.com`)
  await expect(page.getByRole('button', { name: /My Workspace/ })).toBeVisible()
  await expect(page.getByText('Your workspace is clean and ready to configure')).toBeVisible()
  await page.getByRole('link', { name: 'Open setup guide' }).click()
  await expect(page).toHaveURL('/docs')
  await expect(page.getByRole('heading', { name: /7 steps to a working workspace/ })).toBeVisible()
  await expect(page.getByRole('heading', { name: 'Where do I go when…' })).toBeVisible()
  await page.getByRole('link', { name: 'Open', exact: true }).first().click()
  await expect(page).toHaveURL('/tools')
})
