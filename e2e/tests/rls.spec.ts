import { spawnSync } from 'node:child_process'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { expect, test } from '@playwright/test'
import { createTenant } from '../support/api'

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..')
const project = process.env.AUCTORA_E2E_PROJECT || 'auctora-e2e'

/** Runs SQL inside the E2E Postgres container as the unprivileged auctora_app role. */
function psqlAsApp(sql: string): { status: number; output: string; raw: string } {
  const statement = `SET ROLE auctora_app; ${sql}`
  const res = spawnSync(
    'docker',
    ['compose', '-p', project, '-f', path.join(root, 'docker-compose.yml'),
      'exec', '-T', 'postgres', 'psql', '-U', 'auctora', '-d', 'auctora', '-tAc', statement],
    { cwd: root, encoding: 'utf8' },
  )
  const raw = ((res.stdout || '') + (res.stderr || '')).trim()
  const lines = raw.split('\n').map((l) => l.trim()).filter((l) => l && l !== 'SET')
  return { status: res.status ?? 1, output: lines[lines.length - 1] ?? '', raw }
}

test.describe('PostgreSQL row-level security', () => {
  test.skip(!!process.env.AUCTORA_E2E_EXTERNAL_URL, 'requires the managed E2E Compose database')

  test('auctora_app cannot read or write across workspace boundaries', async ({ request }) => {
    const a = await createTenant(request, 'rls-a')
    const b = await createTenant(request, 'rls-b')

    expect(psqlAsApp('SELECT current_user').output).toBe('auctora_app')
    expect(psqlAsApp('SELECT count(*) FROM agents').output).toBe('0')
    expect(psqlAsApp('SELECT count(*) FROM audit_events').output).toBe('0')
    expect(psqlAsApp('SELECT count(*) FROM users').output).toBe('0')

    const scopedA = psqlAsApp(
      `SELECT set_config('app.tenant_id', '${a.workspaceId}', false); SELECT count(*) FROM agents`,
    )
    expect(scopedA.output).toBe('1')
    expect(psqlAsApp(
      `SELECT set_config('app.tenant_id', '${a.workspaceId}', false); SELECT count(*) FROM audit_events`,
    ).output.match(/^\d+$/)?.[0]).toMatch(/^[1-9]\d*$/)

    const crossRead = psqlAsApp(
      `SELECT set_config('app.tenant_id', '${b.workspaceId}', false); SELECT count(*) FROM agents WHERE workspace_id = '${a.workspaceId}'`,
    )
    expect(crossRead.output).toBe('0')

    const crossUpdate = psqlAsApp(
      `SELECT set_config('app.tenant_id', '${b.workspaceId}', false); UPDATE agents SET name = 'hacked' WHERE workspace_id = '${a.workspaceId}'`,
    )
    expect(crossUpdate.output).toContain('UPDATE 0')

    const crossInsert = psqlAsApp(
      `SELECT set_config('app.tenant_id', '${b.workspaceId}', false); ` +
      `INSERT INTO agents (id, workspace_id, name, description, owner_user_id, status, client_id, secret_hash, secret_prefix, created_at, updated_at) ` +
      `VALUES ('rls-bad-id', '${a.workspaceId}', 'evil', '', 'x', 'ACTIVE', 'rls-evil-client', 'x', 'x', now(), now())`,
    )
    expect(crossInsert.status).not.toBe(0)
    expect(crossInsert.raw).toMatch(/row-level security/i)
  })
})
