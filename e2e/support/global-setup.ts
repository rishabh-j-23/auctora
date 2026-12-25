import type { FullConfig } from '@playwright/test'
import { down, up } from '../scripts/stack.mjs'

/**
 * Starts the isolated prod-profile Docker Compose stack once before the suite and
 * tears it down (including its database volume) after the last test.
 * Returning a function from globalSetup is Playwright's global teardown hook.
 */
export default async function globalSetup(_config: FullConfig) {
  try {
    await up()
  } catch (err) {
    try {
      down()
    } catch {
      // keep the original failure as the reported error
    }
    throw err
  }
  return async () => {
    down()
  }
}
