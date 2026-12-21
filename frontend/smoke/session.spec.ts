import { expect, test, type Page } from '@playwright/test'
import { execFileSync } from 'node:child_process'
import { randomBytes, randomUUID } from 'node:crypto'

// Run against the local Compose demo after importing its synthetic fixtures.
test.skip(process.env.CAMPUSOS_TEST_IDENTITY !== '1', 'Requires local Keycloak fixtures')
test.setTimeout(90_000)

const alder = 'a4000000-0000-4000-8000-000000000011'
const birch = 'a4000000-0000-4000-8000-000000000012'
const cedar = 'a4000000-0000-4000-8000-000000000013'

async function login(page: Page) {
  process.loadEnvFile('../.env')
  await page.goto('/')
  await page.getByRole('link', { name: 'Sign in with Keycloak' }).click()
  await page.locator('#username').fill('local-probe')
  const before = (await page.context().cookies()).find(c => c.name === 'CAMPUSOS_SESSION')
  await page.locator('#password').fill(process.env.CAMPUSOS_SMOKE_PASSWORD!)
  await page.locator('#kc-login').click()
  await expect(page.getByLabel('Active institution')).toBeVisible()
  const session = (await page.context().cookies()).find(c => c.name === 'CAMPUSOS_SESSION')
  expect(Boolean(before && session && before.value !== session.value)).toBeTruthy()
  expect(session && { secure: session.secure, httpOnly: session.httpOnly, sameSite: session.sameSite, path: session.path })
    .toEqual({ secure: true, httpOnly: true, sameSite: 'Lax', path: '/api' })
}

test('session rotation, CSRF, authorized switching, stale tabs and logout', async ({ page }) => {
  const http = page.request
  expect((await http.get('/api/v1/me')).status()).toBe(401)
  await login(page)
  const me = await (await http.get('/api/v1/me')).json()
  expect(me.institutions.map((item: { id: string }) => item.id).sort()).toEqual([alder, birch])
  const csrf = (await (await http.get('/api/v1/csrf')).json()).token as string
  const switchTo = (institutionId: string, expectedActiveInstitutionId: string | null, token?: string) =>
    http.post('/api/v1/me/active-institution', {
      data: { institutionId, expectedActiveInstitutionId },
      headers: token ? { 'X-CSRF-TOKEN': token } : {},
    })

  expect((await switchTo(alder, null)).status()).toBe(403)
  expect((await switchTo(alder, null, 'invalid')).status()).toBe(403)
  expect((await switchTo(cedar, null, csrf)).status()).toBe(403)
  expect((await (await http.get('/api/v1/me')).json()).activeInstitutionId).toBeFalsy()
  await page.getByLabel('Active institution').selectOption(alder)
  await expect(page.getByText('Alder North', { exact: true })).toBeVisible()
  await expect(page.getByText('Birch Central', { exact: true })).toHaveCount(0)
  await page.getByLabel('Active institution').selectOption(birch)
  await expect(page.getByText('Birch Central', { exact: true })).toBeVisible()
  await expect(page.getByText('Alder North', { exact: true })).toHaveCount(0)
  expect((await switchTo(alder, alder, csrf)).status()).toBe(409)
  expect((await http.get('/api/v1/workspace', { headers: { 'X-Institution-Id': alder } })).status()).toBe(409)
  expect((await http.post('/api/logout')).status()).toBe(403)
  const oldSession = (await page.context().cookies()).filter(c => c.name === 'CAMPUSOS_SESSION')
  await page.getByRole('link', { name: 'Profile & settings' }).click()
  await page.getByRole('button', { name: 'Sign out' }).click()
  await page.waitForURL('**/protocol/openid-connect/logout**')
  const confirm = page.locator('#kc-logout')
  if (await confirm.isVisible()) await confirm.click()
  await page.context().addCookies(oldSession)
  expect((await http.get('/api/v1/me')).status()).toBe(401)
})

test('Keycloak requires authenticator enrollment for the privileged fixture', async ({ page }) => {
  process.loadEnvFile('../.env')
  await page.goto('/api/login/start/keycloak')
  await page.locator('#username').fill('local-mfa-probe')
  await page.locator('#password').fill(process.env.CAMPUSOS_MFA_PROBE_PASSWORD!)
  await page.locator('#kc-login').click()
  await expect(page.locator('#totp')).toBeVisible()
  expect((await page.request.get('/api/v1/me')).status()).toBe(401)
})

test('password recovery via the local mailbox preserves the account access boundary', async ({ page }) => {
  const mailbox = 'http://127.0.0.1:18082/api/v1'
  type Message = { ID: string; To: { Address: string }[] }
  async function messages(): Promise<Message[]> {
    return (await (await page.request.get(mailbox + '/messages')).json()).messages
  }
  const previous = new Set((await messages()).map(m => m.ID))
  await page.goto('/api/login/start/keycloak')
  await page.getByRole('link', { name: /forgot password/i }).click()
  await page.locator('#username').fill('local-recovery-probe')
  await page.locator('form input[type=submit], form button[type=submit]').first().click()
  let delivered: Message | undefined
  await expect.poll(async () => {
    delivered = (await messages()).find(m => !previous.has(m.ID) && m.To.some(r => r.Address === 'recovery@example.invalid'))
    return Boolean(delivered)
  }).toBeTruthy()
  const email = await (await page.request.get(mailbox + '/message/' + delivered!.ID)).json()
  const link = String(email.Text).match(/http:\/\/127\.0\.0\.1:18080\/auth\/realms\/campusos-dev\/login-actions\/action-token\?[^\s<>]+/)?.[0]
  if (!link) throw new Error('Expected a recovery link for the local realm')
  const password = randomBytes(24).toString('base64url')
  await page.goto(link)
  await page.locator('#password-new').fill(password)
  await page.locator('#password-confirm').fill(password)
  await page.locator('form input[type=submit], form button[type=submit]').first().click()
  await page.waitForLoadState()
  await page.context().clearCookies()
  await page.goto('/api/login/start/keycloak')
  await page.locator('#username').fill('local-recovery-probe')
  await page.locator('#password').fill(password)
  await page.locator('#kc-login').click()
  await expect(page.getByText('This account has no active CampusOS profile.')).toBeVisible()
  expect((await page.request.get('/api/v1/csrf')).status()).toBe(200)
  expect((await page.request.get('/api/v1/me')).status()).toBe(403)
})

// This test creates its own tenant. All SQL values below are fixed fixtures
// or a UUID generated in this process.
test('revoking membership takes effect in the already signed-in session', async ({ page }) => {
  test.skip(process.env.CAMPUSOS_TEST_REVOCATION !== '1', 'Requires admin access to local Compose test fixtures')
  const tenant = randomUUID()
  function fixture(sql: string) {
    execFileSync('docker', ['compose', 'exec', '-T', 'db', 'psql', '-U', 'postgres', '-d', 'campusos',
      '-X', '-v', 'ON_ERROR_STOP=1'], { cwd: '..', input: 'SET search_path=campusos,pg_catalog;\n' + sql })
  }
  fixture(`BEGIN;
    INSERT INTO institutions(id,slug,name,status) VALUES ('${tenant}','test-${tenant}','Revocation fixture','ACTIVE');
    INSERT INTO memberships(tenant_id,user_id,display_name,status) VALUES
      ('${tenant}','a4000000-0000-4000-8000-000000000001','Local Probe','ACTIVE');
    COMMIT;`)
  try {
    await login(page)
    await page.getByLabel('Active institution').selectOption(tenant)
    await expect(page.getByText('No campuses have been added.')).toBeVisible()
    fixture(`UPDATE memberships SET status='DISABLED' WHERE tenant_id='${tenant}';`)
    expect((await page.request.get('/api/v1/workspace', { headers: { 'X-Institution-Id': tenant } })).status()).toBe(403)
    const account = await (await page.request.get('/api/v1/me')).json()
    expect(account.activeInstitutionId).toBeFalsy()
    expect(account.institutions.some((item: { id: string }) => item.id === tenant)).toBeFalsy()
  } finally {
    fixture(`BEGIN;
      DELETE FROM memberships WHERE tenant_id='${tenant}';
      DELETE FROM institutions WHERE id='${tenant}';
      COMMIT;`)
  }
})
