import { test as base, expect } from '@playwright/test'
import { createTenant, type Tenant } from './api'

/** Provides each test with its own freshly signed-up tenant and authenticated API client. */
export const test = base.extend<{ tenant: Tenant }>({
  tenant: async ({ request }, use) => {
    await use(await createTenant(request))
  },
})

export { expect }
