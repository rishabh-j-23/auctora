import { spawnSync } from 'node:child_process'
import { randomUUID } from 'node:crypto'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { expect, test } from '@playwright/test'
import { ApiClient, createTenant, TEST_PASSWORD } from '../support/api'

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..')
const project = process.env.AUCTORA_E2E_PROJECT || 'auctora-e2e'

function promoteToOwner(email: string) {
  const sql = `UPDATE memberships SET role = 'OWNER' WHERE user_id = (SELECT id FROM users WHERE email = '${email}')`
  const res = spawnSync('docker',
    ['compose', '-p', project, '-f', path.join(root, 'docker-compose.yml'),
      'exec', '-T', 'postgres', 'psql', '-U', 'auctora', '-d', 'auctora', '-c', sql],
    { cwd: root, encoding: 'utf8' })
  expect(res.status, res.stderr).toBe(0)
}

test('team members and OWNER/ADMIN/MEMBER roles enforce access', async ({ request }) => {
  const owner = await createTenant(request, 'team-owner')
  const other = await createTenant(request, 'team-other')
  const ws = owner.workspaceId
  const team = `/api/workspaces/${ws}/team`
  promoteToOwner(owner.email)

  const initial = await owner.api.get(team)
  expect(initial.status, initial.text).toBe(200)
  expect(initial.body.roles.map((r: any) => r.name)).toEqual(['OWNER', 'ADMIN', 'MEMBER'])

  const added = await owner.api.post(`${team}/members`, {
    email: other.email,
    role: 'ADMIN',
  })
  expect(added.status, added.text).toBe(200)
  expect(added.body.member.role).toBe('ADMIN')

  const invited = await owner.api.post(`${team}/members`, {
    email: `member-${randomUUID().slice(0, 10)}@example.com`,
    role: 'MEMBER',
  })
  expect(invited.status, invited.text).toBe(200)
  const generatedPassword = invited.body.generatedPassword
  expect(generatedPassword).toBeTruthy()
  const memberId = invited.body.member.userId

  const memberLogin = await new ApiClient(request).post('/api/auth/login', {
    email: invited.body.member.email,
    password: generatedPassword,
  })
  expect(memberLogin.status, memberLogin.text).toBe(200)
  const member = new ApiClient(request, memberLogin.body.token)
  expect((await member.get(`/api/workspaces/${ws}/overview`)).status).toBe(200)
  expect((await member.post(`/api/workspaces/${ws}/agents`, { name: 'Rogue' })).status).toBe(403)

  const memberAfterPromote = await other.api.patch(`${team}/members/${memberId}`, { role: 'ADMIN' })
  expect(memberAfterPromote.status, memberAfterPromote.text).toBe(200)
  expect((await other.api.delete(`${team}/members/${memberId}`)).status).toBe(200)

  const members = (await owner.api.get(team)).body.members
  const otherMemberId = members.find((m: any) => m.email === other.email).userId
  expect((await owner.api.delete(`${team}/members/${otherMemberId}`)).status).toBe(200)
  expect((await owner.api.patch(`${team}/members/${members[0].userId}`, { role: 'ADMIN' })).status).toBe(409)
})

test('Team page lets admins add, change roles and remove members', async ({ page }) => {
  const email = `ui-team-${randomUUID().slice(0, 10)}@example.com`
  await page.goto('/login')
  await page.getByLabel('Full name').fill('Team Owner')
  await page.getByLabel('Work email').fill(email)
  await page.locator('#password').fill(TEST_PASSWORD)
  await page.locator('form button[type="submit"]').click()
  await expect(page).toHaveURL('/')

  await page.getByRole('link', { name: 'Team', exact: true }).click()
  await expect(page.getByRole('heading', { name: 'Team & access' })).toBeVisible()
  await expect(page.getByRole('heading', { name: 'Add member' })).toBeVisible()

  const teammate = `ui-teammate-${randomUUID().slice(0, 10)}@example.com`
  await page.getByLabel('Email').fill(teammate)
  await page.getByLabel('Name (new accounts only)').fill('Teammate')
  await page.getByRole('button', { name: 'Add to team' }).click()
  await expect(page.getByText('One-time password for the new account')).toBeVisible()
  await expect(page.getByText(teammate)).toBeVisible()

  await page.getByLabel(`Role for ${teammate}`).selectOption('ADMIN')
  await expect(page.getByLabel(`Role for ${teammate}`)).toHaveValue('ADMIN')
  await page.getByLabel(`Remove ${teammate}`).click()
  await expect(page.getByText(teammate)).toHaveCount(0)
})
