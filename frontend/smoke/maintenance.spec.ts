import { test, expect, type Page } from '@playwright/test'
import { randomUUID } from 'node:crypto'
import { openWorkspaceTools, signIn, sql } from './localIdentity'

test.skip(process.env.CAMPUSOS_TEST_MAINTENANCE !== '1', 'Requires local Keycloak and PostgreSQL fixtures')
test.setTimeout(240_000)

test('maintenance ticket lifecycle, reopening, technician scope, SLA, outage impact and restoration', async ({ page, browser }) => {
  process.loadEnvFile('../.env')
  const tenant = randomUUID(), admin = randomUUID(), probe = randomUUID(), westTech = randomUUID(), northTech2 = randomUUID()
  const campusNorth = randomUUID(), campusWest = randomUUID(), dept = randomUUID(), lab = randomUUID()
  const westTechUser = randomUUID(), northTech2User = randomUUID()
  sql(`begin;
    insert into institutions(id,slug,name,status) values ('${tenant}','maint-${tenant}','Maintenance test','ACTIVE');
    insert into campuses(id,tenant_id,name,iana_zone) values
      ('${campusNorth}','${tenant}','North Campus','UTC'),
      ('${campusWest}','${tenant}','West Campus','UTC');
    insert into departments(id,tenant_id,campus_id,name) values ('${dept}','${tenant}','${campusNorth}','Physics');
    insert into laboratories(id,tenant_id,department_id,name) values ('${lab}','${tenant}','${dept}','Robotics Lab');
    insert into users(id,issuer,subject) values
      ('${westTechUser}','http://127.0.0.1:18080/auth/realms/campusos-dev','maint-west-${westTechUser}'),
      ('${northTech2User}','http://127.0.0.1:18080/auth/realms/campusos-dev','maint-north2-${northTech2User}');
    insert into memberships(id,tenant_id,user_id,display_name,status) values
      ('${admin}','${tenant}','a4000000-0000-4000-8000-000000000005','Dispatcher Admin','ACTIVE'),
      ('${probe}','${tenant}','a4000000-0000-4000-8000-000000000001','Lab Technician','ACTIVE'),
      ('${westTech}','${tenant}','${westTechUser}','West Technician','ACTIVE'),
      ('${northTech2}','${tenant}','${northTech2User}','Second North Tech','ACTIVE');
    insert into role_grants(tenant_id,membership_id,role_id,role_code,valid_from)
      select '${tenant}','${admin}',id,code,now() from roles where code='INSTITUTION_ADMIN';
    insert into role_grants(tenant_id,membership_id,role_id,role_code,valid_from)
      select '${tenant}','${probe}',id,code,now() from roles where code='FACULTY';
    insert into role_grants(tenant_id,membership_id,role_id,role_code,laboratory_id,valid_from)
      select '${tenant}','${probe}',id,code,'${lab}',now() from roles where code='TECHNICIAN';
    insert into role_grants(tenant_id,membership_id,role_id,role_code,campus_id,valid_from)
      select '${tenant}','${westTech}',id,code,'${campusWest}',now() from roles where code='TECHNICIAN';
    insert into role_grants(tenant_id,membership_id,role_id,role_code,campus_id,valid_from)
      select '${tenant}','${northTech2}',id,code,'${campusNorth}',now() from roles where code='TECHNICIAN';
    commit;`)

  const api = '/api/v1/'
  async function client(p: Page) {
    const token = (await (await p.request.get(api + 'csrf')).json()).token
    const headers = { 'X-Institution-Id': tenant, 'X-CSRF-TOKEN': token }
    return {
      get: (path: string) => p.request.get(api + path, { headers }),
      post: (path: string, data: unknown) => p.request.post(api + path, { headers, data }),
    }
  }

  let techPage: Page | undefined
  try {
    await signIn(page, tenant, true)
    const dispatcher = await client(page)
    const wf = await (await dispatcher.post('workflows', { name: 'Lab review' })).json()
    expect((await dispatcher.post('workflows/' + wf + '/publish', { expectedVersion: 0 })).status()).toBe(200)
    const resource = await (await dispatcher.post('resources', {
      campusId: campusNorth, departmentId: dept, laboratoryId: lab,
      name: 'Laser Cutter', type: 'EQUIPMENT', capacity: 1,
      rules: { workflowId: wf, opensAtHour: 0, closesAtHour: 24, maxMinutes: 180, noticeMinutes: 0, horizonDays: 30 },
    })).json() as string

    techPage = await browser.newPage({ baseURL: 'http://127.0.0.1:18080' })
    await signIn(techPage, tenant, false)
    const tech = await client(techPage)

    // Create an existing confirmed booking overlapping tomorrow 10:00-11:00 UTC.
    const base = new Date(); base.setUTCDate(base.getUTCDate() + 1); base.setUTCHours(10, 0, 0, 0)
    const time = (minutes: number) => new Date(+base + minutes * 60000).toISOString()
    const submitAndApprove = async (key: string, startMin: number, endMin: number) => {
      const r = await dispatcher.post('requests', {
        definitionId: wf, purpose: key, key, booking: { resourceId: resource, start: time(startMin), end: time(endMin) },
      })
      expect(r.status(), await r.text()).toBe(201)
      const tasks = await (await tech.get('tasks')).json() as { id: string }[]
      return tech.post('tasks/' + tasks[0].id + '/decisions', { expectedVersion: 0, outcome: 'APPROVE', key })
    }
    expect((await submitAndApprove('existing-booking', 0, 60)).status()).toBe(200)

    // Technician reports broken equipment through the browser UI.
    await techPage.reload()
    await openWorkspaceTools(techPage)
    await techPage.getByRole('link',{name:'Maintenance',exact:true}).click()
    await techPage.getByRole('link',{name:'Maintenance and outages'}).click()
    const maintTech = techPage.getByRole('region', { name: 'Maintenance and outages' })
    await maintTech.getByText('Report maintenance issue', { exact: true }).click()
    await maintTech.getByLabel('Resource (optional)').selectOption(resource)
    await maintTech.getByLabel('Category').fill('EQUIPMENT')
    await maintTech.getByLabel('Description').fill('Laser alignment drifted')
    await maintTech.getByLabel('Priority').selectOption('HIGH')
    await maintTech.getByLabel('Severity').selectOption('HIGH')
    await maintTech.getByLabel('Evidence note (optional)').fill('Beam offset 3mm')
    await maintTech.getByRole('button', { name: 'Submit ticket' }).click()
    await expect(maintTech.getByText('Ticket reported: OPEN')).toBeVisible()

    // Dispatcher sees and triages the ticket in the Dispatcher board.
    await page.reload()
    await openWorkspaceTools(page)
    await page.getByRole('link',{name:'Maintenance',exact:true}).click()
    await page.getByRole('link',{name:'Maintenance and outages'}).click()
    const maintAdmin = page.getByRole('region', { name: 'Maintenance and outages' })
    await expect(maintAdmin.getByText('EQUIPMENT · Laser Cutter · OPEN')).toBeVisible()
    const ticketId = (await (await dispatcher.get('tickets')).json()).tickets
      .find((item: { ticket: { description: string } }) => item.ticket.description === 'Laser alignment drifted').ticket.id as string

    // Non-dispatcher technician cannot triage or escalate.
    expect((await tech.post('tickets/' + ticketId + '/transitions', { expectedVersion: 0, action: 'TRIAGE' })).status()).toBe(403)

    const triageForm = maintAdmin.locator('.ticket-card').filter({ hasText: 'Laser Cutter' }).getByRole('group', { name: 'Triage ticket' })
    await triageForm.getByLabel('Triage severity').selectOption('CRITICAL')
    await triageForm.getByLabel('Triage notes').fill('Urgent optical fault')
    await triageForm.getByRole('button', { name: 'Triage ticket' }).click()
    const adminCard = maintAdmin.locator('.ticket-card').filter({ hasText: 'Laser Cutter' })
    await expect(adminCard.getByText('EQUIPMENT · Laser Cutter · TRIAGED')).toBeVisible()
    await expect(adminCard.getByText(/SLA: ON_TRACK/)).toBeVisible()

    // Assigning a technician from the wrong campus must fail (422).
    expect((await dispatcher.post('tickets/' + ticketId + '/transitions', {
      expectedVersion: 1, action: 'ASSIGN', assigneeId: westTech,
    })).status()).toBe(422)

    // Assign eligible lab technician via UI.
    const assignForm = adminCard.getByRole('group', { name: 'Assign technician' })
    await assignForm.getByLabel('Eligible technician').selectOption(probe)
    await assignForm.getByRole('button', { name: 'Assign technician' }).click()
    await expect(adminCard.getByText('EQUIPMENT · Laser Cutter · ASSIGNED')).toBeVisible()

    // A second ticket assigned to northTech2 cannot be started or resolved by probe (403).
    const secondTicket = await (await dispatcher.post('tickets', {
      campusId: campusNorth, location: 'Hallway 1', category: 'ELECTRICAL', description: 'Breaker tripped',
    })).json() as { id: string }
    await dispatcher.post('tickets/' + secondTicket.id + '/transitions', { expectedVersion: 0, action: 'TRIAGE' })
    await dispatcher.post('tickets/' + secondTicket.id + '/transitions', {
      expectedVersion: 1, action: 'ASSIGN', assigneeId: northTech2,
    })
    expect((await tech.post('tickets/' + secondTicket.id + '/transitions', { expectedVersion: 2, action: 'START' })).status()).toBe(403)

    // Non-assigned dispatcher cannot start work on probe's ticket (403).
    expect((await dispatcher.post('tickets/' + ticketId + '/transitions', { expectedVersion: 2, action: 'START' })).status()).toBe(403)

    // Assigned technician starts work via Technician queue.
    const techCard = maintTech.locator('details').filter({ hasText: 'Technician queue' }).locator('.ticket-card').filter({ hasText: 'Laser Cutter' })
    await techPage.getByRole('button', { name: 'Refresh maintenance' }).click()
    await expect(techCard.getByText('EQUIPMENT · Laser Cutter · ASSIGNED')).toBeVisible()
    await techCard.getByRole('button', { name: 'Start work' }).click()
    await expect(techCard.getByText('EQUIPMENT · Laser Cutter · IN_PROGRESS')).toBeVisible()

    // Dispatcher activates an ongoing outage on the ticket.
    await maintAdmin.getByRole('button', { name: 'Refresh maintenance' }).click()
    const outageForm = adminCard.getByRole('group', { name: 'Activate resource outage' })
    await outageForm.getByLabel('Outage reason').fill('Safety interlock repair')
    await outageForm.getByRole('button', { name: 'Activate outage' }).click()
    await expect(maintAdmin.getByText('Resource outage activated.')).toBeVisible()
    await expect(adminCard.getByText(/ACTIVE OUTAGE · Safety interlock repair/)).toBeVisible()

    // Existing booking is flagged as affected, and a new overlapping booking fails with 409.
    const bookingsWhileClosed = await (await dispatcher.get('reservations')).json() as { affected: boolean; state: string }[]
    expect(bookingsWhileClosed.some(b => b.state === 'CONFIRMED' && b.affected)).toBe(true)
    expect((await submitAndApprove('blocked-during-outage', 120, 180)).status()).toBe(409)

    // Technician resolves the ticket via UI.
    await techPage.getByRole('button', { name: 'Refresh maintenance' }).click()
    const resolveForm = techCard.getByRole('group', { name: 'Complete repair' })
    await resolveForm.getByLabel('Resolution notes').fill('Recalibrated optical mount')
    await resolveForm.getByRole('button', { name: 'Resolve ticket' }).click()
    await expect(techCard.getByText('EQUIPMENT · Laser Cutter · RESOLVED')).toBeVisible()

    // Closing while outage is still active is rejected with 409.
    await maintAdmin.getByRole('button', { name: 'Refresh maintenance' }).click()
    const resolvedTicket = await (await dispatcher.get('tickets/' + ticketId)).json() as { ticket: { version: number } }
    expect((await dispatcher.post('tickets/' + ticketId + '/transitions', {
      expectedVersion: resolvedTicket.ticket.version, action: 'CLOSE',
    })).status()).toBe(409)

    // Dispatcher reopens the resolved ticket via UI; history remains intact.
    const reopenForm = adminCard.getByRole('group', { name: 'Reopen ticket' })
    await reopenForm.getByLabel('Reopen reason').fill('Drift returned after thermal test')
    await reopenForm.getByRole('button', { name: 'Reopen ticket' }).click()
    await expect(adminCard.getByText('EQUIPMENT · Laser Cutter · REOPENED')).toBeVisible()
    await expect(adminCard.getByText(/Recalibrated optical mount/)).toBeVisible()

    // Re-triage, re-assign, start, and resolve again.
    await adminCard.getByRole('group', { name: 'Triage ticket' }).getByRole('button', { name: 'Triage ticket' }).click()
    await expect(adminCard.getByText('EQUIPMENT · Laser Cutter · TRIAGED')).toBeVisible()
    await adminCard.getByRole('group', { name: 'Assign technician' }).getByLabel('Eligible technician').selectOption(probe)
    await adminCard.getByRole('group', { name: 'Assign technician' }).getByRole('button', { name: 'Assign technician' }).click()
    await expect(adminCard.getByText('EQUIPMENT · Laser Cutter · ASSIGNED')).toBeVisible()

    await techPage.getByRole('button', { name: 'Refresh maintenance' }).click()
    await techCard.getByRole('button', { name: 'Start work' }).click()
    await expect(techCard.getByText('EQUIPMENT · Laser Cutter · IN_PROGRESS')).toBeVisible()
    await techCard.getByRole('group', { name: 'Complete repair' }).getByLabel('Resolution notes').fill('Replaced optical mount')
    await techCard.getByRole('group', { name: 'Complete repair' }).getByRole('button', { name: 'Resolve ticket' }).click()
    await expect(techCard.getByText('EQUIPMENT · Laser Cutter · RESOLVED')).toBeVisible()

    // Dispatcher restores availability and closes the ticket.
    await maintAdmin.getByRole('button', { name: 'Refresh maintenance' }).click()
    await adminCard.getByRole('button', { name: 'Restore availability' }).click()
    await expect(maintAdmin.getByText('Availability restored.')).toBeVisible()
    await adminCard.getByRole('group', { name: 'Verify and close' }).getByRole('button', { name: 'Close ticket' }).click()
    await expect(adminCard.getByText('EQUIPMENT · Laser Cutter · CLOSED')).toBeVisible()

    // Existing future booking is no longer affected, and a new booking succeeds!
    const bookingsAfterRestore = await (await dispatcher.get('reservations')).json() as { affected: boolean; state: string }[]
    expect(bookingsAfterRestore.every(b => !b.affected)).toBe(true)
    expect((await submitAndApprove('booking-after-restore', 240, 300)).status()).toBe(200)

    // Verify SLA breach visibility on the overdue second ticket.
    sql(`update maintenance_tickets set due_at=now()-interval '1 hour' where tenant_id='${tenant}' and id='${secondTicket.id}';`)
    await maintAdmin.getByRole('button', { name: 'Refresh maintenance' }).click()
    await expect(maintAdmin.getByText(/SLA breached: 1/)).toBeVisible()
  } finally {
    await techPage?.close()
    const tables = ['audit_events', 'outbox_events', 'custody_events', 'allocations', 'reservations',
      'resource_closures', 'ticket_events', 'maintenance_tickets', 'resource_policies', 'resources',
      'idempotency_records', 'decisions', 'approval_tasks', 'node_executions', 'workflow_instances',
      'request_revisions', 'requests', 'workflow_versions', 'workflow_definitions', 'role_grants',
      'memberships', 'laboratories', 'departments', 'campuses']
    sql('begin;' + tables.map(t => `delete from ${t} where tenant_id='${tenant}';`).join('\n') +
      `delete from institutions where id='${tenant}'; delete from users where id in ('${westTechUser}','${northTech2User}'); commit;`)
  }
})
