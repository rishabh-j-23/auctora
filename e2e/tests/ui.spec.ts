import { randomUUID } from 'node:crypto'
import { expect, test } from '@playwright/test'
import { TEST_PASSWORD } from '../support/api'

/**
 * Browser-level check of the bundled React dashboard against the deployed prod image:
 * signup, scripted Playground run, human approval, audit chain verification,
 * SPA deep-link reload, sign out and sign in.
 */
test('dashboard flow: signup, run scenario, approve, verify chain and sign in again', async ({
  page,
}) => {
  const email = `ui-${randomUUID().slice(0, 10)}@example.com`

  await page.goto('/login')
  await expect(page.getByRole('heading', { name: 'Create your workspace' })).toBeVisible()
  await page.getByLabel('Full name').fill('UI Tester')
  await page.getByLabel('Work email').fill(email)
  await page.locator('#password').fill(TEST_PASSWORD)
  await page.locator('form button[type="submit"]').click()

  await expect(page).toHaveURL('/')
  await expect(page.getByRole('heading', { name: 'Overview' })).toBeVisible()

  await page.getByRole('link', { name: 'Playground', exact: true }).click()
  await expect(page).toHaveURL('/playground')
  await expect(page.getByRole('heading', { name: 'Playground' })).toBeVisible()
  await page.getByRole('button', { name: /Prompt injection hidden in ticket T-9001/ }).click()
  await expect(page.getByText('awaiting approval', { exact: true })).toBeVisible()

  await page.getByRole('link', { name: /^Approvals/ }).click()
  await expect(page).toHaveURL('/approvals')
  await expect(page.getByRole('heading', { name: 'Approvals' })).toBeVisible()
  await page.getByRole('button', { name: /^Expand / }).first().click()
  await page.getByLabel('Decision note (optional)').fill('Approved from browser E2E')
  await page.getByRole('button', { name: 'Approve & execute' }).click()

  await page.getByRole('button', { name: 'All requests' }).click()
  await expect(page.getByText('EXECUTED').first()).toBeVisible()

  await page.getByRole('link', { name: 'Audit log' }).click()
  await expect(page).toHaveURL('/audit')
  await page.getByRole('button', { name: 'Verify chain' }).click()
  await expect(page.getByText(/Chain verified.*every hash recomputes correctly/)).toBeVisible()

  // Deep link reload must be served by Spring Boot's SPA fallback while keeping the session.
  await page.reload()
  await expect(page.getByRole('heading', { name: 'Audit log' })).toBeVisible()

  await page.getByRole('button', { name: 'Sign out' }).click()
  await expect(page).toHaveURL('/login')
  await page.getByRole('button', { name: 'Sign in' }).first().click()
  await expect(page.getByRole('heading', { name: 'Welcome back' })).toBeVisible()
  await page.getByLabel('Work email').fill(email)
  await page.locator('#password').fill(TEST_PASSWORD)
  await page.locator('form button[type="submit"]').click()
  await expect(page).toHaveURL('/')
  await expect(page.getByRole('heading', { name: 'Overview' })).toBeVisible()
})
