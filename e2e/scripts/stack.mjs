#!/usr/bin/env node
/**
 * Manages the isolated Docker Compose stack used by the Playwright E2E suite.
 *
 * By default `up` builds the production image and starts PostgreSQL 16 + the app on
 * AUCTORA_E2E_PORT (18080) under the `auctora-e2e` Compose project, with fresh random
 * secrets. `down` removes the containers and their database volume.
 *
 * Set AUCTORA_E2E_EXTERNAL_URL to run the tests against an already-running Auctora
 * server instead; in that mode neither `up` nor `down` touches Docker.
 */
import { spawnSync } from 'node:child_process'
import { randomBytes } from 'node:crypto'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..')
const composeFile = path.join(root, 'docker-compose.yml')
const project = process.env.AUCTORA_E2E_PROJECT || 'auctora-e2e'
const port = Number(process.env.AUCTORA_E2E_PORT || 18080)

export const externalUrl = process.env.AUCTORA_E2E_EXTERNAL_URL || ''
export const baseURL = externalUrl || `http://127.0.0.1:${port}`

function composeEnv() {
  return {
    ...process.env,
    PORT: String(port),
    AUCTORA_JWT_SECRET: randomBytes(48).toString('base64'),
    AUCTORA_MASTER_KEY: randomBytes(48).toString('base64'),
    AUCTORA_DB_PASSWORD: randomBytes(24).toString('base64'),
  }
}

function compose(args, env = process.env) {
  const full = ['compose', '-p', project, '-f', composeFile, ...args]
  const res = spawnSync('docker', full, { cwd: root, env, stdio: 'inherit' })
  if (res.error) throw res.error
  if (res.status !== 0) throw new Error(`docker ${full.join(' ')} failed with exit code ${res.status}`)
}

async function waitForHealth(url, timeoutMs = 300_000) {
  const deadline = Date.now() + timeoutMs
  let lastError = ''
  while (Date.now() < deadline) {
    try {
      const res = await fetch(`${url}/actuator/health`)
      if (res.ok) return
      lastError = `HTTP ${res.status}`
    } catch (err) {
      lastError = err.message
    }
    await new Promise((resolve) => setTimeout(resolve, 2000))
  }
  throw new Error(`Auctora did not become healthy at ${url}/actuator/health within ${timeoutMs}ms (${lastError})`)
}

export async function up() {
  if (externalUrl) {
    await waitForHealth(externalUrl, 30_000)
    return
  }
  // Fresh random DB password requires a fresh PGDATA volume: Postgres only applies
  // POSTGRES_PASSWORD when initializing an empty data directory.
  down()
  const env = composeEnv()
  try {
    compose(['up', '-d', '--build', '--remove-orphans'], env)
    await waitForHealth(baseURL)
  } catch (err) {
    try {
      compose(['logs', '--tail', '60'], env)
    } catch {
      // ignore logging errors while reporting the original failure
    }
    down()
    throw err
  }
}

export function down() {
  if (externalUrl) return
  // Compose interpolates required ${VAR:?...} values even for `down`, so supply placeholders.
  const downEnv = {
    ...process.env,
    AUCTORA_DB_PASSWORD: 'down-only',
    AUCTORA_JWT_SECRET: 'down-only-not-used-for-startup',
    AUCTORA_MASTER_KEY: 'down-only-not-used-for-startup',
  }
  compose(['down', '-v', '--remove-orphans'], downEnv)
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const cmd = process.argv[2]
  if (cmd === 'up') {
    await up()
    console.log(`Auctora E2E stack ready at ${baseURL}`)
  } else if (cmd === 'down') {
    down()
    console.log(`Auctora E2E stack ${project} removed`)
  } else {
    console.error('Usage: node scripts/stack.mjs [up|down]')
    process.exit(2)
  }
}
