import { expect, test, type Browser, type Page } from '@playwright/test'
import { randomUUID } from 'node:crypto'
import { signInAs } from './localIdentity'
import type { Profile, Resource, Task, Template } from '../src/operations'

test.skip(process.env.CAMPUSOS_TEST_DEPARTMENT !== '1', 'Requires the local Alder department fixtures')
test.setTimeout(150_000)

const tenant = 'a4000000-0000-4000-8000-000000000011'
const operations = '/api/v1/operations'

async function signIn(browser: Browser, baseURL: string, username: string, role: string) {
  const page = await browser.newPage({baseURL})
  const key = 'CAMPUSOS_DEMO_' + username.toUpperCase().replaceAll('-', '_') + '_PASSWORD'
  const otp = username === 'campus-admin' ? process.env.CAMPUSOS_DEMO_CAMPUS_ADMIN_OTP : undefined
  await signInAs(page, tenant, username, process.env[key]!, otp)
  const csrf = (await (await page.request.get('/api/v1/csrf')).json()).token
  const headers = {'X-Institution-Id':tenant, 'X-CSRF-TOKEN':csrf}
  async function get<T>(path: string): Promise<T> {
    const response = await page.request.get(operations + path, {headers})
    expect(response.status()).toBe(200)
    return response.json()
  }
  const profile = await get<Profile>('/profile')
  expect(profile.roles).toEqual([role])
  const shortcut:Record<string,string> = {
    STUDENT:'Find a resource', FACULTY:'Book a room or lab', HOD:'Review requests', CLUB_ORGANIZER:'Request an event venue',
    TECHNICIAN:'My assigned repairs', FACILITIES_DISPATCHER:'Triage and assign', RESOURCE_MANAGER:'Manage inventory',
    CAMPUS_ADMIN:'Academic setup', AUDITOR:'Inspect events',
  }
  const actions=page.getByRole('region',{name:'Quick actions'})
  await expect(actions.getByRole('link',{name:new RegExp(shortcut[role])})).toBeVisible()
  if (process.env.CAMPUSOS_LAYOUT_CHECK && username==='faculty-01') await page.screenshot({path:'../.local/approval-check/faculty.png'})
  const post = (path: string, data: unknown) => page.request.post(operations + path, {
    headers:{...headers, 'Idempotency-Key':randomUUID()}, data,
  })
  return {page, get, post, profile}
}

test('Alder staff have scoped permissions and separate administrative access', async ({browser,baseURL}) => {
  process.loadEnvFile('../.env')
  const accounts = [
    ['club-organizer', 'CLUB_ORGANIZER'], ['resource-manager', 'RESOURCE_MANAGER'],
    ['dispatcher-01', 'FACILITIES_DISPATCHER'], ['technician-01', 'TECHNICIAN'],
    ['auditor-01', 'AUDITOR'], ['campus-admin', 'CAMPUS_ADMIN'],
  ]
  for (const [username,role] of accounts) {
    const {page,profile,get,post} = await signIn(browser,baseURL!,username,role)
    try {
      expect(profile.views.includes('administration')).toBe(role === 'CAMPUS_ADMIN')
      expect(profile.views.includes('audit')).toBe(['CAMPUS_ADMIN','AUDITOR'].includes(role))
      const headers = {'X-Institution-Id':tenant}
      const directory = await page.request.get('/api/v1/admin',{headers})
      expect(directory.status()).toBe(role === 'CAMPUS_ADMIN' ? 200 : 403)
      const audit = await page.request.get(operations+'/audit',{headers})
      expect(audit.status()).toBe(['CAMPUS_ADMIN','AUDITOR'].includes(role) ? 200 : 403)
      if(role==='AUDITOR'){
        await page.getByRole('link',{name:/Inspect events/}).click()
        await expect(page.getByLabel('Filter by actor')).toBeVisible()
      }
      if(role==='CAMPUS_ADMIN'){
        await page.getByRole('link',{name:/Academic setup/}).click()
        await expect(page.getByLabel('Academic department')).toBeVisible()
        await expect(page.getByLabel('Department code')).toHaveCount(0)
      }
      if(role==='CLUB_ORGANIZER'){
        await page.getByRole('link',{name:/Request an event venue/}).click()
        await page.getByLabel('Resource Optional').selectOption({label:'Alder Auditorium · Alder North'})
        await expect(page.getByRole('dialog')).toContainText('Campus review')
      }
      if (role === 'RESOURCE_MANAGER') {
        await page.getByRole('link',{name:/Manage inventory/}).click()
        await expect(page.getByLabel('Resource scope')).toHaveValue('mine')
        await expect(page.getByRole('button',{name:'Add resource'})).toHaveCount(0)
        await expect(page.getByText('Robotics Lab',{exact:true})).toBeVisible()
        await expect(page.getByText('Electronics Lab',{exact:true})).toHaveCount(0)
        const resources = await get<Resource[]>('/resources')
        expect(resources.find(item=>item.name==='Robotics Lab')?.editable).toBe(true)
        const electronics = resources.find(item=>item.name==='Electronics Lab')!
        expect(electronics.editable).toBe(false)
        const {name,type,campusId,capacity,status,version} = electronics
        const outside = await post('/resources/'+electronics.id,{name,type,campusId,capacity,status,version})
        expect(outside.status()).toBe(403)
      }
    } finally {
      await page.context().close()
    }
  }
})

function localTime(instant: Date) {
  return new Date(instant.getTime() - instant.getTimezoneOffset()*60000).toISOString().slice(0,16)
}

async function approve(page: Page, title: string, stage: string, expected: string) {
  await page.getByRole('link',{name:'Approval inbox',exact:true}).click()
  await page.getByRole('button',{name:new RegExp(title)}).click()
  await expect(page.getByRole('dialog')).toContainText(stage)
  await page.getByRole('button',{name:'Record decision'}).click()
  await expect(page.getByRole('status').getByText(expected,{exact:true})).toBeVisible()
}

test('CSE lab requires faculty then HOD approval and keeps student requests private', async ({browser,baseURL}) => {
  process.loadEnvFile('../.env')
  const student = await signIn(browser,baseURL!,'student-01','STUDENT')
  const other = await signIn(browser,baseURL!,'student-02','STUDENT')
  const faculty = await signIn(browser,baseURL!,'faculty-01','FACULTY')
  const hod = await signIn(browser,baseURL!,'hod-cse','HOD')
  const {page} = student
  const title = 'CSE practical ' + randomUUID()
  const lab = (await student.get<Resource[]>('/resources')).find(item=>item.name==='Robotics Lab')!
  const templates = await student.get<Template[]>('/templates')
  const required = templates.find(item=>item.id===lab.workspaceWorkflowId)!
  expect(required.name).toBe('CSE lab booking')
  expect(required.departmentId).toBe(lab.departmentId)
  const start = new Date(Math.ceil(Date.now()/60000)*60000 + 7*86400000)
  const end = new Date(start.getTime()+3600000)
  const bypass = await student.post('/requests', {
    workflowId:templates.find(t=>t.name==='Campus request')!.id, resourceId:lab.id,
    title, purpose:'Check required review', startAt:start.toISOString(), endAt:end.toISOString(),
  })
  expect(bypass.status()).toBe(400)
  expect((await bypass.json()).detail).toContain('required by this resource')
  await page.getByRole('button',{name:'New request'}).click()
  await page.getByLabel('Request title').fill(title)
  await page.getByLabel('Resource Optional').selectOption(lab.id)
  const workflow = page.getByLabel('Approval workflow')
  await expect(workflow).toBeDisabled()
  await expect(workflow).toHaveValue(required.id)
  await page.getByLabel('Starts',{exact:true}).fill(localTime(start))
  await page.getByLabel('Ends',{exact:true}).fill(localTime(end))
  await page.getByLabel('Purpose',{exact:true}).fill('Department approval demonstration')
  await page.getByRole('button',{name:'Submit for review'}).click()
  const detail = page.getByRole('dialog',{name:title})
  await expect(detail).toContainText('In review')
  const task = (await faculty.get<Task[]>('/approvals')).find(t=>t.title===title)!
  expect(task.stage).toBe('Faculty review')
  expect((await hod.get<Task[]>('/approvals')).some(t=>t.title===title)).toBe(false)
  const decision = {version:task.version, outcome:'APPROVE'}
  expect((await hod.post('/approvals/'+task.id,decision)).status()).toBe(404)
  expect((await student.post('/approvals/'+task.id,decision)).status()).toBe(404)
  const foreign = await other.page.request.get(operations+'/requests/'+task.requestId, {headers:{'X-Institution-Id':tenant}})
  expect(foreign.status()).toBe(404)
  await approve(faculty.page,title,'Faculty review','In review')
  await page.reload()
  await expect(detail).toContainText('In review')
  await approve(hod.page,title,'HOD review','Confirmed')
  await page.reload()
  await expect(detail).toContainText('Confirmed')
  await expect(detail).toContainText('Meera Shah')
  await expect(detail).toContainText('Ravi Iyer')
  await page.getByRole('button',{name:'Cancel request'}).click()
  await page.getByRole('button',{name:'Confirm cancellation'}).click()
  await expect(detail).toContainText('Cancelled')
})

test('Faculty book CSE rooms and labs directly through HOD without self-review', async ({browser,baseURL}) => {
  process.loadEnvFile('../.env')
  const faculty = await signIn(browser,baseURL!,'faculty-01','FACULTY')
  const hod = await signIn(browser,baseURL!,'hod-cse','HOD')
  const student = await signIn(browser,baseURL!,'student-01','STUDENT')
  const resources = await faculty.get<Resource[]>('/resources')
  const templates = await faculty.get<Template[]>('/templates')
  const direct = templates.find(t=>t.name==='CSE faculty booking')!
  const {page} = faculty
  for (const name of ['CSE Exam Room 101','Computer Lab']) {
    const room = resources.find(r=>r.name===name)!
    expect(room.workspaceWorkflowId).toBe(direct.id)
    const start = new Date(Math.ceil(Date.now()/60000)*60000 + 8*86400000)
    const end = new Date(start.getTime()+3600000)
    const title = 'Midterm ' + randomUUID()
    const purpose = 'Database systems test for section A'
    const body = {title,purpose,workflowId:direct.id,resourceId:room.id,startAt:start.toISOString(),endAt:end.toISOString()}
    expect((await student.post('/requests',body)).status()).toBe(400)
    expect((await student.post('/requests',{title,purpose,workflowId:direct.id})).status()).toBe(400)
    await page.getByRole('button',{name:'New request'}).click()
    await page.getByLabel('Request title').fill(title)
    await page.getByLabel('Resource Optional').selectOption(room.id)
    const kind=name==='Computer Lab'?'PRACTICAL':'EXAM'
    const booking={kind,course:'CS301',attendees:25}
    expect((await faculty.post('/requests',{...body,booking:{...booking,attendees:room.capacity+1}})).status()).toBe(400)
    expect((await faculty.post('/requests',{...body,booking:{...booking,sectionId:randomUUID()}})).status()).toBe(403)
    await page.getByLabel('Booking type').selectOption(kind)
    await page.getByLabel('Course',{exact:true}).fill(booking.course)
    await page.getByLabel('Expected attendance').fill(String(room.capacity+1))
    await expect(page.getByText('Expected attendance exceeds capacity.')).toBeVisible()
    await expect(page.getByRole('button',{name:'Submit for review'})).toBeDisabled()
    await page.getByLabel('Expected attendance').fill('25')
    await expect(page.getByLabel('Approval workflow')).toHaveValue(direct.id)
    await expect(page.getByLabel('Approval workflow')).toBeDisabled()
    await page.getByLabel('Starts',{exact:true}).fill(localTime(start))
    await page.getByLabel('Ends',{exact:true}).fill(localTime(end))
    await page.getByLabel('Purpose',{exact:true}).fill(purpose)
    await page.getByRole('button',{name:'Submit for review'}).click()
    const detail = page.getByRole('dialog',{name:title})
    await expect(detail).toContainText('In review')
    const task = (await hod.get<Task[]>('/approvals')).find(t=>t.title===title)!
    await expect(detail).toContainText('CS301')
    expect(task).toMatchObject({stage:'HOD review',resourceName:name,requesterName:'Meera Shah',
      course:'CS301',bookingKind:kind,attendees:25,capacity:room.capacity})
    expect(Date.parse(task.startAt!)).toBe(+start)
    expect(Date.parse(task.endAt!)).toBe(+end)
    expect((await faculty.post('/approvals/'+task.id,{version:task.version,outcome:'APPROVE'})).status()).toBe(404)
    await hod.page.reload()
    await approve(hod.page,title,'HOD review','Confirmed')
    await page.reload()
    await expect(detail).toContainText('Confirmed')
    if(name==='Computer Lab'){
      const other=student.page
      await other.getByRole('button',{name:'New request'}).click()
      await other.getByLabel('Resource Optional').selectOption(room.id)
      await other.getByLabel('Starts',{exact:true}).fill(localTime(start))
      await other.getByLabel('Ends',{exact:true}).fill(localTime(end))
      await expect(other.getByText(/overlaps a confirmed booking/)).toBeVisible()
      await expect(other.getByRole('button',{name:'Submit for review'})).toBeDisabled()
      await other.getByRole('dialog').getByRole('button',{name:/Robotics Lab/}).click()
      await expect(other.getByLabel('Resource Optional')).toHaveValue(resources.find(r=>r.name==='Robotics Lab')!.id)
      await expect(other.getByLabel('Starts',{exact:true})).toHaveValue(localTime(start))
      await expect(other.getByRole('button',{name:'Submit for review'})).toBeEnabled()
    }
    await page.getByRole('button',{name:'Cancel request'}).click()
    await page.getByRole('button',{name:'Confirm cancellation'}).click()
    await expect(detail).toContainText('Cancelled')
    await page.keyboard.press('Escape')
  }
})

test('HOD and club bookings reach campus admin, whose own requests escalate', async ({browser,baseURL}) => {
  process.loadEnvFile('../.env')
  const admin = await signIn(browser,baseURL!,'campus-admin','CAMPUS_ADMIN')
  const templates = await admin.get<Template[]>('/templates')
  const campus = templates.find(t=>t.name==='Campus facility booking')!
  const rooms = await admin.get<Resource[]>('/resources')
  expect(rooms.find(r=>r.name==='Computer Lab')?.workspaceWorkflowId).toBe(templates.find(t=>t.name==='Campus request')!.id)
  for (const [username,role,name] of [['hod-cse','HOD','Computer Lab'],['club-organizer','CLUB_ORGANIZER','Alder Auditorium']]) {
    const user = await signIn(browser,baseURL!,username,role)
    const room = (await user.get<Resource[]>('/resources')).find(r=>r.name===name)!
    expect(room.workspaceWorkflowId).toBe(campus.id)
    const title = 'Workshop ' + randomUUID()
    const sent = await user.post('/requests',{title,purpose:'Campus workshop',workflowId:campus.id,resourceId:room.id,
      startAt:new Date(Date.now()+86400000).toISOString(),endAt:new Date(Date.now()+90000000).toISOString()})
    expect(sent.ok()).toBe(true)
    const task = (await admin.get<Task[]>('/approvals')).find(t=>t.title===title)!
    expect(task.stage).toBe('Campus review')
    const rejected = await admin.post('/approvals/'+task.id,{version:task.version,outcome:'REJECT',reason:'Select another date'})
    expect(rejected.ok()).toBe(true)
  }
})

test('Student reports, dispatcher assigns, technician resolves and dispatcher closes', async ({browser,baseURL})=>{
  process.loadEnvFile('../.env')
  const student=await signIn(browser,baseURL!,'student-02','STUDENT')
  const title='Projector '+randomUUID().slice(0,8)
  await student.page.getByRole('link',{name:/Report an issue/}).click()
  await student.page.getByLabel('Issue title').fill(title)
  await student.page.getByLabel('Campus',{exact:true}).selectOption({label:'Alder North'})
  await student.page.getByLabel('Location',{exact:true}).fill('North foyer')
  await student.page.getByLabel('Description',{exact:true}).fill('No picture')
  await student.page.getByRole('button',{name:'Report issue'}).click()
  await expect(student.page.getByRole('dialog')).toContainText(title)
  const {page}=await signIn(browser,baseURL!,'dispatcher-01','FACILITIES_DISPATCHER')
  await page.getByRole('link',{name:/Triage and assign/}).click()
  await expect(page.getByLabel('Ticket queue')).toHaveValue('dispatch')
  await page.getByRole('button',{name:new RegExp(title)}).click()
  const dialog=page.getByRole('dialog')
  await dialog.getByLabel('Change status').selectOption('TRIAGED')
  await dialog.getByLabel('SLA deadline').fill(localTime(new Date(Date.now()+86400000)))
  await dialog.getByRole('button',{name:'Apply change'}).click()
  await expect(dialog.getByText('Triaged',{exact:true}).first()).toBeVisible()
  await dialog.getByLabel('Change status').selectOption('ASSIGNED')
  await dialog.getByRole('combobox',{name:'Technician',exact:true}).selectOption({label:'Ishan Patel'})
  await dialog.getByRole('button',{name:'Apply change'}).click()
  await expect(dialog.getByText('Assigned',{exact:true}).first()).toBeVisible()
  const tech=(await signIn(browser,baseURL!,'technician-01','TECHNICIAN')).page
  await tech.getByRole('link',{name:/My assigned repairs/}).click()
  await expect(tech.getByLabel('Ticket queue')).toHaveValue('assigned')
  await tech.getByRole('button',{name:new RegExp(title)}).click()
  await tech.getByRole('button',{name:'Start repair'}).click()
  await expect(tech.getByRole('button',{name:'Mark resolved'})).toBeVisible()
  await tech.getByLabel('Notes').fill('Replaced cable and verified picture')
  await tech.getByRole('button',{name:'Mark resolved'}).click()
  await expect(tech.getByText('Resolved',{exact:true}).first()).toBeVisible()
  await page.reload()
  await dialog.getByLabel('Change status').selectOption('CLOSED')
  await dialog.getByRole('button',{name:'Apply change'}).click()
  await expect(dialog.getByText('Closed',{exact:true}).first()).toBeVisible()
})
