import { expect, test, type Page } from '@playwright/test'
import { randomUUID } from 'node:crypto'
import { signIn, signInAs, sql } from './localIdentity'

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
    await page.getByRole('button',{name:'Student enrolment',exact:true}).click()
    await page.getByLabel('Department student').selectOption(student)
    await page.getByLabel('Assigned section').selectOption({index:1})
    await page.getByRole('button',{name:'Save student enrolment'}).click()
    await expect(page.getByText('Student enrolment saved.')).toBeVisible()
    await page.getByRole('button',{name:'Booking policies',exact:true}).click()
    await page.getByLabel('Booking resource').selectOption(room)
    await page.getByLabel(/Assign this resource/).check()
    await page.getByRole('combobox',{name:'Default workflow',exact:true}).selectOption(workflow)
    await page.getByRole('button',{name:'Save booking policy'}).click()
    await expect(page.getByText('Booking policy saved.')).toBeVisible()
    const url='/api/v1/admin/academics/'+dept
    const auth=await headers(page)
    const imports='/api/v1/admin/imports'
    const csv='college_id_number,full_name,college_email,role,campus,department,programme,branch,batch,section\r\n'
    const studentRow='ST-002,"Rao, Example",student-02@example.invalid,STUDENT,West,Design,Bachelor,Textiles,2026,Group A'
    const upload=(rows:string)=>page.getByLabel('College CSV').setInputFiles({
      name:'people.csv',mimeType:'text/csv',buffer:Buffer.from('\uFEFF'+csv+rows+'\r\n')})
    await page.getByRole('button',{name:'Bulk import'}).click()
    const preview=page.waitForResponse(r=>r.url().endsWith('/admin/imports/preview'),{timeout:8000})
    await upload(studentRow+'\r\n'+studentRow)
    const checked=await preview
    expect(checked.ok(),await checked.text()).toBe(true)
    await expect(page.getByText(/Duplicate college ID/)).toBeVisible()
    expect(sql(`select count(*) from college_imports where tenant_id='${tenant}'`)).toBe('0')
    await upload(studentRow+'\r\nFAC-1,Instructor,teacher@example.invalid,FACULTY,West,Design,,,,\r\nEMP-1,Head,head@example.invalid,HOD,West,Design,,,,')
    await expect(page.getByText(/3 ready/)).toBeVisible()
    const confirm=page.getByRole('button',{name:'Confirm import'})
    await expect(confirm).toBeDisabled()
    await page.getByLabel(/I approve department head/).check()
    await confirm.click()
    await expect(page.getByText('3 pending sign-ins created.')).toBeVisible()
    const list=await (await page.request.get(imports,{headers:auth})).json()
    const head=list.find((x:{roleCode:string})=>x.roleCode==='HOD')
    expect((await page.request.delete(imports+'/'+head.id,{headers:auth})).ok()).toBe(true)
    const newcomer=await browser.newPage({baseURL:new URL(page.url()).origin})
    try {
      await signInAs(newcomer,tenant,'student-02',process.env.CAMPUSOS_DEMO_STUDENT_02_PASSWORD!)
      const record=await (await newcomer.request.get('/api/v1/operations/profile/details',{headers:header})).json()
      expect(record.collegeId).toBe('ST-002')
      expect(record.sections[0].section).toBe('Bachelor / Textiles / 2026 / Group A')
      expect((await newcomer.request.get(imports,{headers:header})).status()).toBe(403)
    } finally {await newcomer.context().close()}
    expect((await page.request.post(url+'/settings',{headers:auth,data:{code:'DES',hodId:student,active:true}})).status()).toBe(400)
    expect((await page.request.post(url+'/routes',{headers:auth,data:{resourceId:room,revision:1,defaultId:workflow}})).status()).toBe(409)
    expect((await page.request.post(url+'/enrolments',{headers:auth,data:{studentId:student,sectionId:randomUUID()}})).status()).toBe(409)
    await signIn(learner,tenant,false)
    expect((await learner.request.get(url,{headers:header})).status()).toBe(403)
    const studentHeaders=await headers(learner)
    const sections=await learner.request.get('/api/v1/operations/booking-sections?resourceId='+room,{headers:header})
    const choices=await sections.json()
    expect(choices).toEqual([{id:expect.any(String),label:'Bachelor / Textiles / 2026 / Group A · Semester 1'}])
    const submit=()=>learner.request.post('/api/v1/operations/requests',{headers:{...studentHeaders,'Idempotency-Key':randomUUID()},
      data:{workflowId:workflow,resourceId:room,title:'Textile workshop',purpose:'Practical',
        booking:{kind:'PRACTICAL',course:'Textile design',sectionId:choices[0].id,attendees:25},
        startAt:new Date(Date.now()+86400000).toISOString(),endAt:new Date(Date.now()+90000000).toISOString()}})
    const response=await submit()
    expect(response.ok(),await response.text()).toBe(true)
    const detail=await learner.request.get('/api/v1/operations/requests/'+(await response.json()).id,{headers:header})
    expect(await detail.json()).toMatchObject({sectionLabel:choices[0].label,booking:{attendees:25,course:'Textile design'}})
    expect(sql(`select assignee_id from approval_tasks where tenant_id='${tenant}'`)).toBe(advisor)
    const headRequest=await learner.request.post('/api/v1/operations/requests',{
      headers:{...studentHeaders,'Idempotency-Key':randomUUID()},
      data:{workflowId:headReview,title:'Department visit',purpose:'Study tour'}})
    expect(headRequest.ok()).toBe(true)
    expect(sql(`select count(*) from approval_tasks where tenant_id='${tenant}' and assignee_id='${advisor}'`)).toBe('2')
    const reviewer=await browser.newPage({baseURL: new URL(page.url()).origin})
    await signInAs(reviewer,tenant,'faculty-01',process.env.CAMPUSOS_DEMO_FACULTY_01_PASSWORD!)
    const authReviewer=await headers(reviewer)
    const queue='/api/v1/operations/approvals'
    const review=async()=>{
      const tasks=await reviewer.request.get(queue,{headers:authReviewer})
      return (await tasks.json()).find((task:{title:string})=>task.title==='Textile workshop')
    }
    const first=await review()
    expect(first.sectionLabel).toBe(choices[0].label)
    sql(`update resources set capacity=20 where tenant_id='${tenant}' and id='${room}'`)
    const denied=await reviewer.request.post(queue+'/'+first.id,{headers:authReviewer,data:{version:first.version,outcome:'APPROVE'}})
    expect(denied.status()).toBe(409)
    expect((await denied.json()).detail).toContain('capacity')
    expect((await review()).id).toBe(first.id)
    sql(`update resources set capacity=25 where tenant_id='${tenant}' and id='${room}'`)
    const returned=await reviewer.request.post(queue+'/'+first.id,{headers:authReviewer,
      data:{version:first.version,outcome:'RETURN',reason:'Clarify the workshop goals'}})
    expect(returned.ok()).toBe(true)
    const revision=await learner.request.post('/api/v1/operations/requests/'+first.requestId+'/resubmit',
      {headers:studentHeaders,data:{purpose:'Fabric selection workshop'}})
    expect(revision.ok()).toBe(true)
    expect(await review()).toMatchObject({sectionLabel:choices[0].label,attendees:25,course:'Textile design',purpose:'Fabric selection workshop'})
    const future=(days:number)=>new Date(Date.now()+days*86400000).toISOString().slice(0,10)
    const timetable='/api/v1/operations/timetable'
    await page.getByRole('link',{name:'Timetable',exact:true}).click()
    await page.getByRole('button',{name:'Schedule class'}).click()
    const editor=page.getByRole('dialog')
    await editor.getByLabel('Department',{exact:true}).selectOption(dept)
    await editor.getByLabel('Course',{exact:true}).fill('Fabric science')
    await editor.getByLabel('Section',{exact:true}).selectOption(choices[0].id)
    await editor.getByLabel('Faculty',{exact:true}).selectOption(advisor)
    await editor.getByLabel('Room',{exact:true}).selectOption(room)
    await editor.getByLabel('First date').fill(future(15))
    await editor.getByLabel('Number of weeks').fill('3')
    await editor.getByLabel('Start time').fill('10:00')
    await editor.getByLabel('End time').fill('11:00')
    await editor.getByText(/Skip dates/).click()
    await editor.getByRole('checkbox').nth(1).check()
    await page.setViewportSize({width:390,height:844})
    expect(await editor.evaluate(el=>el.scrollWidth<=el.clientWidth+1)).toBe(true)
    await editor.getByRole('button',{name:'Publish 2 sessions'}).click()
    await expect(page.getByText('2 sessions published.')).toBeVisible()
    await page.setViewportSize({width:1280,height:800})
    const headWeek=await reviewer.request.get(timetable+'?start='+future(15),{headers:authReviewer})
    expect((await headWeek.json()).lessons[0].editable).toBe(true)
    const details='/api/v1/operations/profile/details'
    for (const actor of [learner,reviewer]) {
      await actor.getByRole('link',{name:'Profile & settings'}).click()
      await actor.setViewportSize({width:390,height:844})
      await actor.getByRole('button',{name:'Edit profile'}).click()
      const profileForm=actor.getByRole('dialog')
      await profileForm.getByLabel('Preferred name').fill(actor===learner?'Lee':'Professor')
      await profileForm.getByLabel('Contact email').fill(actor===learner?'lee@example.org':'private@example.org')
      await profileForm.getByLabel('Phone').fill('+91 90000 00000')
      if(actor===reviewer){
        await profileForm.getByLabel('Office hours',{exact:true}).fill('Wednesday 2 pm')
        await profileForm.getByLabel('Office location',{exact:true}).fill('Room 8')
        await profileForm.getByRole('checkbox').check()
      }else{
        await expect(profileForm.getByLabel('Office hours',{exact:true})).toHaveCount(0)
      }
      expect(await profileForm.evaluate(el=>el.scrollWidth<=el.clientWidth+1)).toBe(true)
      await profileForm.getByRole('button',{name:'Save changes'}).click()
      await expect(actor.getByText('Profile saved.')).toBeVisible()
      await expect(actor.getByText(actor===learner?'Lee':'Professor',{exact:true})).toBeVisible()
      expect(await actor.evaluate(()=>document.documentElement.scrollWidth<=window.innerWidth)).toBe(true)
      await actor.setViewportSize({width:1280,height:800})
      await actor.getByRole('link',{name:'Overview',exact:true}).click()
    }
    const own=await (await learner.request.get(details+'?memberId='+advisor,{headers:studentHeaders})).json()
    expect(own.details).toMatchObject({revision:1,preferredName:'Lee',contactEmail:'lee@example.org'})
    expect(own.sections[0]).toMatchObject({semester:1,section:'Bachelor / Textiles / 2026 / Group A'})
    expect((await learner.request.put(details,{headers:studentHeaders,data:{...own.details,revision:0}})).status()).toBe(409)
    expect((await learner.request.put(details,{headers:studentHeaders,data:{...own.details,phone:'invalid'}})).status()).toBe(400)
    expect((await learner.request.put(details,{headers:studentHeaders,data:{...own.details,officeHours:'Friday'}})).status()).toBe(403)
    expect(sql(`select count(*) from audit_events where tenant_id='${tenant}' and changes::text like '%@example.org%'`)).toBe('0')
    const subjects='/api/v1/operations/subjects'
    const allocation={departmentId:dept,sectionId:choices[0].id,facultyId:advisor,code:'tx301',title:'Textile materials'}
    for(const [client,headers] of [[page,auth],[learner,studentHeaders]] as const) {
      expect((await client.request.post(subjects,{headers,data:allocation})).status()).toBe(403)
    }
    await reviewer.getByRole('link',{name:'Subjects',exact:true}).click()
    await reviewer.getByRole('button',{name:'Allocate subject'}).click()
    const form=reviewer.getByRole('dialog')
    await form.getByLabel('Subject code').fill(allocation.code)
    await form.getByLabel('Subject name').fill(allocation.title)
    await form.getByLabel('Section',{exact:true}).selectOption(choices[0].id)
    await form.getByLabel('Faculty',{exact:true}).selectOption(advisor)
    await form.getByRole('button',{name:'Allocate subject'}).click()
    await expect(reviewer.getByText('Subject allocated.')).toBeVisible()
    const subjectId=sql(`select id from subject_offerings where tenant_id='${tenant}'`)
    const roster=subjects+'/'+subjectId+'/roster'
    expect((await reviewer.request.post(subjects,{headers:authReviewer,data:allocation})).status()).toBe(409)
    await learner.getByRole('link',{name:'Subjects',exact:true}).click()
    await expect(learner.getByText('TX301 · Textile materials')).toBeVisible()
    await expect(learner.getByText('Office hours · Wednesday 2 pm · Room 8')).toBeVisible()
    expect(await (await learner.request.get(subjects,{headers:studentHeaders})).text()).not.toContain('private@example.org')
    const facultyProfile=await (await reviewer.request.get(details,{headers:authReviewer})).json()
    expect((await reviewer.request.put(details,{headers:authReviewer,data:{...facultyProfile.details,shareWithClasses:false}})).ok()).toBe(true)
    expect(await (await learner.request.get(subjects,{headers:studentHeaders})).text()).not.toContain('Wednesday 2 pm')
    await expect(learner.getByRole('button',{name:'Class list'})).toHaveCount(0)
    expect((await learner.request.get(roster,{headers:studentHeaders})).status()).toBe(403)
    const change=(revision:number,facultyId:string,archive=false)=>reviewer.request.post(subjects+'/'+subjectId,
      {headers:authReviewer,data:{revision,facultyId,archive}})
    expect((await change(1,alternate)).ok()).toBe(true)
    expect((await change(1,advisor)).status()).toBe(409)
    expect((await change(2,advisor)).ok()).toBe(true)
    const extra=await reviewer.request.post(subjects,{headers:authReviewer,data:{...allocation,code:'TX999'}})
    expect(extra.ok()).toBe(true)
    const archive=await reviewer.request.post(subjects+'/'+await extra.json(),{headers:authReviewer,data:{revision:1,archive:true}})
    expect(archive.ok()).toBe(true)
    expect((await (await learner.request.get(subjects,{headers:studentHeaders})).json()).subjects).toHaveLength(1)
    // The advisor has two roles in this fixture. Check the faculty-only view separately.
    sql(`update role_grants set revoked_at=now() where tenant_id='${tenant}' and membership_id='${advisor}' and role_code='HOD'`)
    for(const viewer of [learner,reviewer]){
      await viewer.getByRole('link',{name:'Timetable',exact:true}).click()
      await viewer.setViewportSize({width:390,height:844})
      await viewer.getByLabel('Jump to date').fill(future(15))
      await expect(viewer.getByText('Fabric science',{exact:true})).toBeVisible()
      expect(await viewer.evaluate(()=>document.documentElement.scrollWidth<=window.innerWidth)).toBe(true)
      await expect(viewer.getByRole('button',{name:'Cancel class'})).toHaveCount(0)
      await viewer.getByLabel('Jump to date').fill(future(22))
      await expect(viewer.getByText('No classes this week')).toBeVisible()
    }
    await reviewer.setViewportSize({width:1280,height:800})
    await page.getByRole('button',{name:'Schedule class'}).click()
    await editor.getByLabel('Allocated subject').selectOption(subjectId)
    await editor.getByLabel('Room',{exact:true}).selectOption(room)
    await editor.getByLabel('First date').fill(future(45))
    await editor.getByLabel('Start time').fill('09:00')
    await editor.getByLabel('End time').fill('10:00')
    await editor.getByRole('button',{name:'Publish 1 session',exact:true}).click()
    await expect(page.getByText('1 session published.')).toBeVisible()
    const lesson=sql(`select id from teaching_sessions where tenant_id='${tenant}' and offering_id='${subjectId}'`)
    const attendance=timetable+'/'+lesson+'/attendance'
    expect((await reviewer.request.get(attendance,{headers:authReviewer})).status()).toBe(404)
    sql(`update resource_closures set slot=tstzrange(now()-interval '1 second',now()+interval '1 hour','[)')
      where tenant_id='${tenant}' and id=(select closure_id from teaching_sessions where id='${lesson}')`)
    expect((await learner.request.get(attendance,{headers:studentHeaders})).status()).toBe(403)
    await reviewer.getByLabel('Jump to date').fill(future(0))
    await reviewer.setViewportSize({width:390,height:844})
    await reviewer.getByRole('button',{name:'Take attendance'}).click()
    await expect(form.getByText(/ST-002/)).toBeVisible()
    await form.getByRole('button',{name:'Mark all present'}).click()
    await form.getByRole('group',{name:'Learner',exact:true}).getByRole('button',{name:'Absent'}).click()
    await form.getByRole('button',{name:'Save draft'}).click()
    await expect(reviewer.getByText('Attendance draft saved.')).toBeVisible()
    const totals='/api/v1/operations/attendance'
    expect(await (await learner.request.get(totals,{headers:studentHeaders})).json()).toEqual([])
    await reviewer.getByRole('button',{name:'Resume draft'}).click()
    await form.getByRole('button',{name:'Submit attendance'}).click()
    await expect(reviewer.getByText('Attendance submitted.')).toBeVisible()
    expect(await (await learner.request.get(totals,{headers:studentHeaders})).json()).toMatchObject([{attended:0,conducted:1}])
    await reviewer.getByRole('button',{name:'View attendance'}).click()
    await form.getByRole('group',{name:'Learner',exact:true}).getByRole('button',{name:'Present'}).click()
    await form.getByRole('button',{name:'Save corrections'}).click()
    await expect(form).toHaveCount(0)
    await learner.setViewportSize({width:1280,height:800})
    await learner.getByRole('link',{name:'Overview',exact:true}).click()
    await expect(learner.getByText('1 of 1 sessions')).toBeVisible()
    await expect(learner.getByText('100%',{exact:true})).toHaveCount(2)
    await page.getByLabel('Jump to date').fill(future(15))
    await reviewer.setViewportSize({width:1280,height:800})
    await reviewer.getByRole('link',{name:'Subjects',exact:true}).click()
    await reviewer.setViewportSize({width:390,height:844})
    await reviewer.getByRole('button',{name:'Class list'}).click()
    await expect(form.getByText('Learner',{exact:true})).toBeVisible()
    await expect(reviewer.getByRole('button',{name:'Allocate subject'})).toHaveCount(0)
    expect((await reviewer.request.post(subjects,{headers:authReviewer,data:allocation})).status()).toBe(403)
    sql(`update subject_offerings set faculty_id='${alternate}' where tenant_id='${tenant}'`)
    expect((await reviewer.request.get(roster,{headers:authReviewer})).status()).toBe(403)
    const series={departmentId:dept,sectionId:choices[0].id,facultyId:advisor,resourceId:room,
      course:'Conflicting class',kind:'CLASS',firstDate:future(8),startTime:'10:30',endTime:'11:30',weeks:2,skipDates:[]}
    expect((await learner.request.post(timetable,{headers:studentHeaders,data:series})).status()).toBe(403)
    expect((await page.request.post(timetable,{headers:auth,data:series})).status()).toBe(409)
    expect(sql(`select count(*) from teaching_sessions where tenant_id='${tenant}'`)).toBe('3')
    await page.getByRole('button',{name:'Cancel class'}).click()
    await editor.getByLabel(/Cancel which/).selectOption('true')
    await editor.getByRole('button',{name:'Confirm cancellation'}).click()
    await expect(page.getByText('2 sessions cancelled.')).toBeVisible()
    expect((await page.request.post(timetable,{headers:auth,data:series})).ok()).toBe(true)
    await reviewer.context().close()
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
    sql('begin;'+['personal_profiles','faculty_availability','notifications','outbox_events','audit_events','idempotency_records','allocations','reservations','decisions','approval_tasks',
      'node_executions','workflow_instances','request_revisions','requests','workflow_versions','workflow_definitions',
      'college_imports','attendance_marks','attendance_sheets','teaching_sessions','subject_offerings','resource_closures','resource_policies','resources','academic_enrolments','section_history','academic_units','academic_departments','role_grants','memberships',
      'departments','campuses'].map(t=>`delete from ${t} where tenant_id='${tenant}';`).join('\n')+
      `delete from institutions where id='${tenant}';commit;`)
  }
})
