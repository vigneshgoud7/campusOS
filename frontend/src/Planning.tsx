import { useMemo, useRef, useState, type FormEvent, type ReactNode } from 'react'
import { date, dateValue, useRemote, value, words, type CalendarEntry, type Outcome, type RequestDetail, type RequestItem, type Resource, type Task, type Template, type View, type WorkspaceApi } from './operations'
import { Badge, Dialog, Empty, ErrorState, Icon, Loading, PageTitle, Panel } from './ui'

export type Navigate = (view: View, id?: string) => void

export function useCommand() {
  const [busy,setBusy]=useState(false)
  const [error,setError]=useState('')
  const running=useRef(false)
  async function run(action:()=>Promise<void>) {
    if (running.current) return
    running.current=true
    setBusy(true)
    setError('')
    try {await action()} catch (e) {setError(e instanceof Error ? e.message : 'The change could not be saved.')}
    finally {running.current=false;setBusy(false)}
  }
  return {busy,error,run}
}

export function Content({remote,children}:{remote:{data?:unknown;loading:boolean;error?:string;reload:()=>void};children:ReactNode}) {
  if (remote.error && remote.data===undefined) return <ErrorState message={remote.error} retry={remote.reload}/>
  if (remote.data===undefined && remote.loading) return <Loading/>
  return <>{remote.error && <ErrorState message={remote.error} retry={remote.reload}/>} {children}</>
}

export function SearchField({value:query,onChange,label='Filter records'}:{value:string;onChange:(value:string)=>void;label?:string}) {
  return <label className="filter-field"><Icon name="search" size={17}/><input type="search" aria-label={label} placeholder={label} value={query} onChange={e=>onChange(e.target.value)}/></label>
}

export function RequestTable({items,open}:{items:RequestItem[];open:(id:string)=>void}) {
  return <div className="table-scroll request-table"><table><thead><tr><th>Request</th><th>Status</th><th>Submitted</th></tr></thead>
    <tbody>{items.map(item=><tr key={item.id}><td><button className="link table-name" onClick={()=>open(item.id)}>{item.title}</button><small>{item.resourceName ?? item.workflowName}</small></td>
      <td><Badge state={item.state}/></td><td className="muted">{date(item.submittedAt,{month:'short',day:'numeric',year:'numeric'})}</td></tr>)}</tbody></table></div>
}

export function Requests({api,id,navigate}:{api:WorkspaceApi;id?:string;navigate:Navigate}) {
  const [query,setQuery]=useState('')
  const [status,setStatus]=useState('')
  const list=useRemote<RequestItem[]>(api,'/requests?q='+encodeURIComponent(query))
  const shown=list.data?.filter(row=>!status||row.state===status)
  const focus=id && id!=='new' && !id.startsWith('new-') ? id : null
  const detail=useRemote<RequestDetail>(api,focus ? '/requests/'+focus : null)
  const [confirm,setConfirm]=useState(false)
  const [clarify,setClarify]=useState(false)
  const action=useCommand()
  const item=detail.data?.request
  return <>
    <PageTitle title="My requests" description="Open a request to see decisions, respond to a reviewer or cancel a booking." action={<>
      <a className="button secondary" href="#/graph-workflows">Graph workflows</a>
      <button className="button primary" onClick={()=>navigate('requests','new')}><Icon name="plus" size={17}/> New request</button>
    </>}/>
    <Panel title="Request history" action={<div className="toolbar"><SearchField value={query} onChange={setQuery} label="Filter requests"/>
      <select aria-label="Request status" value={status} onChange={e=>setStatus(e.target.value)}>
        <option value="">All statuses</option>{[...new Set([status,...(list.data??[]).map(r=>r.state)])].filter(Boolean).sort().map(state=><option key={state} value={state}>{words(state)}</option>)}
      </select></div>}>
      <Content remote={list}>{shown?.length ? <RequestTable items={shown} open={request=>navigate('requests',request)}/> :
        <Empty icon="requests" title={query||status?'No matching requests':'No requests yet'} description={query||status?'Clear the status or try a different search.':'Submitted requests and their decisions will appear here.'}/>}</Content>
    </Panel>
    {(id==='new' || id?.startsWith('new-')) && <RequestForm api={api} preset={id==='new'?undefined:id.slice(4)} close={()=>navigate('requests')} submitted={outcome=>{list.reload();navigate('requests',outcome.id)}}/>}
    {focus && <Dialog title={item?.title ?? 'Request details'} onClose={()=>{setConfirm(false);setClarify(false);navigate('requests')}} wide>
      <Content remote={detail}>{item && <div className="detail">
        <div className="detail-meta"><Badge state={item.state}/><span>{item.workflowName} · v{item.workflowVersion}</span>{item.resourceName && <span>{item.resourceName}</span>}</div>
        {item.startAt && <p className="inline-info"><Icon name="calendar" size={17}/>{date(item.startAt)} – {date(item.endAt)}</p>}
        {detail.data?.booking && <BookingSummary {...detail.data.booking} section={detail.data.sectionLabel}/>}
        <p className="body-copy">{detail.data?.purpose}</p>
        <h3>Tracking timeline</h3>
        <ol className="timeline">{detail.data?.timeline.map(event=><li key={event.id}><span className="timeline-dot"><Icon name="check" size={13}/></span><div><strong>{words(event.action)}</strong><p>{event.label}</p><small>{date(event.occurredAt)}{event.actorName?' · '+event.actorName:''}</small></div></li>)}</ol>
        {item.state==='RETURNED' && item.cancellable && (clarify
          ? <form className="form" onSubmit={event=>{
            event.preventDefault()
            const data=new FormData(event.currentTarget)
            void action.run(async()=>{await api('/requests/'+item.id+'/resubmit',{method:'POST',body:{purpose:value(data,'purpose')}});setClarify(false);detail.reload();list.reload()})
          }}><label>Purpose and clarification<textarea name="purpose" rows={4} maxLength={2000} defaultValue={detail.data?.purpose} required/></label>
            <div className="form-actions"><button type="button" className="button secondary" onClick={()=>setClarify(false)}>Keep current request</button><button className="button primary" disabled={action.busy}>Resubmit for review</button></div>
          </form>
          : <button className="button primary" onClick={()=>setClarify(true)}>Provide clarification</button>)}
        {item.cancellable && <div className="form-actions">{confirm ? <><span>Cancel this request?</span><button className="button secondary" onClick={()=>setConfirm(false)} disabled={action.busy}>Keep request</button><button className="button danger" disabled={action.busy} onClick={()=>void action.run(async()=>{await api('/requests/'+item.id+'/cancel',{method:'POST'});setConfirm(false);detail.reload();list.reload()})}>Confirm cancellation</button></> :
          <button className="button secondary" onClick={()=>setConfirm(true)}>Cancel request</button>}</div>}
        {action.error && <ErrorState message={action.error}/>}
      </div>}</Content>
    </Dialog>}
  </>
}

const activities:Record<string,string> = {CLASS:'Class',PRACTICAL:'Lab practical',EXAM:'Examination',EVENT:'Event or workshop'}

function BookingSummary({kind,course,section,attendees,capacity}:{
  kind:string; course?:string; section?:string; attendees:number; capacity?:number
}) {
  return <div className="review-path">
    <strong>{[activities[kind],course].filter(Boolean).join(' · ')}</strong>
    {section && <p>{section}</p>}
    <p>Expected attendance {attendees}{capacity!=null && ' · Current capacity '+capacity}</p>
    {capacity!=null && attendees>capacity && <p role="alert">Attendance now exceeds capacity. Ask for a different venue.</p>}
  </div>
}

function RequestForm({api,preset,close,submitted}:{api:WorkspaceApi;preset?:string;close:()=>void;submitted:(result:Outcome)=>void}) {
  const templates=useRemote<Template[]>(api,'/templates')
  const resources=useRemote<Resource[]>(api,'/resources')
  const [resourceId,setResourceId]=useState(preset ?? '')
  const [selected,setSelected]=useState('')
  const chosen=resources.data?.find(resource=>resource.id===resourceId)
  const [kind,setKind]=useState('')
  const [attendance,setAttendance]=useState('')
  const [start,setStart]=useState('')
  const [end,setEnd]=useState('')
  const venue=chosen && ['ROOM','LAB','HALL','SPORTS'].includes(chosen.type)
  const activity=venue ? kind : ''
  const tooSmall=!!activity && Number(attendance)>chosen!.capacity
  const sections=useRemote<{id:string;label:string}[]>(api,activity && chosen?.departmentId ?
    '/booking-sections?resourceId='+resourceId : null)
  const from=new Date(start), to=new Date(end)
  const interval=resourceId && to>from && to.getTime()-from.getTime()<=86400000
  const calendar=useRemote<CalendarEntry[]>(api,interval ?
    '/calendar?'+new URLSearchParams({from:from.toISOString(),to:to.toISOString()}) : null,30000)
  const occupied=new Set(calendar.data?.map(item=>item.resourceId))
  const blocked=occupied.has(resourceId)
  const alternatives=resources.data?.filter(r=>r.id!==resourceId && r.status==='ACTIVE' && r.type===chosen?.type &&
    r.campusId===chosen.campusId && r.capacity>=Number(attendance) && !occupied.has(r.id)).slice(0,3)
  function choose(id:string) {
    setResourceId(id);setSelected('')
    if (!id || resources.data?.find(r=>r.id===id)?.type==='EQUIPMENT') {setKind('');setAttendance('')}
  }
  const action=useCommand()
  const attempt=useRef<{body:string;key:string} | undefined>(undefined)
  const requiredWorkflow = chosen?.workspaceWorkflowId
  const available = templates.data?.filter(template =>
    (requiredWorkflow ? template.id === requiredWorkflow : !template.bookingOnly) &&
    (!chosen || !template.departmentId || chosen.departmentId === template.departmentId)
  ) ?? []
  const workflow=available.find(t=>t.id===(requiredWorkflow || selected))
  function submit(event:FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const data=new FormData(event.currentTarget)
    void action.run(async()=>{
      const body={workflowId:requiredWorkflow || value(data,'workflow'),title:value(data,'title'),purpose:value(data,'purpose'),
        booking:activity?{kind:activity,attendees:Number(attendance),course:value(data,'course')||undefined,sectionId:value(data,'section')||undefined}:undefined,
        resourceId:resourceId || undefined,startAt:resourceId?dateValue(data.get('start')):undefined,endAt:resourceId?dateValue(data.get('end')):undefined}
      if (body.startAt && body.endAt && new Date(body.endAt)<=new Date(body.startAt)) throw new Error('The end time must follow the start time.')
      const serialized=JSON.stringify(body)
      if (attempt.current?.body!==serialized) attempt.current={body:serialized,key:crypto.randomUUID()}
      submitted(await api<Outcome>('/requests',{method:'POST',body,key:attempt.current.key}))
    })
  }
  return <Dialog title="New request" onClose={close} wide>
    <Content remote={templates}><Content remote={resources}>
      {!templates.data?.length ? <Empty icon="workflows" title="No published workflows" description="An institution administrator needs to publish a workflow before you can submit a request."/> :
      <form className="form" onSubmit={submit}>
        <label>Request title<input name="title" required maxLength={160} placeholder="e.g. Robotics lab practice" autoFocus/></label>
        <label>Resource <small>Optional</small><select value={resourceId} onChange={e=>choose(e.target.value)}><option value="">No resource needed</option>{resources.data?.filter(item=>item.status==='ACTIVE').map(item=><option value={item.id} key={item.id}>{item.name} · {item.campusName}</option>)}</select></label>
        {chosen && <p className="field-hint">{chosen.campusName} · {words(chosen.type)} · Capacity {chosen.capacity}</p>}
        {venue && <div className="input-grid">
          <label>Booking type<select value={kind} onChange={e=>{setKind(e.target.value);if(!e.target.value)setAttendance('')}}>
            <option value="">General booking</option>
            {Object.entries(activities).map(([id,label])=><option key={id} value={id}>{label}</option>)}
          </select></label>
          {activity && <label>Expected attendance<input type="number" required min={1} max={chosen.capacity} value={attendance} onChange={e=>setAttendance(e.target.value)}/></label>}
        </div>}
        {activity && activity!=='EVENT' && <label>Course<input name="course" placeholder="e.g. CS301 · Database systems" required maxLength={120}/></label>}
        {activity && !!sections.data?.length && <label>Class section (optional)<select key={resourceId} name="section">
          <option value="">No specific section</option>
          {sections.data.map(section=><option key={section.id} value={section.id}>{section.label}</option>)}
        </select></label>}
        {sections.error && <ErrorState message={sections.error} retry={sections.reload}/>}
        {resourceId && <><div className="input-grid">
          <label>Starts<input type="datetime-local" name="start" required value={start} onChange={e=>setStart(e.target.value)}/></label>
          <label>Ends<input type="datetime-local" name="end" required value={end} onChange={e=>setEnd(e.target.value)}/></label>
        </div><p className="field-hint">Time zone {Intl.DateTimeFormat().resolvedOptions().timeZone}</p></>}
        {calendar.error && <ErrorState message={calendar.error} retry={calendar.reload}/>}
        {(tooSmall || blocked) && <div className="review-path" role="alert">
          <strong>{tooSmall?'Expected attendance exceeds capacity.':'This time overlaps a confirmed booking or closure.'}</strong>
          {alternatives?.length && !calendar.error && (calendar.data?.length??0)<1000 ?
            <><p>Other options on this campus</p><div className="toolbar">{alternatives.map(r=>
              <button className="button secondary" type="button" key={r.id} onClick={()=>choose(r.id)}>{r.name} · {r.capacity}</button>)}</div></> :
            <p>Choose another resource or time.</p>}
          {blocked && <button className="button secondary" type="button" onClick={calendar.reload}>Check again</button>}
        </div>}
        <label>Approval workflow
          <select name="workflow" required disabled={!!requiredWorkflow} value={requiredWorkflow || selected}
            onChange={e=>setSelected(e.target.value)}>
            <option value="">Choose a workflow</option>
            {available.map(template=><option key={template.id} value={template.id}>{template.name} · v{template.number}</option>)}
          </select>
        </label>
        {!!workflow?.reviewSteps?.length && <div className="review-path">
          <strong>{requiredWorkflow?'Automatic review order':'Review order'}</strong>
          <ol>{workflow.reviewSteps.map((step,index)=><li key={index}>{index+1}. {step}</li>)}</ol>
        </div>}
        {!available.length && <p className="inline-info"><Icon name="info"/> No published workflow matches this resource.</p>}
        <label>Purpose<textarea name="purpose" required maxLength={2000} rows={4} placeholder="Describe what you need and why."/></label>
        {resourceId && <p className="inline-info"><Icon name="info" size={17}/> A requested slot remains available until CampusOS confirms an allocation.</p>}
        {action.error && <ErrorState message={action.error}/>}
        <div className="form-actions"><button className="button secondary" type="button" onClick={close}>Cancel</button><button className="button primary" disabled={action.busy||available.length===0||tooSmall||blocked||calendar.loading}>{action.busy?'Submitting…':'Submit for review'}<Icon name="arrow" size={17}/></button></div>
      </form>}</Content></Content>
  </Dialog>
}

export function Approvals({api,navigate,id}:{api:WorkspaceApi;navigate:Navigate;id?:string}) {
  const [query,setQuery]=useState('')
  const list=useRemote<Task[]>(api,'/approvals')
  const shown=list.data?.filter(row=>[row.title,row.requesterName,row.resourceName,row.stage].join(' ').toLowerCase().includes(query.trim().toLowerCase()))
  const task=list.data?.find(row=>row.id===id)
  const [outcome,setOutcome]=useState('APPROVE')
  const [result,setResult]=useState<Outcome>()
  const action=useCommand()
  function decide(event:FormEvent<HTMLFormElement>, item:Task) {
    event.preventDefault()
    const data=new FormData(event.currentTarget)
    void action.run(async()=>{
      const result=await api<Outcome>('/approvals/'+item.id,{method:'POST',decision:true,
        body:{version:item.version,outcome,reason:value(data,'reason')}})
      setResult(result)
      list.reload()
      navigate('approvals')
    })
  }
  return <>
    <PageTitle title="Approval inbox" action={<a className="button secondary" href="#/graph-workflows">Graph workflows</a>}/>
    {result && <p className="inline-info" role="status"><Icon name={result.state==='ALLOCATION_CONFLICT'?'info':'check'}/>{result.state==='ALLOCATION_CONFLICT'?'Decision recorded. The requested slot could not be allocated.':'Decision recorded.'}<Badge state={result.state}/></p>}
    <Panel title="Assigned reviews" action={<SearchField value={query} onChange={setQuery} label="Search reviews"/>} subtitle={list.data ? list.data.length+' awaiting your decision' : undefined}>
      <Content remote={list}>{shown?.length ? <div className="record-list">{shown.map(row=><button className="record-row" key={row.id} onClick={()=>{setOutcome('APPROVE');navigate('approvals',row.id)}}><span className="row-icon accent"><Icon name="approvals" size={18}/></span><span><strong>{row.title}</strong><small>{[row.requesterName,row.stage,row.resourceName,row.startAt && date(row.startAt)].filter(Boolean).join(' · ')}</small></span><Badge state="PENDING"/><Icon name="chevronRight" size={18}/></button>)}</div> :
      query ? <Empty title="No matching reviews" description="Search by requester, title, stage or resource."/> : <Empty icon="approvals" title="You’re all caught up" description="Requests assigned to you will appear here."/>}</Content>
    </Panel>
    {id && <Dialog title={task?.title ?? 'Assigned review'} onClose={()=>navigate('approvals')} wide>
      {task ? <form className="form" onSubmit={event=>decide(event,task)}>
        <span className="detail-meta"><Badge state="PENDING"/>{task.stage} {task.resourceName?' · '+task.resourceName:''}</span>
        <p className="body-copy">Requested by {task.requesterName}</p>
        {task.startAt && task.endAt && <p className="inline-info">{date(task.startAt)} – {date(task.endAt)} · {Intl.DateTimeFormat().resolvedOptions().timeZone}</p>}
        {task.bookingKind && task.attendees && <BookingSummary kind={task.bookingKind} course={task.course} section={task.sectionLabel} attendees={task.attendees} capacity={task.capacity}/>}
        <p className="body-copy">{task.purpose}</p>
        <label>Decision<select value={outcome} onChange={e=>setOutcome(e.target.value)}><option value="APPROVE">Approve</option><option value="RETURN">Return for clarification</option><option value="REJECT">Reject</option></select></label>
        <p className="field-hint">{outcome==='RETURN'?'Explain what to change. The requester can revise and resubmit.':outcome==='REJECT'?'Explain why this request cannot go ahead. Rejection ends this review.':'Approval sends the request to its next stage or checks the final allocation.'}</p>
        <label>Reason shared with requester<textarea name="reason" required={outcome!=='APPROVE'} rows={4} maxLength={1500}/></label>
        {action.error && <ErrorState message={action.error}/>}
        <div className="form-actions"><button className="button secondary" type="button" onClick={()=>navigate('approvals')}>Back</button><button className="button primary" disabled={action.busy}>{action.busy?'Recording…':'Record decision'}</button></div>
      </form> : list.loading ? <Loading/> : <Empty icon="approvals" title="This review is no longer pending"/>}
    </Dialog>}
  </>
}

const dayKey=(day:Date)=>[day.getFullYear(),String(day.getMonth()+1).padStart(2,'0'),String(day.getDate()).padStart(2,'0')].join('-')
const addDays=(day:Date,n:number)=>new Date(day.getFullYear(),day.getMonth(),day.getDate()+n)

export function Calendar({api,navigate}:{api:WorkspaceApi;navigate:Navigate}) {
  const [selected,setSelected]=useState(()=>new Date())
  const [month,setMonth]=useState(()=>new Date())
  const [resource,setResource]=useState('')
  const resources=useRemote<Resource[]>(api,'/resources')
  const first=new Date(month.getFullYear(),month.getMonth(),1)
  const length=new Date(month.getFullYear(),month.getMonth()+1,0).getDate()
  const leading=(first.getDay()+6)%7
  const from=first.toISOString(),to=new Date(month.getFullYear(),month.getMonth()+1,1).toISOString()
  const items=useRemote<CalendarEntry[]>(api,'/calendar?'+new URLSearchParams({from,to,...resource?{resourceId:resource}:{}}))
  const days=useMemo(()=>Array.from({length},(_,i)=>addDays(first,i)),[from,length])
  function changeMonth(delta:number) {
    const next=new Date(month.getFullYear(),month.getMonth()+delta,1)
    setMonth(next);setSelected(next)
  }
  function entries(day:Date) {
    const end=addDays(day,1)
    return items.data?.filter(item=>new Date(item.startAt)<end && (!item.endAt || new Date(item.endAt)>day)) ?? []
  }
  function reset() {const now=new Date();setMonth(now);setSelected(now)}
  const confirmed=entries(new Date(selected.getFullYear(),selected.getMonth(),selected.getDate()))
  return <>
    <PageTitle title="Resource calendar" description="See confirmed bookings, scheduled classes and resource closures." action={<button className="button primary" onClick={()=>navigate('requests',resource?'new-'+resource:'new')}><Icon name="plus" size={17}/> Request a time slot</button>}/>
    <div className="calendar-layout">
      <section className="panel calendar-panel">
        <div className="panel-head calendar-head"><h2>{date(from,{month:'long',year:'numeric'})}</h2><div className="toolbar"><button className="icon-button outlined" aria-label="Previous month" onClick={()=>changeMonth(-1)}><Icon name="chevronLeft"/></button><button className="button secondary compact" onClick={reset}>Today</button><button className="icon-button outlined" aria-label="Next month" onClick={()=>changeMonth(1)}><Icon name="chevronRight"/></button></div></div>
        <div className="calendar-filters"><label className="sr-only" htmlFor="calendar-resource">Filter by resource</label><select id="calendar-resource" value={resource} onChange={event=>setResource(event.target.value)}><option value="">All active resources</option>{resources.data?.filter(r=>r.status==='ACTIVE').map(r=><option key={r.id} value={r.id}>{r.name}</option>)}</select><span>{Intl.DateTimeFormat().resolvedOptions().timeZone}</span></div>
        {items.error && <ErrorState message={items.error} retry={items.reload}/>}
        {resources.error && <ErrorState message={resources.error} retry={resources.reload}/>}
        <div className="month-grid" aria-busy={items.loading}>
          {['Mon','Tue','Wed','Thu','Fri','Sat','Sun'].map(day=><div className="weekday" key={day}>{day}</div>)}
          {Array.from({length:leading},(_,i)=><div className="blank-day" key={'blank'+i}/>)}
          {days.map(day=>{const list=entries(day);return <button key={dayKey(day)} className="calendar-day" aria-pressed={dayKey(selected)===dayKey(day)}
            aria-current={dayKey(new Date())===dayKey(day)?'date':undefined}
            aria-label={date(day.toISOString(),{dateStyle:'full'})+', '+list.length+' calendar entries'} onClick={()=>setSelected(day)}><span>{day.getDate()}</span><div>{list.slice(0,2).map(item=><small className={item.state==='CLOSED'?'calendar-slot closed':'calendar-slot'} key={item.id}>{item.resourceName}</small>)}{list.length>2 && <small className="muted">+{list.length-2} more</small>}</div></button>})}
        </div>
      </section>
      <Panel title={date(selected.toISOString(),{weekday:'long',month:'long',day:'numeric'})} subtitle="Calendar entries">
        {items.loading && !items.data ? <Loading/> : confirmed.length ? <div className="agenda">{confirmed.map(entry=><div key={entry.id}><Badge state={entry.state}/><strong>{entry.resourceName}</strong><small>{date(entry.startAt)} – {entry.endAt?date(entry.endAt):'Until restored'}</small></div>)}</div> :
          <Empty icon="calendar" title="No entries for this day" description="Availability is checked again when a booking reaches final approval."/>}
      </Panel>
    </div>
  </>
}
