import { useState, type FormEvent } from 'react'
import { date, dateValue, useRemote, value, words, type Campus, type Profile, type Resource, type Technician, type Ticket, type TicketEvent, type WorkspaceApi } from './operations'
import { Badge, Dialog, Empty, ErrorState, Icon, PageTitle, Panel } from './ui'
import { Content, SearchField, useCommand, type Navigate } from './Planning'

const resourceTypes=['LAB','ROOM','HALL','EQUIPMENT','SPORTS']
const priorities=['LOW','NORMAL','HIGH','URGENT']

export function Resources({api,id,navigate,campuses,profile}:{api:WorkspaceApi;id?:string;navigate:Navigate;campuses:Campus[];profile:Profile}) {
  const [query,setQuery]=useState('')
  const [type,setType]=useState('')
  const [editing,setEditing]=useState(false)
  const [managed,setManaged]=useState(id==='managed')
  const resourceId=id && id!=='managed' ? id : undefined
  const list=useRemote<Resource[]>(api,'/resources?q='+encodeURIComponent(query))
  const detail=useRemote<Resource>(api,resourceId && resourceId!=='new' ? '/resources/'+resourceId : null)
  const selected=detail.data
  const creationCampuses=campuses.filter(c=>profile.resourceCreationCampuses?.includes(c.id))
  const canAdd=creationCampuses.length>0
  const canManage=canAdd || profile.roles.includes('RESOURCE_MANAGER')
  const shown=list.data?.filter(item=>(!managed || item.editable) && (!type || item.type===type))
  const close=()=>{setEditing(false);navigate('resources')}
  return <>
    <PageTitle title="Resources" description={managed?'Open a resource to update its capacity or status.':'Select a resource to see its capacity and request a time slot.'} action={<>
      <a className="button secondary" href="#/resource-policies">Reservation policies</a>
      {canAdd && <button className="button primary" onClick={()=>navigate('resources','new')}><Icon name="plus" size={17}/> Add resource</button>}
    </>}/>
    <Panel title="Resource catalog" action={<div className="toolbar"><SearchField label="Search resources" value={query} onChange={setQuery}/>
      {canManage && <select aria-label="Resource scope" value={managed?'mine':'all'} onChange={e=>setManaged(e.target.value==='mine')}>
        <option value="all">All visible resources</option><option value="mine">Resources I manage</option>
      </select>}
      <select aria-label="Resource type" value={type} onChange={e=>setType(e.target.value)}><option value="">All types</option>{resourceTypes.map(t=><option key={t} value={t}>{words(t)}</option>)}</select></div>}>
      <Content remote={list}>{shown?.length ? <div className="table-scroll"><table><thead><tr><th>Resource</th><th>Campus</th><th>Capacity</th><th>Status</th><th><span className="sr-only">View</span></th></tr></thead><tbody>
        {shown.map(item=><tr key={item.id}><td className="table-item"><span className="row-icon accent"><Icon name="resources" size={17}/></span><span><button className="link table-name" onClick={()=>navigate('resources',item.id)}>{item.name}</button><small>{words(item.type)}</small></span></td><td>{item.campusName}</td><td>{item.capacity}</td><td><Badge state={item.status}/></td><td><button className="icon-button" aria-label={'View '+item.name} onClick={()=>navigate('resources',item.id)}><Icon name="arrowUpRight" size={17}/></button></td></tr>)}
      </tbody></table></div> : <Empty icon="resources" title={query||type?'No matching resources':'No resources yet'} description="Available rooms, laboratories and equipment appear here."/>}</Content>
    </Panel>
    {id==='new' && canAdd && <ResourceForm api={api} campuses={creationCampuses} close={close} saved={resource=>{list.reload();navigate('resources',resource)}}/>}
    {resourceId && resourceId!=='new' && <>{editing && selected ? <ResourceForm api={api} campuses={campuses} item={selected} close={()=>setEditing(false)} saved={()=>{setEditing(false);list.reload();detail.reload()}}/> :
      <Dialog title={selected?.name??'Resource details'} onClose={close}><Content remote={detail}>{selected ?
        <div className="detail"><div className="detail-meta"><Badge state={selected.status}/><span>{words(selected.type)}</span></div><dl className="facts"><div><dt>Campus</dt><dd>{selected.campusName}</dd></div><div><dt>Capacity</dt><dd>{selected.capacity}</dd></div></dl><div className="form-actions">
          {selected.editable && <button className="button secondary" onClick={()=>setEditing(true)}><Icon name="pencil" size={16}/> Edit resource</button>}
          {selected.status==='ACTIVE' && <button className="button primary" onClick={()=>navigate('requests','new-'+selected.id)}>Request this resource <Icon name="arrow" size={17}/></button>}
        </div></div> : <Empty title="Resource unavailable"/>}</Content></Dialog>}</>}
  </>
}

function ResourceForm({api,item,campuses,close,saved}:{api:WorkspaceApi;item?:Resource;campuses:Campus[];close:()=>void;saved:(id:string)=>void}) {
  const command=useCommand()
  function submit(event:FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const data=new FormData(event.currentTarget)
    void command.run(async()=>saved(await api<string>('/resources'+(item?'/'+item.id:''),{method:'POST',
      body:{name:value(data,'name'),type:value(data,'type'),campusId:item?.campusId??value(data,'campus'),
        capacity:Number(value(data,'capacity')),status:value(data,'status'),version:item?.version}})))
  }
  return <Dialog title={item?'Edit resource':'Add resource'} onClose={close}>
    <form className="form" onSubmit={submit}>
      <label>Resource name<input name="name" defaultValue={item?.name} required maxLength={160} autoFocus/></label>
      <div className="input-grid"><label>Type<select aria-label="Type" name="type" defaultValue={item?.type ?? 'ROOM'}>{resourceTypes.map(t=><option key={t} value={t}>{words(t)}</option>)}</select></label>
        <label>Capacity<input name="capacity" type="number" min="1" max="100000" required defaultValue={item?.capacity ?? 1}/></label></div>
      <label>Campus<select aria-label="Campus" name="campus" defaultValue={item?.campusId ?? ''} disabled={!!item} required><option value="">Choose a campus</option>{campuses.map(c=><option key={c.id} value={c.id}>{c.name}</option>)}</select></label>
      <label>Status<select aria-label="Status" name="status" defaultValue={item?.status ?? 'ACTIVE'}>{['ACTIVE','INACTIVE','RETIRED'].map(s=><option key={s} value={s}>{words(s)}</option>)}</select></label>
      {command.error && <ErrorState message={command.error}/>}
      <div className="form-actions"><button className="button secondary" type="button" onClick={close}>Cancel</button><button className="button primary" disabled={command.busy}>{command.busy?'Saving…':'Save resource'}</button></div>
    </form>
  </Dialog>
}

const columns = [
  {title:'Reported',states:['OPEN','REOPENED'],tone:'blue'},
  {title:'Triage and assignment',states:['TRIAGED','ASSIGNED'],tone:'accent'},
  {title:'In progress',states:['IN_PROGRESS'],tone:'orange'},
  {title:'Completed',states:['RESOLVED','CLOSED','CANCELLED'],tone:'green'},
]

const ticketActions:Record<string,string> = {TRIAGED:'Triage and set deadline',ASSIGNED:'Assign technician',IN_PROGRESS:'Start repair',RESOLVED:'Mark resolved',CLOSED:'Close ticket',REOPENED:'Reopen ticket',CANCELLED:'Cancel ticket'}
const queues=['dispatch','assigned','overdue','reported']
export function Maintenance({api,id,navigate,campuses,profile}:{profile:Profile;api:WorkspaceApi;id?:string;navigate:Navigate;campuses:Campus[]}) {
  const [query,setQuery]=useState('')
  const [priority,setPriority]=useState('')
  const [queue,setQueue]=useState(id && queues.includes(id)?id:'')
  const ticketId=id && id!=='new' && !queues.includes(id) ? id : undefined
  const canDispatch=profile.roles.some(r=>['FACILITIES_DISPATCHER','CAMPUS_ADMIN','INSTITUTION_ADMIN'].includes(r))
  const list=useRemote<Ticket[]>(api,'/maintenance?q='+encodeURIComponent(query))
  const tickets=useRemote<Ticket>(api,ticketId?'/maintenance/'+ticketId:null)
  const ticket=tickets.data
  const shown=list.data?.filter(t=>{
    if(priority && t.priority!==priority) return false
    switch(queue){
      case 'dispatch':return t.transitions.some(action=>['TRIAGED','ASSIGNED','CLOSED'].includes(action))
      case 'assigned':return t.assigneeId===profile.memberId && ['ASSIGNED','IN_PROGRESS'].includes(t.state)
      case 'reported':return t.reporterId===profile.memberId
      case 'overdue':return t.dueAt && Date.parse(t.dueAt)<Date.now() && !['RESOLVED','CLOSED','CANCELLED'].includes(t.state)
      default:return true
    }
  })
  const refresh=()=>{list.reload();tickets.reload()}
  return <>
    <PageTitle title="Maintenance" description={queue==='assigned'?'Open a ticket to start the repair or record how you resolved it.':queue==='dispatch'?'Triage new issues, assign technicians and close resolved tickets.':'Report an issue or open a ticket to follow its progress.'} action={<>
      <a className="button secondary" href="#/maintenance-outages">Maintenance and outages</a>
      <button className="button primary" onClick={()=>navigate('maintenance','new')}><Icon name="plus" size={17}/> Report an issue</button>
    </>}/>
    <div className="panel filters"><SearchField label="Find tickets" value={query} onChange={setQuery}/><select aria-label="Ticket queue" value={queue} onChange={e=>setQueue(e.target.value)}>
        <option value="">All visible tickets</option><option value="reported">Reported by me</option>
        {canDispatch && <option value="dispatch">Needs dispatch review</option>}
        {profile.roles.includes('TECHNICIAN') && <option value="assigned">Assigned to me</option>}
        <option value="overdue">Overdue</option>
      </select><select aria-label="Filter by priority" value={priority} onChange={e=>setPriority(e.target.value)}><option value="">All priorities</option>{priorities.map(p=><option key={p} value={p}>{words(p)}</option>)}</select></div>
    <Content remote={list}>{shown?.length===0 && queue ? <Empty title="No tickets in this queue" description="Choose All visible tickets or clear your filters to see other work."/> : <div className="maintenance-board">{columns.map(column=>{
      const items=shown?.filter(ticket=>column.states.includes(ticket.state))??[]
      return <section className="board-column" key={column.title}><h2><span className={'board-dot '+column.tone}/>{column.title}<small>{items.length}</small></h2>
        {items.length ? items.map(ticket=><button className="ticket-card" key={ticket.id} onClick={()=>navigate('maintenance',ticket.id)}>
          <span><Badge state={ticket.priority}/><Icon name="arrowUpRight" size={16}/></span><strong>{ticket.category}</strong><p>{ticket.description}</p><small><Icon name="campus" size={14}/>{ticket.resourceName??ticket.campusName}</small>
          {ticket.dueAt && <small><Icon name="clock" size={14}/>Due {date(ticket.dueAt)}</small>}
        </button>) : <div className="board-empty">No tickets</div>}
      </section>
    })}</div>}</Content>
    {id==='new' && <TicketForm api={api} campuses={campuses} close={()=>navigate('maintenance')} saved={id=>{refresh();navigate('maintenance',id)}}/>}
    {ticketId && <Dialog title={ticket?.category??'Maintenance ticket'} onClose={()=>navigate('maintenance')} wide>
      <Content remote={tickets}>{ticket ? <TicketDetails key={ticket.id+'/'+ticket.version} api={api} ticket={ticket} refreshed={refresh}/> : <Empty title="Ticket unavailable"/>}</Content>
    </Dialog>}
  </>
}

function TicketForm({api,campuses,close,saved}:{api:WorkspaceApi;campuses:Campus[];close:()=>void;saved:(id:string)=>void}) {
  const resources=useRemote<Resource[]>(api,'/resources')
  const [campus,setCampus]=useState('')
  const [resource,setResource]=useState('')
  const command=useCommand()
  function submit(event:FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const data=new FormData(event.currentTarget)
    void command.run(async()=>saved(await api<string>('/maintenance',{method:'POST',body:{campusId:campus,resourceId:resource||undefined,
      location:value(data,'location'),category:value(data,'category'),description:value(data,'description'),priority:value(data,'priority')}})))
  }
  return <Dialog title="Report a maintenance issue" onClose={close} wide><form className="form" onSubmit={submit}>
    <label>Issue title<input name="category" maxLength={100} required placeholder="e.g. Projector not turning on" autoFocus/></label>
    <div className="input-grid"><label>Campus<select aria-label="Campus" value={campus} required onChange={event=>{setCampus(event.target.value);setResource('')}}><option value="">Choose a campus</option>{campuses.map(c=><option value={c.id} key={c.id}>{c.name}</option>)}</select></label>
      <label>Priority<select aria-label="Priority" name="priority" defaultValue="NORMAL">{priorities.map(item=><option value={item} key={item}>{words(item)}</option>)}</select></label></div>
    {resources.error && <ErrorState message={resources.error} retry={resources.reload}/>}
    <label>Resource <small>Optional</small><select value={resource} onChange={event=>setResource(event.target.value)}><option value="">No specific resource</option>{resources.data?.filter(item=>item.campusId===campus&&item.status==='ACTIVE').map(item=><option value={item.id} key={item.id}>{item.name}</option>)}</select></label>
    {!resource && <label>Location<input name="location" required maxLength={200} placeholder="Building, floor or room"/></label>}
    <label>Description<textarea name="description" rows={4} required maxLength={2000}/></label>
    {command.error && <ErrorState message={command.error}/>}<div className="form-actions"><button className="button secondary" type="button" onClick={close}>Cancel</button><button className="button primary" disabled={command.busy}>{command.busy?'Reporting…':'Report issue'}</button></div>
  </form></Dialog>
}

function TicketDetails({api,ticket,refreshed}:{api:WorkspaceApi;ticket:Ticket;refreshed:()=>void}) {
  const [transition,setTransition]=useState(ticket.transitions.length===1 && ['IN_PROGRESS','RESOLVED'].includes(ticket.transitions[0])?ticket.transitions[0]:'')
  const history=useRemote<TicketEvent[]>(api,'/maintenance/'+ticket.id+'/events')
  const technicians=useRemote<Technician[]>(api,transition==='ASSIGNED'?'/maintenance/'+ticket.id+'/technicians':null)
  const command=useCommand()
  function submit(event:FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const data=new FormData(event.currentTarget)
    void command.run(async()=>{await api('/maintenance/'+ticket.id+'/transitions',{method:'POST',body:{version:ticket.version,state:transition,
      notes:value(data,'notes'),dueAt:dateValue(data.get('due')),assigneeId:value(data,'assignee')||undefined,closeResource:data.has('closure')}});setTransition('');history.reload();refreshed()})
  }
  return <div className="detail">
    <div className="detail-meta"><Badge state={ticket.state}/><Badge state={ticket.priority}/>{ticket.resourceName??ticket.location} · {ticket.campusName}</div>
    <p className="body-copy">{ticket.description}</p>
    {(ticket.assigneeName || ticket.dueAt) && <dl className="facts"><div><dt>Assigned technician</dt><dd>{ticket.assigneeName??'Unassigned'}</dd></div><div><dt>SLA deadline</dt><dd>{date(ticket.dueAt)}</dd></div></dl>}
    <Content remote={history}>{history.data?.length ? <ol className="timeline">{history.data.map((event,i)=><li key={i}><span className="timeline-dot"><Icon name="check" size={13}/></span><div><strong>{words(event.toState)}</strong>{event.notes && <p>{event.notes}</p>}<small>{date(event.occurredAt)}</small></div></li>)}</ol>:null}</Content>
    {!!ticket.transitions.length && <form className="form" onSubmit={submit}>
      <label>Change status<select value={transition} onChange={e=>setTransition(e.target.value)} required><option value="">Choose an action</option>{ticket.transitions.map(state=><option key={state} value={state}>{ticketActions[state]??words(state)}</option>)}</select></label>
      {transition==='ASSIGNED' && <Content remote={technicians}><label>Technician<select name="assignee" required><option value="">Choose a technician</option>{technicians.data?.map(t=><option key={t.id} value={t.id}>{t.displayName}</option>)}</select></label>{technicians.data?.length===0 && <p className="field-hint">An administrator can grant a technician role in this campus or laboratory.</p>}</Content>}
      {transition==='TRIAGED' && <><label>SLA deadline<input type="datetime-local" name="due" required/></label>{ticket.resourceId && <label className="checkbox"><input type="checkbox" name="closure"/> Block new bookings on this resource until restoration</label>}</>}
      {transition && <label>Notes<textarea placeholder={transition==='RESOLVED'?'Describe the repair and how you verified it.':undefined} name="notes" rows={3} maxLength={1500} required={['CANCELLED','REOPENED','RESOLVED'].includes(transition)}/></label>}
      {command.error && <ErrorState message={command.error}/>}
      <div className="form-actions"><button className="button primary" disabled={command.busy||!transition||(transition==='ASSIGNED'&&!technicians.data?.length)}>{command.busy?'Saving…':transition==='IN_PROGRESS'||transition==='RESOLVED'?ticketActions[transition]:'Apply change'}</button></div>
    </form>}
  </div>
}
