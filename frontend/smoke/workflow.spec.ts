import { expect, test } from '@playwright/test'
import { randomUUID } from 'node:crypto'
import { sql, signIn } from './localIdentity'

test.skip(process.env.CAMPUSOS_TEST_WORKFLOW !== '1','Requires the fictional local identity and PostgreSQL fixtures')
test.setTimeout(90_000)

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
    await page.getByRole('link',{name:'My requests',exact:true}).click()
    await page.getByRole('link',{name:'Graph workflows'}).click()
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
    await review.getByRole('link',{name:'My requests',exact:true}).click()
    await review.getByRole('link',{name:'Graph workflows'}).click()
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
