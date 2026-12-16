import { randomBytes, createHash, createPublicKey, verify } from 'node:crypto'
import { expect, test } from '@playwright/test'

test('local identity provider completes a same-origin OIDC code exchange', async ({ page, request }) => {
  test.skip(process.env.CAMPUSOS_TEST_IDENTITY !== '1', 'Enable the Compose identity profile')
  process.loadEnvFile('../.env')
  const issuer = 'http://127.0.0.1:18080/auth/realms/campusos-dev'
  const discovery = await request.get(issuer + '/.well-known/openid-configuration')
  expect(discovery.ok()).toBeTruthy()
  const metadata = await discovery.json()
  expect(metadata.issuer).toBe(issuer)
  const verifier = randomBytes(32).toString('base64url')
  const state = randomBytes(16).toString('hex')
  const nonce = randomBytes(16).toString('hex')
  const client = 'campusos-probe'
  const redirect = 'http://127.0.0.1:18080/oidc-smoke-callback'
  const params = new URLSearchParams({
    client_id: client, response_type: 'code', scope: 'openid', redirect_uri: redirect,
    state, nonce, code_challenge_method: 'S256',
    code_challenge: createHash('sha256').update(verifier).digest('base64url'),
  })
  await page.goto(metadata.authorization_endpoint + '?' + params)
  await page.locator('#username').fill('local-probe')
  await page.locator('#password').fill(process.env.CAMPUSOS_SMOKE_PASSWORD!)
  await page.locator('#kc-login').click()
  await page.waitForURL(redirect + '?**')
  const callback = new URL(page.url()).searchParams
  expect(callback.get('state')).toBe(state)
  const exchanged = await request.post(metadata.token_endpoint, { form: {
    grant_type: 'authorization_code', client_id: client, redirect_uri: redirect,
    code_verifier: verifier, code: callback.get('code')!,
  } })
  expect(exchanged.ok()).toBeTruthy()
  const token = (await exchanged.json()).id_token as string
  const [header, payload, signature] = token.split('.')
  const parse = (value: string) => JSON.parse(Buffer.from(value, 'base64url').toString())
  const { alg, kid } = parse(header)
  expect(alg).toBe('RS256')
  const keys = await (await request.get(metadata.jwks_uri)).json()
  const key = keys.keys.find((item: { kid: string }) => item.kid === kid)
  expect(verify('RSA-SHA256', Buffer.from(header + '.' + payload),
    createPublicKey({ key, format: 'jwk' }), Buffer.from(signature, 'base64url'))).toBeTruthy()
  const claims = parse(payload)
  expect(claims).toMatchObject({ iss: issuer, aud: client, nonce })
  expect(claims.exp).toBeGreaterThan(Date.now() / 1000)
})
