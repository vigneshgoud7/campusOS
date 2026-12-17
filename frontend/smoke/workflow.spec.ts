import { expect, test, type Page } from '@playwright/test'
import { createHmac, randomUUID } from 'node:crypto'
import { execFileSync } from 'node:child_process'

test.skip(process.env.CAMPUSOS_TEST_WORKFLOW !== '1','Requires the fictional local identity and PostgreSQL fixtures')
test.setTimeout(90_000)

function sql(statement:string) {
  const psql=process.env.CAMPUSOS_TEST_PSQL
  const args=['-Xq','-v','ON_ERROR_STOP=1','-U','postgres','-d','campusos']
  execFileSync(psql || 'docker',psql ? args : ['compose','exec','-T','db','psql',...args],{
    cwd:'..',input:'set search_path=campusos,pg_catalog;\n'+statement,stdio:['pipe','pipe','pipe'],
    env:{...process.env,PGPASSWORD:process.env.POSTGRES_PASSWORD},
  })
}

async function signIn(page:Page,tenant:string,admin:boolean) {
  await page.goto('/api/login/start/keycloak')
  await page.locator('#username').fill(admin?'local-admin':'local-probe')
  await page.locator('#password').fill((admin?process.env.CAMPUSOS_ADMIN_PASSWORD:process.env.CAMPUSOS_SMOKE_PASSWORD)!)
  await page.locator('#kc-login').click()
  if(admin) {
    const clock=await page.request.get('/api/v1/environment')
    const counter=Buffer.alloc(8)
    counter.writeBigInt64BE(BigInt(Math.floor(Date.parse(clock.headers().date)/30000)))
    const digest=createHmac('sha1',process.env.CAMPUSOS_ADMIN_OTP!).update(counter).digest()
    const token=(digest.readUInt32BE(digest[19]&15)&0x7fffffff)%1000000
    await page.locator('#otp').fill(token.toString().padStart(6,'0'))
    await page.locator('#kc-login').click()
  }
  await Promise.all([page.waitForEvent('load'),page.getByLabel('Active institution').selectOption(tenant)])
  await expect(page.getByRole('heading',{name:'Workflows',exact:true})).toBeVisible()
}

test('publish revisions, return and resubmit a pinned request, then approve it',async({page,browser})=>{
  process.loadEnvFile('../.env')
  const tenant=randomUUID(), admin=randomUUID(), reviewer=randomUUID()
  sql(`begin;
    insert into institutions(id,slug,name,status) values ('${tenant}','wf-${tenant}','Workflow test','ACTIVE');
    insert into memberships(id,tenant_id,user_id,display_name,status) values
      ('${admin}','${tenant}','a4000000-0000-4000-8000-000000000005','Owner','ACTIVE'),
      ('${reviewer}','${tenant}','a4000000-0000-4000-8000-000000000001','Reviewer','ACTIVE');
    insert into role_grants(tenant_id,membership_id,role_id,role_code,valid_from)
      select '${tenant}',case when code='FACULTY' then '${reviewer}'::uuid else '${admin}'::uuid end,id,code,now()
      from roles where code in ('FACULTY','INSTITUTION_ADMIN'); commit;`)
  const review=await browser.newPage({baseURL:'http://127.0.0.1:18080'})
  try {
    await signIn(page,tenant,true)
    await page.getByText('Workflow editor',{exact:true}).click()
    await page.getByLabel('Workflow name').fill('Equipment review')
    await page.getByRole('button',{name:'Create draft'}).click()
    const editor=page.getByLabel('Graph JSON')
    const graph=JSON.parse(await editor.inputValue())
    await editor.fill(JSON.stringify({...graph,edges:[]}))
    await page.getByRole('button',{name:'Publish version'}).click()
    await expect(page.getByRole('alert')).toContainText('START')
    graph.nodes.find((n:{type:string})=>n.type==='REVIEW').scope='INSTITUTION'
    await editor.fill(JSON.stringify(graph))
    await page.getByRole('button',{name:'Save draft'}).click()
    await expect(page.getByText('Equipment review · draft 1',{exact:true})).toBeVisible()
    await page.getByRole('button',{name:'Publish version'}).click()
    await expect(page.getByText(/draft 2 · published v1/)).toBeVisible()
    await page.getByText('Submit a request',{exact:true}).click()
    await page.getByLabel('Purpose',{exact:true}).fill('First request')
    await page.getByRole('button',{name:'Submit request'}).click()
    await page.getByText('My requests (1)',{exact:true}).click()
    await expect(page.getByText('First request · IN_REVIEW')).toBeVisible()
    await editor.fill(JSON.stringify({nodes:[{id:'s',type:'START'},{id:'e',type:'END'}],edges:[{from:'s',to:'e'}]}))
    await page.getByRole('button',{name:'Publish version'}).click()
    await expect(page.getByText(/draft 3 · published v2/)).toBeVisible()
    await signIn(review,tenant,false)
    await review.getByText('Review inbox (1)',{exact:true}).click()
    await review.getByLabel('Decision',{exact:true}).selectOption('RETURN')
    await review.getByLabel('Reason',{exact:true}).fill('Add details')
    await review.getByRole('button',{name:'Record decision'}).click()
    await expect(review.getByText('Review inbox (0)')).toBeVisible()
    await page.getByRole('button',{name:'Refresh workflows'}).click()
    await page.getByLabel('Revised notes').fill('Updated details')
    await page.getByRole('button',{name:'Resubmit'}).click()
    await expect(page.getByText('First request · IN_REVIEW')).toBeVisible()
    await review.getByRole('button',{name:'Refresh workflows'}).click()
    await review.getByRole('button',{name:'Record decision'}).click()
    await expect(review.getByText('Review inbox (0)')).toBeVisible()
    await page.getByRole('button',{name:'Refresh workflows'}).click()
    await expect(page.getByText('First request · COMPLETED')).toBeVisible()
    await expect(page.getByText('Workflow version 1',{exact:true})).toBeVisible()
    await page.getByLabel('Purpose',{exact:true}).fill('Second request')
    await page.getByRole('button',{name:'Submit request'}).click()
    await expect(page.getByText('Second request · COMPLETED')).toBeVisible()
    await expect(page.getByText('Workflow version 2',{exact:true})).toBeVisible()
  } finally {
    await review.close()
    const tables=['audit_events','idempotency_records','decisions','approval_tasks','node_executions','workflow_instances',
      'request_revisions','requests','workflow_versions','workflow_definitions','role_grants','memberships']
    sql('begin;'+tables.map(t=>`delete from ${t} where tenant_id='${tenant}';`).join('\n')+
        `delete from institutions where id='${tenant}'; commit;`)
  }
})
