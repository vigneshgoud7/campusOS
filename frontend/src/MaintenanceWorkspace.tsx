import { useCallback, useEffect, useState, type FormEvent } from 'react'
import type { components } from './api/schema'

type Model = components['schemas']
type Board = Model['Board']
type TicketItem = Model['TicketItem']
type Campus = Model['Campus']

const text = (data: FormData, key: string) => String(data.get(key) ?? '').trim()
const optionalInstant = (data: FormData, key: string) => {
  const raw = text(data, key)
  if (!raw) return undefined
  if (!/T.*(Z|[+-]\d\d:\d\d)$/i.test(raw)) throw new Error('Include a UTC offset or Z in each date and time.')
  return new Date(raw).toISOString()
}

export default function MaintenanceWorkspace({ tenant, csrf, campuses }: { tenant: string; csrf: string; campuses: Campus[] }) {
  const [board, setBoard] = useState<Board>()
  const [resources, setResources] = useState<Model['Resource'][]>([])
  const [selectedResource, setSelectedResource] = useState('')
  const [filter, setFilter] = useState('ALL')
  const [message, setMessage] = useState('')
  const [busy, setBusy] = useState(false)

  const call = useCallback(async <T,>(path: string, body?: unknown): Promise<T> => {
    const response = await fetch('/api/v1/' + path, {
      method: body === undefined ? 'GET' : 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Institution-Id': tenant, 'X-CSRF-TOKEN': csrf },
      body: JSON.stringify(body),
    })
    const payload = JSON.parse((await response.text()) || 'null')
    if (!response.ok) throw new Error(payload?.detail ?? 'Maintenance request failed (' + response.status + ').')
    return payload
  }, [tenant, csrf])

  const refresh = useCallback(async () => {
    const [b, res] = await Promise.all([call<Board>('tickets'), call<Model['Resource'][]>('resources')])
    setBoard(b)
    setResources(res)
  }, [call])

  useEffect(() => {
    refresh().catch(e => setMessage(e instanceof Error ? e.message : 'Could not load maintenance tickets.'))
  }, [refresh])

  async function run(action: () => Promise<string>) {
    setBusy(true); setMessage('')
    try { setMessage(await action()); await refresh() }
    catch (e) { setMessage(e instanceof Error ? e.message : 'Request failed.') }
    finally { setBusy(false) }
  }

  const form = (action: (d: FormData) => Promise<string>, reset = false) => async (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault()
    const el = e.currentTarget
    const data = new FormData(el)
    await run(async () => { const msg = await action(data); if (reset) el.reset(); return msg })
  }

  const items = board?.tickets ?? []
  const dispatchItems = items.filter(i => i.canDispatch || i.canManageOutage)
  const techItems = items.filter(i => i.ticket?.assigned)
  const ownedItems = items.filter(i => i.ticket?.owned)
  const filteredDispatch = dispatchItems.filter(i => {
    const s = i.ticket?.state
    if (filter === 'ALL') return true
    if (filter === 'ACTIVE') return !['RESOLVED', 'CLOSED', 'CANCELLED'].includes(s ?? '')
    if (filter === 'BREACHED') return i.ticket?.slaStatus === 'BREACHED'
    return s === filter
  })

  const openCount = dispatchItems.filter(i => ['OPEN', 'TRIAGED', 'REOPENED'].includes(i.ticket?.state ?? '')).length
  const progressCount = dispatchItems.filter(i => ['ASSIGNED', 'IN_PROGRESS'].includes(i.ticket?.state ?? '')).length
  const breachedCount = dispatchItems.filter(i => i.ticket?.slaStatus === 'BREACHED').length
  const activeOutages = dispatchItems.reduce((n, i) => n + (i.ticket?.closures?.filter(c => c.active).length ?? 0), 0)
  const fmt = (iso?: string, zone?: string) => iso ? new Date(iso).toLocaleString(undefined, zone ? { timeZone: zone } : undefined) : ''

  const renderEvents = (t: NonNullable<TicketItem['ticket']>) => (
    <ol>{t.events?.map(e => (
      <li key={e.id}>
        {fmt(e.occurredAt, t.zone)} · {e.fromState ? `${e.fromState} → ${e.toState}` : e.toState} · {e.actorName}
        {e.notes ? ` — ${e.notes}` : ''}
      </li>
    ))}</ol>
  )

  return <section className="admin" aria-labelledby="maintenance-heading">
    <h2 id="maintenance-heading">Maintenance and outages</h2>
    {message && <p role="status">{message}</p>}

    <details><summary>Report maintenance issue</summary>
      <form onSubmit={form(async d => {
        const res = await call<Model['TicketView']>('tickets', {
          resourceId: selectedResource || null,
          campusId: selectedResource ? null : text(d, 'campus'),
          location: selectedResource ? null : text(d, 'location'),
          category: text(d, 'category'),
          description: text(d, 'description'),
          priority: text(d, 'priority'),
          severity: text(d, 'severity'),
          evidence: text(d, 'evidence') || null,
        })
        setSelectedResource('')
        return 'Ticket reported: ' + res.state
      }, true)}>
        <fieldset disabled={busy}><legend>New maintenance ticket</legend>
          <div className="field">
            <label htmlFor="maint-resource">Resource (optional)</label>
            <select id="maint-resource" value={selectedResource} onChange={e => setSelectedResource(e.target.value)}>
              <option value="">Location only (no specific resource)</option>
              {resources.map(r => <option key={r.id} value={r.id}>{r.name} ({r.campus})</option>)}
            </select>
          </div>
          {!selectedResource && <>
            <div className="field">
              <label htmlFor="maint-campus">Ticket campus</label>
              <select id="maint-campus" name="campus" required defaultValue={campuses[0]?.id ?? ''}>
                <option value="">Choose a campus</option>
                {campuses.map(c => <option key={c.id} value={c.id}>{c.name}</option>)}
              </select>
            </div>
            <label>Location<input name="location" required maxLength={160} placeholder="Building A, Room 204" /></label>
          </>}
          <label>Category<input name="category" required maxLength={80} placeholder="EQUIPMENT" /></label>
          <label>Description<textarea name="description" required maxLength={2000} /></label>
          <div className="field">
            <label htmlFor="maint-priority">Priority</label>
            <select id="maint-priority" name="priority" defaultValue="NORMAL">
              {['LOW', 'NORMAL', 'HIGH', 'URGENT'].map(p => <option key={p} value={p}>{p}</option>)}
            </select>
          </div>
          <div className="field">
            <label htmlFor="maint-severity">Severity</label>
            <select id="maint-severity" name="severity" defaultValue="MODERATE">
              {['LOW', 'MODERATE', 'HIGH', 'CRITICAL'].map(s => <option key={s} value={s}>{s}</option>)}
            </select>
          </div>
          <label>Evidence note (optional)<input name="evidence" maxLength={500} /></label>
          <button>Submit ticket</button>
        </fieldset>
      </form>
    </details>

    {(board?.dispatcher || dispatchItems.length > 0) && <details open={Boolean(board?.dispatcher)}>
      <summary>Dispatcher board ({dispatchItems.length})</summary>
      <p>Open/Reopened: {openCount} · Assigned/In progress: {progressCount} · SLA breached: {breachedCount} · Active outages: {activeOutages}</p>
      <div className="field">
        <label htmlFor="maint-filter">Filter tickets</label>
        <select id="maint-filter" value={filter} onChange={e => setFilter(e.target.value)}>
          {['ALL', 'ACTIVE', 'BREACHED', 'OPEN', 'TRIAGED', 'ASSIGNED', 'IN_PROGRESS', 'RESOLVED', 'REOPENED', 'CLOSED', 'CANCELLED']
            .map(f => <option key={f} value={f}>{f}</option>)}
        </select>
      </div>
      {filteredDispatch.length === 0 && <p>No tickets match this filter.</p>}
      {filteredDispatch.map(item => {
        const t = item.ticket!
        const activeClosures = t.closures?.filter(c => c.active) ?? []
        return <article key={t.id + '-' + t.version} className="ticket-card">
          <h3>{t.category} · {t.resourceName ?? t.location} · {t.state}</h3>
          <p>
            Campus: {t.campusName} · Priority: {t.priority} · Severity: {t.severity} · SLA: {t.slaStatus}
            {t.dueAt ? ` (due ${fmt(t.dueAt, t.zone)})` : ''}
            {t.escalatedAt ? ' · ESCALATED' : ''}
          </p>
          <p>{t.description}</p>
          <p><small>Reporter: {t.reporterName} · Assignee: {t.assigneeName ?? 'Unassigned'} · v{t.version}</small></p>
          {t.resolutionNotes && <p><strong>Resolution:</strong> {t.resolutionNotes}</p>}
          {t.closures && t.closures.length > 0 && <ul>{t.closures.map(c => (
            <li key={c.id}>
              {c.active ? 'ACTIVE OUTAGE' : 'Restored outage'} · {c.reason} · {fmt(c.start, t.zone)}
              {c.end ? ` – ${fmt(c.end, t.zone)}` : ' (ongoing)'}
              {c.active && item.canManageOutage && (
                <button type="button" className="secondary" disabled={busy} onClick={() => void run(async () => {
                  await call('tickets/' + t.id + '/restore', { expectedVersion: t.version, notes: 'Availability restored' })
                  return 'Availability restored.'
                })}>Restore availability</button>
              )}
            </li>
          ))}</ul>}
          {renderEvents(t)}

          {item.canDispatch && ['OPEN', 'REOPENED'].includes(t.state ?? '') && (
            <form onSubmit={form(async d => {
              await call('tickets/' + t.id + '/transitions', {
                expectedVersion: t.version, action: 'TRIAGE',
                priority: text(d, 'priority'), severity: text(d, 'severity'),
                dueAt: optionalInstant(d, 'dueAt') ?? null, notes: text(d, 'notes') || null,
              })
              return 'Ticket triaged.'
            })}>
              <fieldset disabled={busy}><legend>Triage ticket</legend>
                <div className="field">
                  <label htmlFor={'triage-p-' + t.id}>Triage priority</label>
                  <select id={'triage-p-' + t.id} name="priority" defaultValue={t.priority}>
                    {['LOW', 'NORMAL', 'HIGH', 'URGENT'].map(p => <option key={p} value={p}>{p}</option>)}
                  </select>
                </div>
                <div className="field">
                  <label htmlFor={'triage-s-' + t.id}>Triage severity</label>
                  <select id={'triage-s-' + t.id} name="severity" defaultValue={t.severity}>
                    {['LOW', 'MODERATE', 'HIGH', 'CRITICAL'].map(s => <option key={s} value={s}>{s}</option>)}
                  </select>
                </div>
                <label>SLA deadline with UTC offset (optional)<input name="dueAt" placeholder="2027-01-12T18:00+05:30" /></label>
                <label>Triage notes<input name="notes" maxLength={500} /></label>
                <button>Triage ticket</button>
              </fieldset>
            </form>
          )}

          {item.canDispatch && ['TRIAGED', 'ASSIGNED', 'IN_PROGRESS'].includes(t.state ?? '') && (
            <form onSubmit={form(async d => {
              await call('tickets/' + t.id + '/transitions', {
                expectedVersion: t.version, action: 'ASSIGN',
                assigneeId: text(d, 'assigneeId'), notes: text(d, 'notes') || null,
              })
              return 'Technician assigned.'
            })}>
              <fieldset disabled={busy}><legend>Assign technician</legend>
                <div className="field">
                  <label htmlFor={'assign-' + t.id}>Eligible technician</label>
                  <select id={'assign-' + t.id} name="assigneeId" required defaultValue={t.assigneeId ?? ''}>
                    <option value="">Choose a technician</option>
                    {item.technicians?.map(tech => <option key={tech.id} value={tech.id}>{tech.displayName}</option>)}
                  </select>
                </div>
                <label>Assignment notes<input name="notes" maxLength={500} /></label>
                <button>Assign technician</button>
              </fieldset>
            </form>
          )}

          {item.canManageOutage && t.resourceId && !['CLOSED', 'CANCELLED'].includes(t.state ?? '') && activeClosures.length === 0 && (
            <form onSubmit={form(async d => {
              await call('tickets/' + t.id + '/outage', {
                expectedVersion: t.version,
                start: optionalInstant(d, 'start') ?? null,
                end: optionalInstant(d, 'end') ?? null,
                reason: text(d, 'reason'),
              })
              return 'Resource outage activated.'
            })}>
              <fieldset disabled={busy}><legend>Activate resource outage</legend>
                <label>Start with UTC offset (blank for now)<input name="start" placeholder="2027-01-12T10:00+05:30" /></label>
                <label>End with UTC offset (blank for ongoing)<input name="end" placeholder="2027-01-12T12:00+05:30" /></label>
                <label>Outage reason<input name="reason" required maxLength={200} /></label>
                <button>Activate outage</button>
              </fieldset>
            </form>
          )}

          {item.canDispatch && t.state === 'RESOLVED' && (
            <form onSubmit={form(async d => {
              await call('tickets/' + t.id + '/transitions', {
                expectedVersion: t.version, action: 'CLOSE', notes: text(d, 'notes') || null,
              })
              return 'Ticket closed.'
            })}>
              <fieldset disabled={busy}><legend>Verify and close</legend>
                <label>Closure notes<input name="notes" maxLength={500} /></label>
                <button>Close ticket</button>
              </fieldset>
            </form>
          )}

          {item.canDispatch && ['RESOLVED', 'CLOSED'].includes(t.state ?? '') && (
            <form onSubmit={form(async d => {
              await call('tickets/' + t.id + '/transitions', {
                expectedVersion: t.version, action: 'REOPEN', notes: text(d, 'reason'),
              })
              return 'Ticket reopened.'
            })}>
              <fieldset disabled={busy}><legend>Reopen ticket</legend>
                <label>Reopen reason<input name="reason" required maxLength={500} /></label>
                <button className="secondary">Reopen ticket</button>
              </fieldset>
            </form>
          )}

          {item.canDispatch && !['RESOLVED', 'CLOSED', 'CANCELLED'].includes(t.state ?? '') && (
            <form onSubmit={form(async d => {
              await call('tickets/' + t.id + '/transitions', {
                expectedVersion: t.version, action: 'ESCALATE', notes: text(d, 'reason'),
              })
              return 'Ticket escalated.'
            })}>
              <fieldset disabled={busy}><legend>Escalate ticket</legend>
                <label>Escalation reason<input name="reason" required maxLength={500} /></label>
                <button className="secondary">Escalate ticket</button>
              </fieldset>
            </form>
          )}
        </article>
      })}
    </details>}

    <details open={techItems.length > 0}><summary>Technician queue ({techItems.length})</summary>
      {techItems.length === 0 && <p>No tickets are assigned to you.</p>}
      {techItems.map(item => {
        const t = item.ticket!
        return <article key={t.id + '-tech-' + t.version} className="ticket-card">
          <h3>{t.category} · {t.resourceName ?? t.location} · {t.state}</h3>
          <p>Campus: {t.campusName} · Priority: {t.priority} · Severity: {t.severity} · SLA: {t.slaStatus}
            {t.dueAt ? ` (due ${fmt(t.dueAt, t.zone)})` : ''}</p>
          <p>{t.description}</p>
          {renderEvents(t)}
          {t.state === 'ASSIGNED' && (
            <button disabled={busy} onClick={() => void run(async () => {
              await call('tickets/' + t.id + '/transitions', { expectedVersion: t.version, action: 'START', notes: 'Work started' })
              return 'Work started.'
            })}>Start work</button>
          )}
          {t.state === 'IN_PROGRESS' && (
            <form onSubmit={form(async d => {
              await call('tickets/' + t.id + '/transitions', {
                expectedVersion: t.version, action: 'RESOLVE', notes: text(d, 'notes'),
              })
              return 'Ticket resolved.'
            })}>
              <fieldset disabled={busy}><legend>Complete repair</legend>
                <label>Resolution notes<textarea name="notes" required maxLength={1000} /></label>
                <button>Resolve ticket</button>
              </fieldset>
            </form>
          )}
        </article>
      })}
    </details>

    <details><summary>My reported tickets ({ownedItems.length})</summary>
      {ownedItems.length === 0 && <p>You have not reported any maintenance tickets.</p>}
      {ownedItems.map(item => {
        const t = item.ticket!
        return <article key={t.id + '-own'} className="ticket-card">
          <h3>{t.category} · {t.resourceName ?? t.location} · {t.state}</h3>
          <p>Priority: {t.priority} · Severity: {t.severity} · SLA: {t.slaStatus}{t.assigneeName ? ` · Technician: ${t.assigneeName}` : ''}</p>
          {t.resolutionNotes && <p><strong>Resolution:</strong> {t.resolutionNotes}</p>}
          {renderEvents(t)}
        </article>
      })}
    </details>

    <button className="secondary" disabled={busy} onClick={() => void run(async () => '')}>Refresh maintenance</button>
  </section>
}
