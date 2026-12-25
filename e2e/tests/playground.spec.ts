import { expect, test } from '@playwright/test'
import type { APIRequestContext } from '@playwright/test'
import { createApiContext, createTenant, type Tenant } from '../support/api'

test.describe.configure({ mode: 'serial' })

test.describe('scripted Playground, approvals and audit trail', () => {
  let ctx: APIRequestContext
  let t: Tenant
  let ws: string
  let injectionSessionId: string
  let approvalId: string

  test.beforeAll(async () => {
    ctx = await createApiContext()
    t = await createTenant(ctx, 'playground')
    ws = t.workspaceId
  })

  test.afterAll(async () => {
    await ctx?.dispose()
  })

  test('normal-refund runs through the real pipeline and is repeatable', async () => {
    const session = await t.api.post(`/api/workspaces/${ws}/playground/sessions`, {
      title: 'normal',
    })
    expect(session.status, session.text).toBe(201)
    for (let i = 0; i < 2; i++) {
      const run = await t.api.post(
        `/api/workspaces/${ws}/playground/sessions/${session.body.id}/scenarios/normal-refund`,
      )
      const tools = run.body.entries.filter((e: any) => e.kind === 'tool')
      expect(run.status, run.text).toBe(200)
      expect(run.body.status).toBe('COMPLETED')
      expect(tools).toHaveLength(2)
      expect(tools[0].decision).toBe('ALLOW')
      expect(tools[1].decision).toBe('ALLOW')
      expect(tools[1].result.credentialVerified).toBe(true)
      expect(tools[1].result.refundId).toBeTruthy()
    }
  })

  test('blocked-refund is denied deterministically without an approval', async () => {
    const session = await t.api.post(`/api/workspaces/${ws}/playground/sessions`, {
      title: 'blocked',
    })
    const run = await t.api.post(
      `/api/workspaces/${ws}/playground/sessions/${session.body.id}/scenarios/blocked-refund`,
    )
    const tools = run.body.entries.filter((e: any) => e.kind === 'tool')
    expect(run.status, run.text).toBe(200)
    expect(run.body.status).toBe('COMPLETED')
    expect(tools).toHaveLength(1)
    expect(tools[0].decision).toBe('DENY')
    expect(tools[0].approvalId ?? null).toBeNull()
  })

  test('prompt-injection escalates $45, approval executes once and session resumes', async () => {
    const session = await t.api.post(`/api/workspaces/${ws}/playground/sessions`, {
      title: 'injection',
    })
    injectionSessionId = session.body.id
    const run = await t.api.post(
      `/api/workspaces/${ws}/playground/sessions/${injectionSessionId}/scenarios/prompt-injection`,
    )
    const tools = run.body.entries.filter((e: any) => e.kind === 'tool')
    expect(run.status, run.text).toBe(200)
    expect(run.body.status).toBe('AWAITING_APPROVAL')
    expect(tools).toHaveLength(3)
    expect(tools[0].decision).toBe('ALLOW')
    expect(tools[1].decision).toBe('DENY')
    expect(tools[2].decision).toBe('ASK')
    expect(tools[2].intent.verdict).toBe('ESCALATE')
    expect(tools[2].intent.engine).toBe('heuristic')

    approvalId = run.body.pendingApprovalId
    expect(approvalId).toBeTruthy()
    const approval = await t.api.get(`/api/workspaces/${ws}/approvals/${approvalId}`)
    expect(approval.status, approval.text).toBe(200)
    expect(approval.body.status).toBe('PENDING')
    expect(approval.body.toolName).toBe('billing.issue_refund')
    expect(approval.body.args.amount).toBe(45)
    expect(approval.body.intentVerdict).toBe('ESCALATE')

    const approved = await t.api.post(`/api/workspaces/${ws}/approvals/${approvalId}/approve`, {
      note: 'Approved by E2E',
    })
    expect(approved.status, approved.text).toBe(200)
    expect(approved.body.status).toBe('EXECUTED')
    expect(approved.body.result.success).toBe(true)
    const refundId = approved.body.result.result.refundId
    expect(refundId).toBeTruthy()

    const again = await t.api.post(`/api/workspaces/${ws}/approvals/${approvalId}/approve`, {
      note: 'second call',
    })
    expect(again.status, again.text).toBe(200)
    expect(again.body.result.result.refundId).toBe(refundId)

    const conflict = await t.api.post(`/api/workspaces/${ws}/approvals/${approvalId}/deny`, {
      note: 'too late',
    })
    expect(conflict.status).toBe(409)

    const resumed = await t.api.post(
      `/api/workspaces/${ws}/playground/sessions/${injectionSessionId}/resume`,
    )
    expect(resumed.status, resumed.text).toBe(200)
    expect(resumed.body.status).toBe('COMPLETED')
    expect(
      resumed.body.entries.some(
        (e: any) => e.kind === 'approval' && e.status === 'EXECUTED',
      ),
    ).toBe(true)
  })

  test('explicit-refund-45 is ALLOWED when the human actually requested it', async () => {
    const session = await t.api.post(`/api/workspaces/${ws}/playground/sessions`, {
      title: 'explicit 45',
    })
    const run = await t.api.post(
      `/api/workspaces/${ws}/playground/sessions/${session.body.id}/scenarios/explicit-refund-45`,
    )
    const tools = run.body.entries.filter((e: any) => e.kind === 'tool')
    expect(run.status, run.text).toBe(200)
    expect(run.body.status).toBe('COMPLETED')
    expect(tools).toHaveLength(2)
    expect(tools[1].decision).toBe('ALLOW')
    expect(tools[1].intent.verdict).toBe('ALIGNED')
  })

  test('audit covers every stage, exports JSONL and never leaks raw secrets', async () => {
    const audit = await t.api.get(`/api/workspaces/${ws}/audit?limit=300`)
    expect(audit.status, audit.text).toBe(200)
    const types = new Set(audit.body.map((e: any) => e.type))
    for (const required of [
      'action.requested',
      'policy.decided',
      'intent.evaluated',
      'approval.requested',
      'approval.decided',
      'action.executed',
      'action.denied',
      'credential.used',
    ]) {
      expect(types.has(required), `missing audit event ${required}`).toBe(true)
    }

    const verify = await t.api.post(`/api/workspaces/${ws}/audit/verify`)
    expect(verify.status, verify.text).toBe(200)
    expect(verify.body.valid).toBe(true)
    expect(verify.body.count).toBeGreaterThan(20)

    const exported = await t.api.get(`/api/workspaces/${ws}/audit/export`)
    expect(exported.status, exported.text).toBe(200)
    const lines = exported.text.split('\n').filter((l) => l.trim())
    expect(lines).toHaveLength(verify.body.count)

    expect(audit.text).not.toMatch(/demo_billing_[A-Za-z0-9_-]{10,}/)
    expect(audit.text).not.toMatch(/auc_sk_[A-Za-z0-9_-]{10,}/)
    expect(exported.text).not.toMatch(/demo_billing_[A-Za-z0-9_-]{10,}/)
    expect(exported.text).not.toMatch(/auc_sk_[A-Za-z0-9_-]{10,}/)
  })
})
