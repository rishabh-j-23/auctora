import { randomUUID } from 'node:crypto'
import { expect, test } from '@playwright/test'
import { TEST_PASSWORD } from '../support/api'

/** Verifies that users can define, edit and delete their own tools from the dashboard. */
test('blank workspace lets an admin define a custom HTTP tool', async ({ page }) => {
  const email = `custom-tool-${randomUUID().slice(0, 10)}@example.com`
  await page.goto('/login')
  await page.getByLabel('Full name').fill('Tool Builder')
  await page.getByLabel('Work email').fill(email)
  await page.locator('#password').fill(TEST_PASSWORD)
  await page.locator('form button[type="submit"]').click()
  await expect(page).toHaveURL('/')

  await page.getByRole('link', { name: 'Tools' }).click()
  await expect(page.getByRole('heading', { name: 'Tools' })).toBeVisible()
  await expect(page.getByText('No tools registered')).toBeVisible()

  await page.getByRole('button', { name: 'New tool' }).first().click()
  await expect(page.getByRole('dialog')).toBeVisible()
  await page.locator('#tool-name').fill('orders.status')
  await page.locator('#tool-title').fill('Get order status')
  await page.locator('#tool-description').fill('Look up an order in our external system')
  await page.locator('#tool-category').selectOption('READ')
  await page.locator('#tool-url').fill('https://api.example.com/v1/orders/status')
  await page.locator('#tool-method').selectOption('GET')
  await page.getByRole('button', { name: 'Create tool' }).click()
  await expect(page.getByRole('dialog')).not.toBeVisible()

  await expect(page.getByText('orders.status')).toBeVisible()
  await expect(page.getByText('custom').first()).toBeVisible()
  await page.getByRole('button', { name: 'Input schema & endpoint' }).click()
  await expect(page.getByText('https://api.example.com/v1/orders/status')).toBeVisible()

  await page.getByRole('button', { name: 'Edit orders.status' }).click()
  await expect(page.getByRole('dialog')).toBeVisible()
  await page.locator('#tool-title').fill('Order status v2')
  await page.getByRole('button', { name: 'Save changes' }).click()
  await expect(page.getByRole('dialog')).not.toBeVisible()
  await expect(page.getByText('Order status v2')).toBeVisible()

  await page.getByRole('button', { name: 'Delete orders.status' }).click()
  await expect(page.getByText('No tools registered')).toBeVisible()
})
