import { expect, test, type Page } from '@playwright/test'
import { randomUUID } from 'node:crypto'
import { signIn, sql } from './localIdentity'

test.skip(process.env.CAMPUSOS_TEST_ACADEMICS!=='1','Requires local Compose and the department demo identities')
test.setTimeout(160_000)

test('College configures an empty department and routes its student to the assigned advisor', async ({browser,page})=>{
  process.loadEnvFile('../.env')
  const tenant=randomUUID(),campus=randomUUID(),admin=randomUUID(),student=randomUUID(),workflow=randomUUID(),room=randomUUID()
  const advisor='ffffffff-ffff-4fff-bfff-ffff'+randomUUID().slice(-8)
  const alternate='00000000-0000-4000-8000-0000'+randomUUID().slice(-8)
  const headReview=randomUUID()
  const context=await browser.newContext()
  const learner=await context.newPage()
  const header={'X-Institution-Id':tenant}
  const headers=async(p:Page)=>({...header,'X-CSRF-TOKEN':(await (await p.request.get('/api/v1/csrf')).json()).token})
  sql(`begin;
    insert into institutions(id,slug,name,status) values ('${tenant}','college-${tenant}','Academic test','ACTIVE');
    insert into campuses(id,tenant_id,name,iana_zone) values ('${campus}','${tenant}','West','UTC');
    insert into memberships(id,tenant_id,user_id,display_name,status,home_campus_id) values
      ('${admin}','${tenant}','a4000000-0000-4000-8000-000000000005','Registrar','ACTIVE','${campus}'),
      ('${student}','${tenant}','a4000000-0000-4000-8000-000000000001','Learner','ACTIVE','${campus}');
    insert into role_grants(tenant_id,membership_id,role_id,role_code,valid_from)
      select '${tenant}','${admin}',id,code,now() from roles where code='INSTITUTION_ADMIN';
    commit;`)
  try {
    await signIn(page,tenant,true)
    await page.getByRole('link',{name:'Administration',exact:true}).click()
    const academics=page.getByRole('button',{name:'Academics',exact:true})
    await academics.click()
    await expect(page.getByText(/Add a campus and department/)).toBeVisible()
    await page.getByRole('button',{name:'Organization',exact:true}).click()
    await page.getByLabel('Unit name').fill('Design')
    await page.getByLabel('Parent unit').selectOption(campus)
    await page.getByRole('button',{name:'Save unit'}).click()
    await expect(page.getByRole('button',{name:'Edit Design'})).toBeVisible()
    const dept=sql(`select id from departments where tenant_id='${tenant}'`)
    sql(`begin;
      insert into memberships(id,tenant_id,user_id,display_name,status,home_campus_id)
        select case when right(subject,4)='1103' then '${advisor}'::uuid else '${alternate}'::uuid end,
          '${tenant}',id,case when right(subject,4)='1103' then 'Assigned' else 'Alternate' end,'ACTIVE','${campus}'
        from users where subject in ('0e36dc90-8cb0-4c38-8a12-0032464a1103','0e36dc90-8cb0-4c38-8a12-0032464a1104');
      insert into role_grants(tenant_id,membership_id,role_id,role_code,department_id,valid_from)
        select '${tenant}',m.id,r.id,r.code,'${dept}',now() from memberships m join roles r
          on r.code=case when m.id='${student}' then 'STUDENT' else 'FACULTY' end
          where m.tenant_id='${tenant}' and m.id<>'${admin}';
      insert into role_grants(tenant_id,membership_id,role_id,role_code,department_id,valid_from)
        select '${tenant}',m.id,r.id,r.code,'${dept}',now() from memberships m join roles r on r.code='HOD'
        where m.tenant_id='${tenant}' and m.id in ('${advisor}','${alternate}');
      insert into resources(id,tenant_id,campus_id,type,name,capacity,status)
        values ('${room}','${tenant}','${campus}','ROOM','Studio',25,'ACTIVE');
      insert into resource_policies(tenant_id,resource_id,revision,rules,effective_at) values ('${tenant}','${room}',1,'{}',now());
      insert into workflow_definitions(id,tenant_id,department_id,name,draft_graph) values
        ('${workflow}','${tenant}','${dept}','Studio review','{"stages":[{"label":"Advisor","role":"FACULTY","scope":"DEPARTMENT"}]}'),
        ('${headReview}','${tenant}','${dept}','Head review','{"stages":[{"label":"Head","role":"HOD","scope":"DEPARTMENT"}]}');
      insert into workflow_versions(tenant_id,definition_id,number,graph,publisher_id)
        select tenant_id,id,1,draft_graph,'${admin}' from workflow_definitions where id in ('${workflow}','${headReview}');
      commit;`)
    await page.reload()
    await academics.click()
    await expect(page.getByRole('button',{name:'Create programme'})).toBeInViewport()
    await expect(page.getByLabel('Department code')).toHaveCount(0)
    const capture = async (name:string)=>{
      if(process.env.CAMPUSOS_LAYOUT_CHECK) await page.screenshot({path:'../.local/approval-check/'+name+'.png'})
    }
    await capture('programme')
    await page.setViewportSize({width:390,height:844})
    await expect(page.getByRole('button',{name:'Create programme'})).toBeInViewport()
    await capture('phone')
    expect(await page.evaluate(()=>document.documentElement.scrollWidth<=window.innerWidth)).toBe(true)
    for(const [kind,name] of [['Programme','Bachelor'],['Branch','Textiles'],['Batch','2026'],['Section','Group A']]){
      if(kind!=='Programme') await page.getByRole('button',{name:'Add '+kind.toLowerCase(),exact:true}).click()
      await page.getByLabel(kind+' name').fill(name)
      if(kind==='Batch'){
        await page.getByLabel('Academic year').fill('2026-27')
        await page.getByLabel('Current semester').fill('1')
      }
      if(kind==='Section') await page.getByLabel('Faculty advisor').selectOption(advisor)
      await page.getByRole('button',{name:'Create '+kind.toLowerCase()}).click()
      await expect(page.getByRole('button',{name:'Edit '+name})).toBeVisible()
      if(kind==='Programme'){
        await expect(page.getByRole('button',{name:'Add branch',exact:true})).toBeInViewport()
        await capture('saved')
        await page.setViewportSize({width:1280,height:800})
        await page.getByLabel('Programme name').fill(name)
        await page.getByRole('button',{name:'Create programme'}).click()
        await expect(page.getByRole('alert')).toContainText('already exists')
      }
    }
    await page.getByRole('button',{name:'Department settings',exact:true}).click()
    await page.getByLabel('Department code').fill('DES')
    await page.getByLabel('Designated HOD').selectOption(advisor)
    await page.getByRole('button',{name:'Save department settings'}).click()
    await expect(page.getByText('Department settings saved.')).toBeVisible()
    await page.getByRole('button',{name:'Student assignments',exact:true}).click()
    await page.getByLabel('Department student').selectOption(student)
    await page.getByLabel('Assigned section').selectOption({index:1})
    await page.getByRole('button',{name:'Save student assignment'}).click()
    await expect(page.getByText('Student assignment saved.')).toBeVisible()
    await page.getByRole('button',{name:'Booking policies',exact:true}).click()
    await page.getByLabel('Booking resource').selectOption(room)
    await page.getByLabel(/Assign this resource/).check()
    await page.getByRole('combobox',{name:'Default workflow',exact:true}).selectOption(workflow)
    await page.getByRole('button',{name:'Save booking policy'}).click()
    await expect(page.getByText('Booking policy saved.')).toBeVisible()
    const url='/api/v1/admin/academics/'+dept
    const auth=await headers(page)
    expect((await page.request.post(url+'/settings',{headers:auth,data:{code:'DES',hodId:student,active:true}})).status()).toBe(400)
    expect((await page.request.post(url+'/routes',{headers:auth,data:{resourceId:room,revision:1,defaultId:workflow}})).status()).toBe(409)
    expect((await page.request.post(url+'/enrolments',{headers:auth,data:{studentId:student,sectionId:randomUUID()}})).status()).toBe(409)
    await signIn(learner,tenant,false)
    expect((await learner.request.get(url,{headers:header})).status()).toBe(403)
    const studentHeaders=await headers(learner)
    const submit=()=>learner.request.post('/api/v1/operations/requests',{headers:{...studentHeaders,'Idempotency-Key':randomUUID()},
      data:{workflowId:workflow,resourceId:room,title:'Textile workshop',purpose:'Practical',
        startAt:new Date(Date.now()+86400000).toISOString(),endAt:new Date(Date.now()+90000000).toISOString()}})
    const response=await submit()
    expect(response.ok(),await response.text()).toBe(true)
    expect(sql(`select assignee_id from approval_tasks where tenant_id='${tenant}'`)).toBe(advisor)
    const headRequest=await learner.request.post('/api/v1/operations/requests',{
      headers:{...studentHeaders,'Idempotency-Key':randomUUID()},
      data:{workflowId:headReview,title:'Department visit',purpose:'Study tour'}})
    expect(headRequest.ok()).toBe(true)
    expect(sql(`select count(*) from approval_tasks where tenant_id='${tenant}' and assignee_id='${advisor}'`)).toBe('2')
    sql(`update role_grants set revoked_at=now() where tenant_id='${tenant}' and membership_id='${advisor}' and role_code='FACULTY'`)
    expect((await submit()).status()).toBe(409)
    expect((await page.request.post(url+'/settings',{headers:auth,data:{code:'DES',active:false}})).ok()).toBe(true)
    const closed=await learner.request.post('/api/v1/operations/requests',{
      headers:{...studentHeaders,'Idempotency-Key':randomUUID()},
      data:{workflowId:headReview,title:'Second visit',purpose:'Study tour'}})
    expect(closed.status()).toBe(409)
    expect((await closed.json()).detail).toContain('closed to new requests')
    expect((await submit()).status()).toBe(409)
  } finally {
    await context.close()
    sql('begin;'+['notifications','outbox_events','audit_events','idempotency_records','reservations','approval_tasks',
      'node_executions','workflow_instances','request_revisions','requests','workflow_versions','workflow_definitions',
      'resource_policies','resources','academic_enrolments','academic_units','academic_departments','role_grants','memberships',
      'departments','campuses'].map(t=>`delete from ${t} where tenant_id='${tenant}';`).join('\n')+
      `delete from institutions where id='${tenant}';commit;`)
  }
})
