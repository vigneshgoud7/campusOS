import { useCallback, useEffect, useState, type FormEvent } from 'react'
import type { components } from './api/schema'

type Model = components['schemas']
type Rules = Model['Rules']
const value = (form:FormData,key:string)=>String(form.get(key) ?? '').trim()
function policy(resource?: Model['Resource']): Rules | undefined {
  const rules = resource?.policy && JSON.parse(resource.policy)
  return rules?.workflowId ? rules : undefined
}
const instant = (form:FormData,key:string) => {
  const source=value(form,key)
  if (!/T.*(Z|[+-]\d\d:\d\d)$/i.test(source)) throw new Error('Include a UTC offset or Z in each date and time.')
  return new Date(source).toISOString()
}
function RuleFields({rules,workflows}:{rules?:Rules;workflows:Model['Definition'][]}) {
  return <>
    <label>Approval workflow<select required name="workflow" defaultValue={rules?.workflowId}>
      {workflows.map(w=><option key={w.id} value={w.id}>{w.name}</option>)}</select></label>
    <label>Opening hour (0–23)<input type="number" name="opens" min="0" max="23" defaultValue={rules?.opensAtHour ?? 0} required/></label>
    <label>Closing hour (1–24)<input type="number" name="closes" min="1" max="24" defaultValue={rules?.closesAtHour ?? 24} required/></label>
    <label>Maximum duration (minutes)<input type="number" name="max" min="1" max="1440" defaultValue={rules?.maxMinutes ?? 120} required/></label>
    <label>Minimum notice (minutes)<input type="number" name="notice" min="0" defaultValue={rules?.noticeMinutes ?? 0} required/></label>
    <label>Booking horizon (days)<input type="number" name="horizon" min="1" max="730" defaultValue={rules?.horizonDays ?? 30} required/></label>
  </>
}
const readRules=(data:FormData):Rules=>({workflowId:value(data,'workflow'),opensAtHour:Number(data.get('opens')),
  closesAtHour:Number(data.get('closes')),maxMinutes:Number(data.get('max')),noticeMinutes:Number(data.get('notice')),horizonDays:Number(data.get('horizon'))})
function Times() {
  return <><label>Start with UTC offset<input name="start" placeholder="2027-01-12T10:00+05:30" required/></label>
    <label>End with UTC offset<input name="end" placeholder="2027-01-12T11:00+05:30" required/></label></>
}
export default function ResourceWorkspace({tenant,csrf}:{tenant:string;csrf:string}) {
  const [resources,setResources]=useState<Model['Resource'][]>([])
  const [bookings,setBookings]=useState<Model['Booking'][]>([])
  const [calendar,setCalendar]=useState<Model['Busy'][]|null>(null)
  const [range,setRange]=useState({from:0,until:1})
  const [selected,setSelected]=useState('')
  const [workflows,setWorkflows]=useState<Model['Definition'][]>([])
  const [units,setUnits]=useState<Model['Unit'][]>([])
  const [query,setQuery]=useState('')
  const [message,setMessage]=useState('')
  const [busy,setBusy]=useState(false)
  const call=useCallback(async <T,>(path:string,data?:unknown):Promise<T>=>{
    const response=await fetch('/api/v1/'+path,{method:data===undefined?'GET':'POST',headers:{
      'Content-Type':'application/json','X-Institution-Id':tenant,'X-CSRF-TOKEN':csrf},body:JSON.stringify(data)})
    const result=JSON.parse((await response.text()) || 'null')
    if(!response.ok) throw new Error(result?.state==='ALLOCATION_CONFLICT'?'Approved, but the slot is unavailable. Choose another interval.':
      result?.detail ?? 'Request failed ('+response.status+').')
    return result
  },[tenant,csrf])
  const refresh=useCallback(async ()=>{
    const [list,mine]=await Promise.all([call<Model['Resource'][]>('resources'),call<Model['Booking'][]>('reservations')])
    setResources(list);setBookings(mine)
  },[call])
  useEffect(()=>{
    refresh().catch(e=>setMessage(e.message))
    call<Model['Catalog']>('workflows').then(c=>setWorkflows(c.workflows?.filter(w=>w.published) ?? [])).catch(e=>setMessage(e.message))
    call<Model['Directory']>('admin').then(d=>setUnits(d.units ?? [])).catch(()=>setUnits([]))
  },[refresh,call])
  const resource=resources.find(r=>r.id===selected)
  const rules=policy(resource)
  const date=(s?:string,zone?:string)=>s?new Date(s).toLocaleString(undefined,{timeZone:zone}):''
  async function run(action:()=>Promise<string>) {
    setBusy(true);setMessage('')
    try{setMessage(await action());await refresh()}catch(e){setMessage(e instanceof Error?e.message:'Request failed.')}
    finally{setBusy(false)}
  }
  const form=(action:(d:FormData)=>Promise<string>)=>(e:FormEvent<HTMLFormElement>)=>{
    e.preventDefault();const d=new FormData(e.currentTarget);void run(()=>action(d))
  }
  const campuses=units.filter(u=>u.kind==='CAMPUS')
  return <section className="admin"><h2>Resources and reservations</h2>
    {message && <p role="status">{message}</p>}
    <fieldset disabled={busy}><legend>Resource catalog</legend>
      <label>Search resources<input value={query} onChange={e=>setQuery(e.target.value)}/></label>
      <ul className="directory">{resources.filter(r=>[r.name,r.type,r.campus].join(' ').toLowerCase().includes(query.toLowerCase())).map(r=>
        <li key={r.id}><button className="secondary" onClick={()=>{setSelected(r.id!);setCalendar(null);setMessage('')}}>{r.name}</button>
          <span>{r.type} · {r.campus} · capacity {r.capacity}</span></li>)}</ul>
      {!resources.length && <p>No resources are available.</p>}
    </fieldset>
    {resource && <article key={resource.id}><h3>{resource.name}</h3>
      {rules && <p>Open {rules.opensAtHour}:00–{rules.closesAtHour}:00 ({resource.zone}). Up to {rules.maxMinutes} minutes per booking, with {rules.noticeMinutes} minutes’ notice and a {rules.horizonDays}-day horizon.</p>}
      <form onSubmit={form(async d=>{
        const from=instant(d,'start'), until=instant(d,'end')
        const params=new URLSearchParams({from,until})
        setCalendar(await call('resources/'+selected+'/availability?'+params));setRange({from:Date.parse(from),until:Date.parse(until)});return ''
      })}><fieldset disabled={busy}><legend>Availability</legend><Times/><button>View calendar</button></fieldset></form>
      {calendar && <div className="availability-chart" aria-hidden="true">{(['BOOKED','OUTAGE'] as const).map(kind=>
        <div className="availability-row" key={kind}><span>{kind==='BOOKED'?'Booked':'Outage'}</span><div className="availability-track">
          {calendar.filter(c=>c.kind===kind).map((c,i)=><i key={i} className={kind.toLowerCase()} style={{
            left:100*(Date.parse(c.start!)-range.from)/(range.until-range.from)+'%',
            width:100*(Date.parse(c.end!)-Date.parse(c.start!))/(range.until-range.from)+'%',
          }}/>)}</div></div>)}
        <small>{date(new Date(range.from).toISOString(),resource.zone)} – {date(new Date(range.until).toISOString(),resource.zone)} ({resource.zone})</small>
      </div>}
      {calendar && (calendar.length?<ul>{calendar.map((c,i)=><li key={i}>{c.kind} · {date(c.start,resource.zone)} – {date(c.end,resource.zone)} ({resource.zone})</li>)}</ul>:<p>No bookings or outages in this interval.</p>)}
      {rules?.workflowId && <form onSubmit={form(async d=>{
        const r=await call<Model['RequestView']>('requests',{definitionId:rules.workflowId,purpose:value(d,'purpose'),clubId:value(d,'club')||null,
          key:crypto.randomUUID(),booking:{resourceId:selected,start:instant(d,'start'),end:instant(d,'end')}})
        setCalendar(null);return 'Reservation '+r.state
      })}><fieldset disabled={busy}><legend>Request this resource</legend><Times/><label>Booking purpose<input name="purpose" required maxLength={160}/></label>
        <label>Club ID (if required by the workflow)<input name="club"/></label><button>Request reservation</button></fieldset></form>}
      {resource.manageable && <details><summary>Manage resource</summary>
        <form onSubmit={form(async d=>{await call('resources/'+selected+'/policies',{expectedVersion:resource.version,rules:readRules(d)});return 'Policy published.'})}>
          <fieldset key={resource.version} disabled={busy}><legend>Booking policy · revision {resource.revision}</legend><RuleFields rules={rules} workflows={workflows}/><button>Publish policy</button></fieldset></form>
        <form onSubmit={form(async d=>{await call('resources/'+selected+'/outages',{start:instant(d,'start'),end:instant(d,'end'),reason:value(d,'reason')});setCalendar(null);return 'Outage recorded.'})}>
          <fieldset disabled={busy}><legend>Record outage</legend><Times/><label>Outage reason<input name="reason" required/></label><button>Record outage</button></fieldset></form>
      </details>}
    </article>}
    {campuses.length>0 && <details><summary>Add resource</summary><form onSubmit={form(async d=>{
      const id=await call<string>('resources',{campusId:value(d,'campus'),departmentId:value(d,'department')||null,laboratoryId:value(d,'lab')||null,
        type:value(d,'type'),name:value(d,'name'),capacity:Number(d.get('capacity')),rules:readRules(d)})
      setSelected(id);setCalendar(null);return 'Resource created.'
    })}><fieldset disabled={busy}><legend>New resource</legend>
      <label>Resource name<input required name="name"/></label><label>Resource type<input required name="type"/></label>
      <label>Campus<select name="campus">{campuses.map(c=><option key={c.id} value={c.id}>{c.name}</option>)}</select></label>
      {(['DEPARTMENT','LABORATORY'] as const).map((kind,i)=><label key={kind}>{i?'Laboratory':'Department'} (optional)<select name={i?'lab':'department'}>
        <option value="">None</option>{units.filter(u=>u.kind===kind).map(u=><option key={u.id} value={u.id}>{u.name}</option>)}</select></label>)}
      <label>Capacity<input type="number" min="1" defaultValue="1" name="capacity" required/></label>
      <RuleFields workflows={workflows}/><button>Create resource</button></fieldset></form></details>}
    <details><summary>Reservations ({bookings.length})</summary><ul className="directory">{bookings.map(b=>{
      const actions:string[]=[]
      if((b.owned||b.manageable) && ['IN_REVIEW','CONFIRMED'].includes(b.state!)) actions.push('CANCEL')
      if(b.manageable && b.state==='CONFIRMED') actions.push('CHECK_OUT')
      if(b.manageable && b.state==='CHECKED_OUT') actions.push('DAMAGE','CHECK_IN')
      return <li key={b.id}><span>{b.name} · {b.state}{b.affected && <strong> · Outage affects this booking</strong>}<small>{date(b.start)} – {date(b.end)} (your time)</small></span>
        <span>{actions.map(a=><button key={a} disabled={busy} className="secondary" onClick={()=>void run(async()=>{
          await call('reservations/'+b.id+'/actions',{action:a,expectedVersion:b.version});setCalendar(null);return 'Reservation updated.'
        })}>{a.replace('_',' ').toLowerCase()}</button>)}</span></li>
    })}</ul></details>
    <button className="secondary" disabled={busy} onClick={()=>void run(async()=>{setCalendar(null);return ''})}>Refresh resources</button>
  </section>
}
