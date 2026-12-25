import { expect, test } from '@playwright/test'
import { createTenant } from '../support/api'

test('policy copilot drafts and dry-runs without publishing until a human approves', async ({ request }) => {
  const t = await createTenant(request, 'copilot')
  const ws = t.workspaceId
  const auditBefore = await t.api.get(`/api/workspaces/${ws}/audit?limit=300`)

  const draftRes = await t.api.post(`/api/workspaces/${ws}/policy/copilot`, {
    description: 'Allow read lookups and small refunds up to $80, ask for larger ones, deny over $400',
  })
  expect(draftRes.status, draftRes.text).toBe(200)
  expect(draftRes.body.engine).toBe('heuristic')
  expect(draftRes.body.draft.rules.length).toBeGreaterThanOrEqual(2)
  expect(draftRes.body.dryRun.length).toBeGreaterThanOrEqual(4)
  expect(new Set(draftRes.body.dryRun.map((s: any) => s.effect))).toEqual(new Set(['ALLOW', 'ASK', 'DENY']))
  expect(draftRes.body.notes.join(' ')).toContain('Draft only')

  const stillV1 = await t.api.get(`/api/workspaces/${ws}/policy`)
  expect(stillV1.body.version).toBe(1)
  const auditAfter = await t.api.get(`/api/workspaces/${ws}/audit?limit=300`)
  expect(auditAfter.text).toBe(auditBefore.text)

  const draft = draftRes.body.draft
  const published = await t.api.put(`/api/workspaces/${ws}/policy`, {
    name: draft.name,
    requireIntentCheck: draft.requireIntentCheck,
    maxActionsPerDay: draft.maxActionsPerDay,
    maxDailyAmount: draft.maxDailyAmount,
    rules: draft.rules,
  })
  expect(published.status, published.text).toBe(200)
  expect(published.body.version).toBe(2)

  const verify = await t.api.post(`/api/workspaces/${ws}/audit/verify`)
  expect(verify.body.valid).toBe(true)
})
