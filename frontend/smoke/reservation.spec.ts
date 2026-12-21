import { test, expect, type Page } from '@playwright/test'
import { randomUUID } from 'node:crypto'
import { openWorkspaceTools, signIn,sql } from './localIdentity'

test.skip(process.env.CAMPUSOS_TEST_BOOKING!=='1','Requires local Keycloak and PostgreSQL fixtures')
test.setTimeout(240_000)

test('100 competing approvals, replay, cancellation, outages and custody',async({page,browser})=>{
  process.loadEnvFile('../.env')
  const tenant=randomUUID(), manager=randomUUID(), reviewer=randomUUID(), campus=randomUUID()
  sql(`begin;
    insert into institutions(id,slug,name,status) values ('${tenant}','booking-${tenant}','Booking test','ACTIVE');
    insert into campuses(id,tenant_id,name,iana_zone) values ('${campus}','${tenant}','Central','UTC');
    insert into memberships(id,tenant_id,user_id,display_name,status) values
      ('${manager}','${tenant}','a4000000-0000-4000-8000-000000000005','Manager','ACTIVE'),
      ('${reviewer}','${tenant}','a4000000-0000-4000-8000-000000000001','Reviewer','ACTIVE');
    insert into role_grants(tenant_id,membership_id,role_id,role_code,valid_from)
      select '${tenant}',case when code='FACULTY' then '${reviewer}'::uuid else '${manager}'::uuid end,id,code,now()
      from roles where code in ('FACULTY','INSTITUTION_ADMIN');commit;`)
  const sessions:Page[]=[]
  const path='/api/v1/'
  async function client(p:Page) {
    const token=(await (await p.request.get(path+'csrf')).json()).token
    const headers={'X-Institution-Id':tenant,'X-CSRF-TOKEN':token}
    return {post:(url:string,data:unknown)=>p.request.post(path+url,{headers,data}),
      get:(url:string)=>p.request.get(path+url,{headers})}
  }
  try {
    await signIn(page,tenant,true)
    const owner=await client(page)
    const def=await (await owner.post('workflows',{name:'Equipment review'})).json()
    expect((await owner.post('workflows/'+def+'/publish',{expectedVersion:0})).status()).toBe(200)
    const rules={workflowId:def,opensAtHour:0,closesAtHour:24,maxMinutes:180,noticeMinutes:0,horizonDays:30}
    // Reload after publishing so the resource editor sees the new definition.
    await page.reload()
    await openWorkspaceTools(page)
    await page.getByRole('link',{name:'Resources',exact:true}).click()
    await page.getByRole('link',{name:'Reservation policies'}).click()
    await page.getByText('Add resource',{exact:true}).click()
    await page.getByLabel('Resource name',{exact:true}).fill('Projector')
    await page.getByLabel('Resource type',{exact:true}).fill('EQUIPMENT')
    await page.getByLabel('Maximum duration (minutes)').fill('180')
    await page.getByRole('button',{name:'Create resource'}).click()
    await expect(page.getByText('Resource created.',{exact:true})).toBeVisible()
    const resource=(await (await owner.get('resources?q=Projector')).json())[0].id
    const start=new Date(); start.setUTCDate(start.getUTCDate()+1); start.setUTCHours(10,0,0,0)
    const time=(minutes:number)=>new Date(+start+minutes*60000).toISOString()
    const slot=(a:number,b:number)=>({resourceId:resource,start:time(a),end:time(b)})
    const submit=(i:string,a=0,b=60)=>owner.post('requests',{definitionId:def,purpose:i,key:i,booking:slot(a,b)})
    const reviewers=[]
    for(let i=0;i<6;i++){
      const p=await browser.newPage({baseURL:'http://127.0.0.1:18080'})
      sessions.push(p); await signIn(p,tenant,false); reviewers.push(await client(p))
    }
    const requestForm=page.getByRole('group',{name:'Request this resource'})
    await requestForm.getByLabel('Start with UTC offset').fill(time(0))
    await requestForm.getByLabel('End with UTC offset').fill(time(60))
    await requestForm.getByLabel('Booking purpose').fill('Race 0')
    await requestForm.getByRole('button',{name:'Request reservation'}).click()
    await expect(page.getByText('Reservation IN_REVIEW',{exact:true})).toBeVisible()
    for(let i=1;i<100;i++) expect((await submit('Race '+i)).status()).toBe(201)
    const revised=await owner.post('resources/'+resource+'/policies',{expectedVersion:1,rules:{...rules,maxMinutes:30}})
    expect(revised.status(),await revised.text()).toBe(200)
    expect((await submit('New limit')).status()).toBe(422)
    expect(sql(`select count(distinct policy_id) from reservations where tenant_id='${tenant}'`)).toBe('1')
    expect((await reviewers[0].post('resources/'+resource+'/outages',{start:time(0),end:time(60),reason:'Denied'})).status()).toBe(403)
    const before=await owner.get('resources/'+resource+'/availability?'+new URLSearchParams({from:time(0),until:time(120)}))
    expect(await before.json()).toEqual([])
    const tasks=await (await reviewers[0].get('tasks')).json() as {id:string}[]
    expect(tasks).toHaveLength(100)
    const decide=(id:string,n:number)=>reviewers[n%reviewers.length].post('tasks/'+id+'/decisions',{expectedVersion:0,outcome:'APPROVE',key:id})
    const responses=await Promise.all(tasks.map((t,n)=>decide(t.id,n)))
    expect(responses.map(r=>r.status()).filter(s=>s===200)).toHaveLength(1)
    expect(responses.map(r=>r.status()).filter(s=>s===409)).toHaveLength(99)
    const loser=responses.findIndex(r=>r.status()===409)
    const conflict=await responses[loser].json()
    expect(conflict.state).toBe('ALLOCATION_CONFLICT')
    const replay=await decide(tasks[loser].id,0)
    expect(replay.status()).toBe(409); expect(await replay.json()).toEqual(conflict)
    const bookingList=async()=>await (await owner.get('reservations')).json() as {id:string;requestId:string;state:string;version:number}[]
    const winner=(await bookingList()).find(b=>b.state==='CONFIRMED')!
    expect(sql(`select count(*) from decisions where tenant_id='${tenant}'`)).toBe('100')
    for(const table of ['audit_events','outbox_events']) {
      const column=table==='audit_events'?'action':'event_type'
      expect(sql(`select count(*) from ${table} where tenant_id='${tenant}' and ${column}='RESERVATION_CONFIRMED'`)).toBe('1')
    }
    expect(sql(`select count(*) from allocations where tenant_id='${tenant}' and active`)).toBe('1')
    const approveNext=async(name:string,a:number,b:number)=>{
      const submitted=await submit(name,a,b)
      expect(submitted.status(),await submitted.text()).toBe(201)
      const task=(await (await reviewers[0].get('tasks')).json())[0]
      return decide(task.id,0)
    }
    expect((await owner.post('resources/'+resource+'/policies',{expectedVersion:2,rules})).status()).toBe(200)
    expect((await approveNext('Adjacent',60,90)).status()).toBe(200)
    expect((await owner.post('reservations/'+winner.id+'/cancel',{expectedVersion:winner.version})).status()).toBe(200)
    expect((await approveNext('Rebook',0,60)).status()).toBe(200)
    const outage=await owner.post('resources/'+resource+'/outages',{start:time(10),end:time(40),reason:'Local repair'})
    expect(outage.status(),await outage.text()).toBe(200)
    expect(sql(`select count(*) from outbox_events where tenant_id='${tenant}' and event_type='RESERVATION_OUTAGE_IMPACT'`)).toBe('1')
    const impactId=sql(`select aggregate_id from outbox_events where tenant_id='${tenant}' and event_type='RESERVATION_OUTAGE_IMPACT'`)
    const remaining=(await bookingList()).find(b=>b.id===impactId && b.state==='CONFIRMED')!
    expect((await owner.post('reservations/'+remaining.id+'/cancel',{expectedVersion:remaining.version})).status()).toBe(200)
    expect((await approveNext('Closed interval',15,25)).status()).toBe(409)
    expect((await approveNext('Outage end',40,50)).status()).toBe(200)
    expect((await submit('Concurrent outage',120,150)).status()).toBe(201)
    const pending=(await (await reviewers[1].get('tasks')).json())[0]
    const [approval,closure]=await Promise.all([decide(pending.id,1),
      owner.post('resources/'+resource+'/outages',{start:time(120),end:time(150),reason:'Concurrent repair'})])
    expect(closure.status()).toBe(200)
    expect([200,409]).toContain(approval.status())
    const raced=await approval.json()
    const racedBooking=(await bookingList()).find(b=>b.requestId===raced.id)!
    expect(sql(`select count(*) from outbox_events where aggregate_id='${racedBooking.id}' and event_type='RESERVATION_OUTAGE_IMPACT'`))
      .toBe(approval.status()===200?'1':'0')
    expect((await approveNext('Outage retry',120,150)).status()).toBe(409)
    const availability=page.getByRole('group',{name:'Availability',exact:true})
    await availability.getByLabel('Start with UTC offset').fill(time(0))
    await availability.getByLabel('End with UTC offset').fill(time(90))
    await availability.getByRole('button',{name:'View calendar'}).click()
    await expect(page.locator('.availability-track .outage')).toHaveCount(1)
    const cal=await owner.get('resources/'+resource+'/availability?'+new URLSearchParams({from:time(0),until:time(90)}))
    const calendar=await cal.json()
    expect(calendar.some((b:{kind:string})=>b.kind==='OUTAGE')).toBe(true)
    expect(Object.keys(calendar[0]).sort()).toEqual(['end','kind','start'])
    // Create an already-confirmed fixture directly; immutable allocations still enforce its bounds.
    const active=sql(`with req as (insert into requests(tenant_id,requester_id,workflow_version_id,state)
      select '${tenant}','${manager}',id,'CONFIRMED' from workflow_versions where tenant_id='${tenant}' returning id),
      inst as (insert into workflow_instances(tenant_id,request_id,state) select '${tenant}',id,'COMPLETED' from req)
      insert into reservations(tenant_id,request_id,resource_id,policy_id,requested_slot,state)
      select '${tenant}',req.id,'${resource}',p.id,tstzrange(now()-interval '1 hour',now()+interval '1 hour','[)'),'CONFIRMED'
      from req,resource_policies p where p.resource_id='${resource}' order by p.revision desc limit 1 returning id`)
    sql(`insert into allocations(tenant_id,reservation_id,resource_id,slot) select tenant_id,id,resource_id,requested_slot from reservations where id='${active}'`)
    for(const [i,action] of ['CHECK_OUT','DAMAGE','CHECK_IN'].entries())
      expect((await owner.post('reservations/'+active+'/actions',{expectedVersion:i,action})).status()).toBe(200)
    expect(sql(`select count(*) from custody_events where reservation_id='${active}'`)).toBe('3')
  } finally {
    await Promise.all(sessions.map(s=>s.close()))
    const tables=['audit_events','outbox_events','custody_events','allocations','reservations','resource_closures','resource_policies','resources',
      'idempotency_records','decisions','approval_tasks','node_executions','workflow_instances','request_revisions','requests',
      'workflow_versions','workflow_definitions','role_grants','memberships','campuses']
    sql('begin;'+tables.map(t=>`delete from ${t} where tenant_id='${tenant}';`).join('\n')+
      `delete from institutions where id='${tenant}';commit;`)
  }
})
