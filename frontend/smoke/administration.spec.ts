import { expect, test } from '@playwright/test'
import { createHmac, randomUUID } from 'node:crypto'
import { execFileSync } from 'node:child_process'
import { openWorkspaceTools } from './localIdentity'

test.skip(process.env.CAMPUSOS_TEST_ADMIN !== '1', 'Uses temporary local PostgreSQL fixtures')
test.setTimeout(120_000)
const adminUser = 'a4000000-0000-4000-8000-000000000005'
function sql(statement:string) {
  return execFileSync('docker',['compose','exec','-T','db','psql','-XAt','-U','postgres','-d','campusos','-v','ON_ERROR_STOP=1'],
    {cwd:'..',input:'set search_path=campusos,pg_catalog;\n'+statement,encoding:'utf8'}).trim().split(/\r?\n/).at(-1)
}
function otp(key:string,now:number) {
  const counter=Buffer.alloc(8)
  counter.writeBigInt64BE(BigInt(Math.floor(now/30000)))
  const digest=createHmac('sha1',key).update(counter).digest()
  return ((digest.readUInt32BE(digest[19]&15)&0x7fffffff)%1000000).toString().padStart(6,'0')
}

test('MFA admin manages units, memberships and grants with live campus and delegation limits',async({page})=>{
  process.loadEnvFile('../.env')
  const tenant=randomUUID(), actor=randomUUID(), institutionGrant=randomUUID(), subject=randomUUID()
  sql(`begin;
    insert into institutions(id,slug,name,status) values ('${tenant}','test-${tenant}','Admin verification','ACTIVE');
    insert into memberships(id,tenant_id,user_id,display_name,status) values ('${actor}','${tenant}','${adminUser}','Admin','ACTIVE');
    insert into role_grants(id,tenant_id,membership_id,role_id,role_code,valid_from)
    select '${institutionGrant}','${tenant}','${actor}',id,code,now() from roles where code='INSTITUTION_ADMIN';
    commit;`)
  try {
    await page.goto('/api/login/start/keycloak')
    await page.locator('#username').fill('local-admin')
    await page.locator('#password').fill(process.env.CAMPUSOS_ADMIN_PASSWORD!)
    await page.locator('#kc-login').click()
    const clock=await page.request.get('/api/v1/environment')
    await page.locator('#otp').fill(otp(process.env.CAMPUSOS_ADMIN_OTP!,Date.parse(clock.headers().date)))
    await page.locator('#kc-login').click()
    await page.getByLabel('Active institution').selectOption(tenant)
    await openWorkspaceTools(page)
    await page.getByRole('link',{name:'Administration',exact:true}).click()
    const csrf=(await (await page.request.get('/api/v1/csrf')).json()).token
    const headers={'X-Institution-Id':tenant,'X-CSRF-TOKEN':csrf}
    const url='/api/v1/admin'
    const post=(path:string,data:unknown)=>page.request.post(url+path,{headers,data})
    const snapshot=async()=> (await page.request.get(url,{headers})).json()
    const create=async(path:string,data:unknown)=>{
      const r=await post(path,data)
      expect(r.status(),await r.text()).toBe(200)
      return await r.json() as string
    }
    await page.getByLabel('Unit type').selectOption('CAMPUS')
    await page.getByLabel('Unit name').fill('North')
    await page.getByRole('button',{name:'Save unit'}).click()
    await expect(page.getByRole('button',{name:'Edit North'})).toBeVisible()
    const north=(await snapshot()).units[0].id
    const west=await create('/units',{kind:'CAMPUS',name:'West',ianaZone:'UTC'})
    const dept=await create('/units',{kind:'DEPARTMENT',name:'Engineering',parentId:north})
    const lab=await create('/units',{kind:'LABORATORY',name:'Robotics',parentId:dept})
    const club=await create('/units',{kind:'CLUB',name:'Robotics society',parentId:north})
    await page.getByRole('button',{name:'Members',exact:true}).click()
    await page.getByLabel('Keycloak subject').fill(subject)
    await page.getByLabel('Display name').fill('Synthetic member')
    await page.getByLabel('Home campus').selectOption(north)
    await page.getByLabel('Membership status').selectOption('ACTIVE')
    await page.getByRole('button',{name:'Save member'}).click()
    await expect(page.getByRole('button',{name:'Edit Synthetic member'})).toBeVisible()
    const member=(await snapshot()).members.find((m:{displayName:string})=>m.displayName==='Synthetic member').id
    const outsider=await create('/members',{subject:subject+'-west',displayName:'West member',status:'ACTIVE',homeCampusId:west})
    await page.getByRole('button',{name:'Role grants',exact:true}).click()
    await page.getByLabel('Member',{exact:true}).selectOption(member)
    await page.getByLabel('Role',{exact:true}).selectOption('RESOURCE_MANAGER')
    await page.getByLabel('Grant scope').selectOption(lab)
    await page.getByRole('button',{name:'Issue role grant'}).click()
    await expect(page.getByRole('button',{name:'Revoke',exact:true})).toBeVisible()
    page.once('dialog',dialog=>dialog.accept())
    await page.getByRole('button',{name:'Revoke',exact:true}).click()
    await expect(page.getByRole('button',{name:'Revoke',exact:true})).toHaveCount(0)
    const grant=(role:string,scopeKind:string,scopeId:string|null,membershipId=member,validUntil?:string)=>
      post('/grants',{role,scopeKind,scopeId,membershipId,validUntil})
    for(const [role,kind,scope] of [
      ['CAMPUS_ADMIN','CAMPUS',north],['HOD','DEPARTMENT',dept],['FACULTY','DEPARTMENT',dept],
      ['STUDENT','CAMPUS',north],['CLUB_ORGANIZER','CLUB',club],['FACILITIES_DISPATCHER','CAMPUS',north],
      ['TECHNICIAN','LABORATORY',lab],['AUDITOR','INSTITUTION',null],
    ]) expect((await grant(role!,kind!,scope)).status()).toBe(200)
    expect((await grant('PLATFORM_ADMIN','INSTITUTION',null)).ok()).toBe(false)
    expect((await grant('INSTITUTION_ADMIN','INSTITUTION',null)).ok()).toBe(false)
    expect((await grant('HOD','CAMPUS',north)).status()).toBe(400)
    expect((await grant('STUDENT','CAMPUS',north)).status()).toBe(409)
    expect((await grant('STUDENT','CAMPUS',north,actor)).status()).toBe(403)
    expect((await page.request.post(url+'/units',{headers:{'X-Institution-Id':tenant},data:{}})).status()).toBe(403)
    // Change only this test actor's grants. Keep the same browser and CSRF token.
    sql(`begin; update role_grants set revoked_at=now() where id='${institutionGrant}';
      insert into role_grants(tenant_id,membership_id,role_id,role_code,campus_id,valid_from,valid_until)
      select '${tenant}','${actor}',id,code,'${north}',now(),now()+interval '2 days' from roles where code='CAMPUS_ADMIN'; commit;`)
    const restricted=await snapshot()
    expect(restricted.institutionWide).toBe(false)
    expect(restricted.units.every((u:{campusId:string})=>u.campusId===north)).toBe(true)
    expect(restricted.members.some((m:{id:string})=>m.id===outsider)).toBe(false)
    expect((await post('/units',{kind:'CLUB',name:'Wrong campus',parentId:west})).status()).toBe(403)
    expect((await post('/units/'+west,{kind:'CAMPUS',name:'Hidden',ianaZone:'UTC'})).status()).toBe(403)
    expect((await post('/members/'+member,{displayName:'Changed',status:'DISABLED',homeCampusId:north})).status()).toBe(403)
    const tomorrow=new Date(Date.now()+86400000).toISOString()
    expect((await grant('RESOURCE_MANAGER','CAMPUS',west,member,tomorrow)).status()).toBe(403)
    expect((await grant('RESOURCE_MANAGER','CAMPUS',north,outsider,tomorrow)).status()).toBe(403)
    expect((await grant('CAMPUS_ADMIN','CAMPUS',north,member,tomorrow)).status()).toBe(403)
    expect((await grant('RESOURCE_MANAGER','CAMPUS',north,member)).status()).toBe(403)
    expect((await grant('RESOURCE_MANAGER','CAMPUS',north,member,tomorrow)).status()).toBe(200)
    expect(Number(sql(`select count(*) from audit_events where tenant_id='${tenant}' and action='GRANT_ISSUED';`))).toBe(10)
  } finally {
    sql('begin;'+['audit_events','role_grants','memberships','laboratories','clubs','departments','campuses']
      .map(table=>`delete from ${table} where tenant_id='${tenant}';`).join('\n')+
      `delete from institutions where id='${tenant}'; delete from users where issuer='http://127.0.0.1:18080/auth/realms/campusos-dev' and subject in ('${subject}','${subject}-west'); commit;`)
  }
})
