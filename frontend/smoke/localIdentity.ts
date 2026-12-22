import { expect, type Page } from '@playwright/test'
import { createHmac } from 'node:crypto'
import { execFileSync } from 'node:child_process'

export function sql(statement:string) {
  const psql=process.env.CAMPUSOS_TEST_PSQL
  const args=['-XqAt','-v','ON_ERROR_STOP=1','-U','postgres','-d','campusos']
  return execFileSync(psql || 'docker',psql ? args : ['compose','exec','-T','db','psql',...args],{
    cwd:'..',input:'set search_path=campusos,pg_catalog;\n'+statement,stdio:['pipe','pipe','pipe'],
    env:{...process.env,PGPASSWORD:process.env.POSTGRES_PASSWORD},
  }).toString().trim()
}

export async function signIn(page:Page,tenant:string,admin:boolean) {
  return signInAs(page, tenant, admin ? 'local-admin' : 'local-probe',
    admin ? process.env.CAMPUSOS_ADMIN_PASSWORD! : process.env.CAMPUSOS_SMOKE_PASSWORD!,
    admin ? process.env.CAMPUSOS_ADMIN_OTP : undefined)
}

export async function signInAs(page: Page, tenant: string, username: string, password: string, otpSecret?: string) {
  await page.goto('/api/login/start/keycloak')
  await page.locator('#username').fill(username)
  await page.locator('#password').fill(password)
  await page.locator('#kc-login').click()
  if(otpSecret) {
    const before=await page.request.get('/api/v1/environment')
    const time=Date.parse(before.headers().date)
    // Each admin scenario uses the same development authenticator. Wait for a new code.
    await new Promise(resolve=>setTimeout(resolve,30000-time%30000+500))
    const clock=await page.request.get('/api/v1/environment')
    const counter=Buffer.alloc(8)
    counter.writeBigInt64BE(BigInt(Math.floor(Date.parse(clock.headers().date)/30000)))
    const digest=createHmac('sha1',otpSecret).update(counter).digest()
    const token=(digest.readUInt32BE(digest[19]&15)&0x7fffffff)%1000000
    await page.locator('#otp').fill(token.toString().padStart(6,'0'))
    await page.locator('#kc-login').click()
  }
  await Promise.all([page.waitForEvent('load'),page.getByLabel('Active institution').selectOption(tenant)])
  await expect(page.getByRole('heading',{name:'Overview',exact:true})).toBeVisible()
}
