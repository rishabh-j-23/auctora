import { expect, test } from '@playwright/test'
import { createTenant } from '../support/api'

test.describe('signed audit head anchor', () => {
  test('issues a signed anchor and detects tampering or cross-tenant access', async ({ request }) => {
    const a = await createTenant(request, 'anchor')
    const b = await createTenant(request, 'anchor-b')
    const ws = a.workspaceId

    const session = await a.api.post(`/api/workspaces/${ws}/playground/sessions`, { title: 'anchor' })
    await a.api.post(
      `/api/workspaces/${ws}/playground/sessions/${session.body.id}/scenarios/normal-refund`,
    )

    const anchorRes = await a.api.get(`/api/workspaces/${ws}/audit/anchor`)
    expect(anchorRes.status, anchorRes.text).toBe(200)
    expect(anchorRes.body.algorithm).toBe('HMAC-SHA256')
    expect(anchorRes.body.signature).toBeTruthy()
    expect(anchorRes.body.headHash).toMatch(/^[0-9a-f]{64}$/)
    expect(anchorRes.body.sequence).toBeGreaterThan(10)

    const submission = {
      sequence: anchorRes.body.sequence,
      headHash: anchorRes.body.headHash,
      signedAt: anchorRes.body.signedAt,
      signature: anchorRes.body.signature,
    }
    const verified = await a.api.post(`/api/workspaces/${ws}/audit/anchor/verify`, submission)
    expect(verified.status, verified.text).toBe(200)
    expect(verified.body.valid).toBe(true)
    expect(verified.body.signatureValid).toBe(true)
    expect(verified.body.matchesCurrentHead).toBe(true)

    const tampered = await a.api.post(`/api/workspaces/${ws}/audit/anchor/verify`, {
      ...submission,
      signature: 'not-a-valid-signature',
    })
    expect(tampered.status, tampered.text).toBe(200)
    expect(tampered.body.valid).toBe(false)
    expect(tampered.body.signatureValid).toBe(false)

    // New audit events move the head; the previously issued anchor is no longer current.
    const later = await a.api.post(`/api/workspaces/${ws}/playground/sessions`, { title: 'after anchor' })
    await a.api.post(
      `/api/workspaces/${ws}/playground/sessions/${later.body.id}/scenarios/blocked-refund`,
    )
    const stale = await a.api.post(`/api/workspaces/${ws}/audit/anchor/verify`, submission)
    expect(stale.status, stale.text).toBe(200)
    expect(stale.body.signatureValid).toBe(true)
    expect(stale.body.matchesCurrentHead).toBe(false)
    expect(stale.body.valid).toBe(false)

    const crossRead = await b.api.get(`/api/workspaces/${ws}/audit/anchor`)
    expect(crossRead.status).toBe(404)
    const crossVerify = await b.api.post(`/api/workspaces/${ws}/audit/anchor/verify`, submission)
    expect(crossVerify.status).toBe(404)
  })
})
