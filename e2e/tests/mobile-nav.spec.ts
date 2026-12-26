import { randomUUID } from 'node:crypto'
import { expect, test } from '@playwright/test'
import { TEST_PASSWORD } from '../support/api'

test.use({ viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true })

/** Verifies the mobile drawer exposes every section, the workspace switcher and accessible modals. */
test('mobile navigation reaches all pages and closes cleanly', async ({ page }) => {
  await page.goto('/login')
  await page.getByLabel('Full name').fill('Mobile Tester')
  await page.getByLabel('Work email').fill(`mobile-${randomUUID().slice(0, 10)}@example.com`)
  await page.locator('#password').fill(TEST_PASSWORD)
  await page.locator('form button[type="submit"]').click()
  await expect(page).toHaveURL('/')

  const openNav = page.getByRole('button', { name: 'Open navigation' })
  await expect(openNav).toBeVisible()
  await openNav.click()

  const nav = page.getByRole('navigation', { name: 'Mobile navigation' })
  await expect(nav.getByRole('link', { name: 'Tools' })).toBeVisible()
  await expect(nav.getByRole('link', { name: 'Credentials' })).toBeVisible()
  await expect(nav.getByRole('link', { name: 'Settings' })).toBeVisible()
  await expect(page.getByRole('button', { name: /Acme Support/ })).toBeVisible()
  await expect(page.getByRole('button', { name: 'Sign out' })).toBeVisible()

  await nav.getByRole('link', { name: 'Tools' }).click()
  await expect(page).toHaveURL('/tools')
  await expect(page.getByRole('heading', { name: 'Tools' })).toBeVisible()
  await expect(page.getByRole('button', { name: 'New tool' }).first()).toBeVisible()

  await page.getByRole('button', { name: 'New tool' }).first().click()
  await expect(page.getByRole('dialog')).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(page.getByRole('dialog')).not.toBeVisible()
})
