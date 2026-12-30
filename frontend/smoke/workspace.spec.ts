import { expect, test, type Page } from '@playwright/test'
import { execFileSync } from 'node:child_process'
import { createHmac, randomUUID } from 'node:crypto'

test.skip(process.env.CAMPUSOS_TEST_WORKSPACE !== '1', 'Exercises an isolated organization in the local Compose demo')
test.setTimeout(180_000)
test.use({actionTimeout:10000,navigationTimeout:15000})

const probe = 'a4000000-0000-4000-8000-000000000001'
const admin = 'a4000000-0000-4000-8000-000000000005'

function sql(statement: string) {
  execFileSync('docker',['compose','exec','-T','db','psql','-XAt','-U','postgres','-d','campusos','-v','ON_ERROR_STOP=1'],
    {cwd:'..', input:'set search_path=campusos,pg_catalog;\n'+statement,encoding:'utf8'})
}

function adminCode(secret:string,time:number) {
  const counter=Buffer.alloc(8)
  counter.writeBigInt64BE(BigInt(Math.floor(time/30000)))
  const digest=createHmac('sha1',secret).update(counter).digest()
  return ((digest.readUInt32BE(digest[19]&15)&0x7fffffff)%1000000).toString().padStart(6,'0')
}

async function login(page:Page,tenant:string,privileged=false) {
  await page.goto('/')
  await page.getByRole('link',{name:'Sign in with Keycloak'}).click()
  await page.locator('#username').fill(privileged?'local-admin':'local-probe')
  await page.locator('#password').fill(process.env[privileged?'CAMPUSOS_ADMIN_PASSWORD':'CAMPUSOS_SMOKE_PASSWORD']!)
  await page.locator('#kc-login').click()
  if (privileged) {
    const firstClock=await page.request.get('/api/v1/environment')
    const timestamp=Date.parse(firstClock.headers().date)
    // Keycloak may reject a code already consumed by the administration smoke test.
    await new Promise(resolve=>setTimeout(resolve,30000-timestamp%30000+500))
    const clock=await page.request.get('/api/v1/environment')
    await page.locator('#otp').fill(adminCode(process.env.CAMPUSOS_ADMIN_OTP!,Date.parse(clock.headers().date)))
    await page.locator('#kc-login').click()
  }
  await page.getByLabel('Active institution').selectOption(tenant)
  await expect(page.getByRole('heading',{name:'Overview',exact:true})).toBeVisible()
  const csrf=(await (await page.request.get('/api/v1/csrf')).json()).token as string
  return {'X-Institution-Id':tenant,'X-CSRF-TOKEN':csrf}
}

function localDateTime(date:Date) {
  return new Date(date.getTime()-date.getTimezoneOffset()*60000).toISOString().slice(0,16)
}

test('workspace persists decisions, reports authoritative conflicts, and loads scoped views',async({browser,page})=>{
  process.loadEnvFile('../.env')
  const tenant=randomUUID(),campus=randomUUID(),staff=randomUUID(),requester=randomUUID()
  sql(`begin;
    insert into institutions(id,slug,name,status) values ('${tenant}','workspace-${tenant}','Workspace verification','ACTIVE');
    insert into campuses(id,tenant_id,name,iana_zone) values ('${campus}','${tenant}','Verification Campus','UTC');
    insert into memberships(id,tenant_id,user_id,display_name,status) values
      ('${staff}','${tenant}','${admin}','Workspace Administrator','ACTIVE'),
      ('${requester}','${tenant}','${probe}','Workspace Requester','ACTIVE');
    insert into role_grants(tenant_id,membership_id,role_id,role_code,valid_from)
      select '${tenant}','${staff}',id,code,now() from roles where code='INSTITUTION_ADMIN';
    insert into role_grants(tenant_id,membership_id,role_id,role_code,campus_id,valid_from)
      select '${tenant}','${requester}',id,code,'${campus}',now() from roles where code='TECHNICIAN';
    commit;`)
  const other=await browser.newContext()
  const student=await other.newPage()
  const base='/api/v1/operations'
  try {
    const adminHeaders=await login(page,tenant,true)
    const expand=page.getByRole('button',{name:'Expand sidebar'})
    await page.getByRole('button',{name:'Collapse sidebar'}).press('Enter')
    await expect(expand).toBeVisible()
    await page.reload()
    await expect(expand).toBeVisible()
    const institution=page.getByRole('combobox',{name:'Active institution'})
    await expect(institution).toBeVisible()
    await expect(institution).toHaveValue(tenant)
    await page.getByRole('navigation',{name:'Workspace navigation'}).getByRole('link',{name:'Resources',exact:true}).press('Enter')
    await expect(page.getByRole('heading',{name:'Resources',exact:true})).toBeVisible()
    await expand.press('Space')
    await expect(page.getByRole('button',{name:'Collapse sidebar'})).toBeVisible()
    await page.getByRole('button',{name:'Add resource'}).click()
    await page.getByLabel('Resource name').fill('Concurrency Lab')
    await page.getByLabel('Type',{exact:true}).selectOption('LAB')
    await page.getByLabel('Campus',{exact:true}).selectOption(campus)
    await page.getByRole('button',{name:'Save resource'}).click()
    await expect(page.getByRole('dialog').getByText('Concurrency Lab')).toBeVisible()
    await page.getByRole('button',{name:'Close dialog'}).click()

    await page.getByRole('link',{name:'Workflow designer'}).click()
    await page.getByRole('button',{name:'New workflow'}).click()
    await page.getByLabel('Workflow name').fill('Lab review')
    await page.getByLabel('Stage name').fill('Institution review')
    await page.getByLabel('Reviewer role').selectOption('INSTITUTION_ADMIN')
    await page.getByRole('button',{name:'Save draft'}).click()
    await page.getByRole('button',{name:'Publish version'}).click()
    await page.getByRole('button',{name:'Publish workflow'}).click()
    await expect(page.getByText('Published · v1')).toBeVisible()

    const studentHeaders=await login(student,tenant)
    const studentSummary=student.getByRole('region',{name:'Workspace summary'})
    const myRequests=studentSummary.getByRole('link',{name:/My requests/i})
    await expect(myRequests).toHaveAccessibleName(/\b0\b/)
    await expect(studentSummary.getByRole('link',{name:/Unread/i})).toBeVisible()
    await expect(studentSummary.getByRole('link',{name:/Pending reviews/i})).toHaveCount(0)
    await expect(student.getByRole('region',{name:'Recent requests'})).toContainText('No requests yet.')
    await expect(student.getByRole('navigation',{name:'Workspace navigation'}).getByRole('link',{name:'Maintenance',exact:true})).toBeVisible()
    await expect(student.getByRole('link',{name:'Audit history'})).toHaveCount(0)
    await student.getByRole('button',{name:'Search workspace'}).click()
    await student.getByRole('searchbox',{name:'Search authorized records'}).fill('Concurrency')
    await student.getByRole('button',{name:/Concurrency Lab/}).click()
    await expect(student.getByRole('dialog').getByRole('heading',{name:'Concurrency Lab'})).toBeVisible()

    const templates=await (await student.request.get(base+'/templates',{headers:studentHeaders})).json()
    const resources=await (await student.request.get(base+'/resources',{headers:studentHeaders})).json()
    const start=new Date(Math.ceil((Date.now()+3600000)/60000)*60000)
    const end=new Date(start.getTime()+3600000)
    await student.getByRole('button',{name:'Request this resource'}).click()
    await student.getByLabel('Request title').fill('First lab request')
    await student.getByLabel('Approval workflow').selectOption(templates[0].id)
    await student.getByLabel('Starts',{exact:true}).fill(localDateTime(start))
    await student.getByLabel('Ends',{exact:true}).fill(localDateTime(end))
    await student.getByLabel('Purpose',{exact:true}).fill('Verify authoritative slot allocation')
    await student.getByRole('button',{name:'Submit for review'}).click()
    await expect(student.getByRole('dialog').getByText('In review',{exact:true})).toBeVisible()
    await student.getByRole('button',{name:'Close dialog'}).click()
    const competing=await student.request.post(base+'/requests',{headers:{...studentHeaders,'Idempotency-Key':randomUUID()},
      data:{title:'Competing lab request',purpose:'Verify authoritative slot allocation',workflowId:templates[0].id,
        resourceId:resources[0].id,startAt:start.toISOString(),endAt:end.toISOString()}})
    expect(competing.status(),await competing.text()).toBe(201)
    expect((await competing.json()).state).toBe('IN_REVIEW')

    await page.getByRole('link',{name:'Overview',exact:true}).click()
    const reviewerSummary=page.getByRole('region',{name:'Workspace summary'})
    await expect(reviewerSummary.getByRole('link',{name:/Pending reviews/i})).toHaveAccessibleName(/\b2\b/)
    const reviewQueue=page.getByRole('region',{name:'Awaiting your review'})
    await expect(reviewQueue.getByRole('link',{name:/Competing lab request/})).toBeVisible()
    await expect(page.getByRole('region',{name:'Recent requests'})).toHaveCount(0)
    await reviewQueue.getByRole('link',{name:/First lab request/}).click()
    await page.getByRole('button',{name:'Record decision'}).click()
    await expect(page.getByRole('status').getByText('Confirmed',{exact:true})).toBeVisible()
    await page.getByRole('button',{name:/Competing lab request/}).click()
    await page.getByRole('button',{name:'Record decision'}).click()
    await expect(page.getByRole('status').getByText('Allocation conflict',{exact:true})).toBeVisible()

    await student.getByRole('link',{name:'Overview',exact:true}).click()
    await expect(myRequests).toHaveAccessibleName(/\b2\b/)
    await myRequests.click()
    await student.getByRole('button',{name:'First lab request',exact:true}).click()
    await expect(student.getByRole('dialog').getByText('Confirmed',{exact:true})).toBeVisible()
    await student.getByRole('button',{name:'Close dialog'}).click()
    const calendarQuery=new URLSearchParams({from:new Date().toISOString(),to:new Date(Date.now()+10800000).toISOString()})
    const calendar=await student.request.get(base+'/calendar?'+calendarQuery,{headers:studentHeaders})
    expect(calendar.status(),await calendar.text()).toBe(200)
    expect(await calendar.json()).toMatchObject([{resourceName:'Concurrency Lab',state:'CONFIRMED'}])

    await page.getByRole('link',{name:'Analytics'}).click()
    await expect(page.getByRole('heading',{name:'Request volume'})).toBeVisible()
    await page.getByRole('link',{name:'Audit history'}).click()
    await expect(page.getByRole('button',{name:'Request allocation conflict'})).toBeVisible()
    await page.getByRole('link',{name:'Maintenance',exact:true}).click()
    await page.getByRole('button',{name:'Report an issue'}).click()
    await page.getByLabel('Issue title').fill('Intermittent light')
    await page.getByLabel('Campus',{exact:true}).selectOption(campus)
    await page.getByLabel('Location',{exact:true}).fill('Corridor')
    await page.getByLabel('Description',{exact:true}).fill('Light turns off during use.')
    await page.getByRole('button',{name:'Report issue'}).click()
    const ticket=page.getByRole('dialog')
    await expect(ticket.getByRole('heading',{name:'Intermittent light'})).toBeVisible()
    await ticket.getByLabel('Change status').selectOption('TRIAGED')
    await ticket.getByLabel('SLA deadline').fill(localDateTime(end))
    await ticket.getByRole('button',{name:'Apply change'}).click()
    await expect(ticket.getByText('Triaged',{exact:true}).first()).toBeVisible()
    await ticket.getByLabel('Change status').selectOption('ASSIGNED')
    await ticket.getByRole('combobox',{name:'Technician',exact:true}).selectOption(requester)
    await ticket.getByRole('button',{name:'Apply change'}).click()
    await expect(ticket.getByText('Assigned',{exact:true}).first()).toBeVisible()

    await student.getByRole('link',{name:'Notifications',exact:true}).click()
    await expect(student.getByText('First lab request · confirmed')).toBeVisible()
    await student.getByRole('button',{name:'Mark all as read'}).click()
    await expect(student.getByText('0 unread',{exact:true})).toBeVisible()
    await student.getByRole('link',{name:'Profile & settings'}).click()
    await student.getByRole('button',{name:/Dark workspace/}).click()
    await expect(student.locator('html')).toHaveAttribute('data-theme','dark')
    await student.reload()
    await expect(student.locator('html')).toHaveAttribute('data-theme','dark')
    await student.setViewportSize({width:390,height:844})
    const openNavigation=student.getByRole('button',{name:'Open navigation'})
    await openNavigation.click()
    await expect(student.getByRole('navigation',{name:'Workspace navigation'})).toBeVisible()
    await student.keyboard.press('Escape')
    await expect(openNavigation).toBeFocused()
    await expect(openNavigation).toHaveAttribute('aria-expanded','false')
    await openNavigation.press('Enter')
    await student.getByRole('link',{name:'Resource calendar'}).click()
    await expect(student.getByRole('heading',{name:'Resource calendar'})).toBeVisible()
    expect(await student.evaluate(()=>document.documentElement.scrollWidth<=window.innerWidth)).toBe(true)
    expect((await page.request.get(base+'/profile',{headers:adminHeaders})).ok()).toBe(true)
  } finally {
    await other.close()
    sql('begin;'+['notifications','outbox_events','audit_events','idempotency_records','ticket_events','resource_closures','allocations','maintenance_tickets',
      'reservations','decisions','approval_tasks','node_executions','workflow_instances','request_revisions','requests','workflow_versions',
      'workflow_definitions','resource_policies','resources','role_grants','memberships','campuses']
      .map(table=>`delete from ${table} where tenant_id='${tenant}';`).join('\n')+
      `delete from institutions where id='${tenant}'; commit;`)
  }
})
