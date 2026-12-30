import { useState, type FormEvent } from 'react'
import { PersonalProfile } from './PersonalProfile'
import { date, useRemote, words, type Analytics, type Definition, type Department, type Event, type Inbox, type Metric, type Profile, type Stage, type Theme, type WorkspaceApi } from './operations'
import { Badge, Chart, Dialog, Empty, ErrorState, Icon, initials, PageTitle, Panel, type IconName } from './ui'
import { Content, SearchField, useCommand, type Navigate } from './Planning'

export function Notifications({api,onRead}:{api:WorkspaceApi;onRead:()=>void}) {
  const list=useRemote<Inbox>(api,'/notifications',20000)
  const [unreadOnly,setUnreadOnly]=useState(false)
  const command=useCommand()
  const mark=(id?:string)=>void command.run(async()=>{
    await api('/notifications'+(id?'/'+id:'')+'/read',{method:'POST'})
    list.reload()
    onRead()
  })
  const shown=list.data?.items.filter(n=>!unreadOnly||!n.read)
  return <>
    <PageTitle title="Notifications" description="Updates about your requests, review assignments, and maintenance tickets."
      action={<button className="button secondary" disabled={command.busy||!list.data?.unread} onClick={()=>mark()}><Icon name="check" size={18}/> Mark all as read</button>}/>
    <Panel title="Notification center" subtitle={list.data?list.data.unread+' unread':undefined} action={<div className="segmented" aria-label="Notification filter">
      <button aria-pressed={!unreadOnly} onClick={()=>setUnreadOnly(false)}>All</button><button aria-pressed={unreadOnly} onClick={()=>setUnreadOnly(true)}>Unread</button></div>}>
      {command.error && <ErrorState message={command.error}/>}
      <Content remote={list}>{shown?.length ? <div className="notification-list">{shown.map(item=><div className="notification-item" key={item.id}>
        <span className={'row-icon '+(item.read?'neutral':'accent')}><Icon name="notifications" size={18}/></span><span><strong>{item.summary}</strong><small>{item.read?'Read':'Unread'}</small></span>
        {!item.read && <button className="button secondary compact" disabled={command.busy} onClick={()=>mark(item.id)}>Mark as read</button>}
      </div>)}</div> : <Empty icon="notifications" title={unreadOnly?'No unread notifications':'No notifications yet'} description="New activity that needs your attention appears here."/>}</Content>
    </Panel>
  </>
}

function Metrics({items}:{items:Metric[]}) {
  const total=items.reduce((sum,item)=>sum+item.count,0)
  return total>0 ? <div className="metric-list">{items.map(item=><div key={item.key}><div><span>{words(item.key)}</span><strong>{item.count}</strong></div><progress max={total} value={item.count} aria-label={words(item.key)}/></div>)}</div> :
    <Empty icon="chart" title="No data in this scope"/>
}

export function AnalyticsPage({api}:{api:WorkspaceApi}) {
  const [period,setPeriod]=useState('30')
  const remote=useRemote<Analytics>(api,'/analytics?days='+period)
  const a=remote.data
  return <>
    <PageTitle title="Analytics" description="Track request activity, resource inventory, and maintenance workload."
      action={<select aria-label="Reporting period" value={period} onChange={event=>setPeriod(event.target.value)}><option value="7">Last 7 days</option><option value="30">Last 30 days</option><option value="90">Last 90 days</option></select>}/>
    <Content remote={remote}>{a && <>
      <Panel title="Request volume" subtitle="Submissions by day within your authorized scope"><Chart days={a.activity}/></Panel>
      <div className="analytics-grid"><Panel title="Request outcomes" subtitle={'Last '+period+' days'}><Metrics items={a.requests}/></Panel><Panel title="Maintenance queue" subtitle="Current tickets by status"><Metrics items={a.maintenance}/></Panel><Panel title="Resource inventory" subtitle="Current records by status"><Metrics items={a.resources}/></Panel></div>
    </>}</Content>
  </>
}

export function Audit({api}:{api:WorkspaceApi}) {
  const [query,setQuery]=useState('')
  const [kind,setKind]=useState('')
  const [actor,setActor]=useState('')
  const [selected,setSelected]=useState<Event>()
  const remote=useRemote<Event[]>(api,'/audit?q='+encodeURIComponent(query))
  const kinds=[...new Set(remote.data?.map(e=>e.targetKind))].sort()
  const actors=[...new Set([actor,...(remote.data??[]).map(e=>e.actorName??'Service')])].filter(Boolean).sort()
  const items=remote.data?.filter(e=>(!kind||e.targetKind===kind)&&(!actor||(e.actorName??'Service')===actor))
  return <>
    <PageTitle title="Audit history" description="Explore recorded actions within your institution or delegated campuses."/>
    <Panel title="Recorded events" subtitle="Most recent 150 events" action={<div className="toolbar"><SearchField label="Search audit history" value={query} onChange={setQuery}/><select aria-label="Filter by actor" value={actor} onChange={e=>setActor(e.target.value)}><option value="">All actors</option>{actors.map(a=><option key={a}>{a}</option>)}</select><select aria-label="Record type" value={kind} onChange={e=>setKind(e.target.value)}><option value="">All record types</option>{kinds.map(k=><option key={k} value={k}>{words(k)}</option>)}</select></div>}>
      <Content remote={remote}>{items?.length ? <div className="table-scroll"><table><thead><tr><th>Action</th><th>Record</th><th>Actor</th><th>Occurred</th></tr></thead><tbody>{items.map(e=><tr key={e.id}><td><button className="link table-name" onClick={()=>setSelected(e)}>{words(e.action)}</button></td><td>{e.label}</td><td>{e.actorName??'Service'}</td><td>{date(e.occurredAt)}</td></tr>)}</tbody></table></div>:
        <Empty icon="audit" title={query||kind||actor?'No matching events':'No audit events yet'} description="Recorded actions will appear here as activity occurs."/>}</Content>
    </Panel>
    {selected && <Dialog title={words(selected.action)} onClose={()=>setSelected(undefined)}><dl className="facts"><div><dt>Actor</dt><dd>{selected.actorName??'Service'}</dd></div><div><dt>Recorded at</dt><dd>{date(selected.occurredAt)}</dd></div><div><dt>Record</dt><dd>{selected.label}</dd></div><div><dt>Record type</dt><dd>{words(selected.targetKind)}</dd></div><div><dt>Record ID</dt><dd className="break-word">{selected.targetId}</dd></div></dl></Dialog>}
  </>
}

const roleScopes:Record<string,string[]> = {
  FACULTY:['INSTITUTION','CAMPUS','DEPARTMENT'],HOD:['DEPARTMENT'],CAMPUS_ADMIN:['CAMPUS'],
  RESOURCE_MANAGER:['CAMPUS','DEPARTMENT','LABORATORY'],INSTITUTION_ADMIN:['INSTITUTION'],
}
const newStage=():Stage=>({label:'',role:'FACULTY',scope:'INSTITUTION'})

export function Workflows({api,id,navigate}:{api:WorkspaceApi;id?:string;navigate:Navigate}) {
  const remote=useRemote<Definition[]>(api,'/workflows')
  const selected=remote.data?.find(d=>d.id===id)
  return <>
    <PageTitle title="Workflow designer" action={<>
      <a className="button secondary" href="#/graph-workflows">Graph workflows</a>
      <button className="button primary" onClick={()=>navigate('workflows','new')}><Icon name="plus" size={17}/> New workflow</button>
    </>}/>
    <div className="design-layout">
      <Panel title="Workflow library"><Content remote={remote}>{remote.data?.length ? <div className="record-list">{remote.data.map(d=><button key={d.id} className="record-row" aria-current={d.id===id?'true':undefined} onClick={()=>navigate('workflows',d.id)}><span className="row-icon accent"><Icon name="workflows" size={18}/></span><span><strong>{d.name}</strong><small>{d.published?'Published · v'+d.published:'Draft'} · {d.stages.length} stages</small></span><Icon name="chevronRight" size={17}/></button>)}</div> :
        <Empty icon="workflows" title="No workflows yet" description="Create a workflow to define who reviews new requests."/>}</Content></Panel>
      {id==='new' || selected ? <WorkflowEditor key={selected?.id??'new'} api={api} item={selected} reloading={remote.loading} saved={(selectedId)=>{remote.reload();navigate('workflows',selectedId)}} refresh={remote.reload}/> :
        <Panel title="Workflow editor"><Empty icon="workflows" title="Select a workflow" description="Choose a workflow from the library or create a new one."/></Panel>}
    </div>
  </>
}

function WorkflowEditor({api,item,reloading,saved,refresh}:{api:WorkspaceApi;item?:Definition;reloading:boolean;saved:(id:string)=>void;refresh:()=>void}) {
  const departments=useRemote<Department[]>(api,'/workflow-departments')
  const [name,setName]=useState(item?.name??'')
  const [stages,setStages]=useState<Stage[]>(item?.stages??[newStage()])
  const [confirm,setConfirm]=useState(false)
  const [dirty,setDirty]=useState(false)
  const command=useCommand()
  function update(index:number,patch:Partial<Stage>) {
    setStages(prev=>prev.map((stage,i)=>i===index?{...stage,...patch}:stage));setDirty(true)
  }
  function move(index:number,offset:number) {
    const next=[...stages];[next[index],next[index+offset]]=[next[index+offset],next[index]];setStages(next);setDirty(true)
  }
  function save(event:FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const data=new FormData(event.currentTarget)
    void command.run(async()=>{
      const selectedId=await api<string>('/workflows'+(item?'/'+item.id:''),{method:'POST',body:{name,stages,
        departmentId:item?.departmentId??(valueFromDepartment(data)||undefined),version:item?.version}})
      setDirty(false)
      saved(selectedId)
    })
  }
  function valueFromDepartment(data:FormData) { return String(data.get('department')??'') }
  return <Panel title={item?'Edit workflow':'New workflow'} action={item?.published?<Badge state="PUBLISHED"/>:undefined}>
    <form className="form panel-form" onSubmit={save}>
      <label>Workflow name<input value={name} onChange={e=>{setName(e.target.value);setDirty(true)}} required maxLength={160} placeholder="e.g. Laboratory access"/></label>
      <label>Department scope<select name="department" defaultValue={item?.departmentId??''} disabled={!!item || departments.loading}><option value="">Institution-wide</option>{departments.data?.map(d=><option key={d.id} value={d.id}>{d.name} · {d.campusName}</option>)}</select></label>
      {departments.error && <ErrorState message={departments.error} retry={departments.reload}/>}
      <div className="designer"><div className="workflow-endpoint"><Icon name="requests" size={17}/> Request submitted</div>
        {stages.map((stage,i)=><div className="workflow-step" key={i}><header><span className="step-number">{i+1}</span><strong>Review stage</strong><div>
          <button type="button" className="icon-button" aria-label={'Move stage '+(i+1)+' up'} disabled={i===0} onClick={()=>move(i,-1)}><Icon name="chevronUp" size={17}/></button>
          <button type="button" className="icon-button" aria-label={'Move stage '+(i+1)+' down'} disabled={i===stages.length-1} onClick={()=>move(i,1)}><Icon name="chevronDown" size={17}/></button>
          <button type="button" className="icon-button" aria-label={'Remove stage '+(i+1)} disabled={stages.length===1} onClick={()=>{setStages(stages.filter((_,index)=>index!==i));setDirty(true)}}><Icon name="close" size={16}/></button></div></header>
          <label>Stage name<input value={stage.label} onChange={e=>update(i,{label:e.target.value})} required maxLength={100}/></label>
          <div className="input-grid"><label>Reviewer role<select aria-label={'Reviewer role for stage '+(i+1)} value={stage.role} onChange={e=>update(i,{role:e.target.value,scope:roleScopes[e.target.value][0]})}>{Object.keys(roleScopes).map(role=><option key={role} value={role}>{words(role)}</option>)}</select></label>
          <label>Reviewer scope<select aria-label={'Reviewer scope for stage '+(i+1)} value={stage.scope} onChange={e=>update(i,{scope:e.target.value})}>{roleScopes[stage.role]?.map(scope=><option key={scope} value={scope}>{words(scope)}</option>)}</select></label></div>
        </div>)}
        <button type="button" className="button secondary add-stage" disabled={stages.length>=12} onClick={()=>{setStages([...stages,newStage()]);setDirty(true)}}><Icon name="plus" size={16}/> Add review stage</button>
        <div className="workflow-endpoint"><Icon name="check" size={17}/> Reviews complete</div>
      </div>
      {command.error && <ErrorState message={command.error}/>}
      <div className="form-actions"><button className="button secondary" disabled={command.busy || (item!==undefined&&!dirty)}>Save draft</button>
        {item && <button type="button" className="button primary" onClick={()=>setConfirm(true)} disabled={command.busy||dirty||reloading}>Publish version</button>}</div>
    </form>
    {confirm && item && <Dialog title="Publish this workflow?" onClose={()=>setConfirm(false)}><p>New requests will use this version. Existing requests keep the version they started with.</p><div className="form-actions">
      <button className="button secondary" onClick={()=>setConfirm(false)}>Keep as draft</button><button className="button primary" disabled={command.busy} onClick={()=>void command.run(async()=>{await api('/workflows/'+item.id+'/publish',{method:'POST',body:{version:item.version}});setConfirm(false);refresh()})}>{command.busy?'Publishing…':'Publish workflow'}</button></div>
      {command.error && <ErrorState message={command.error}/>}</Dialog>}
  </Panel>
}

export function Settings({api,profile,theme,setTheme,signOut,institution}:{api:WorkspaceApi;profile:Profile;theme:Theme;setTheme:(theme:Theme)=>Promise<void>;signOut:React.ReactNode;institution:string}) {
  const command=useCommand()
  const academic=profile.roles.some(role=>['STUDENT','FACULTY','HOD'].includes(role))
  const modes:[Theme,IconName,string][]=[['SYSTEM','monitor','Use your device preference'],['LIGHT','sun','Light workspace'],['DARK','moon','Dark workspace']]
  return <>
    <PageTitle title="Profile & settings" description={academic?'Manage your details for '+institution+'.':'Manage your workspace appearance and account session.'}/>
    {academic&&<PersonalProfile key={profile.memberId} api={api} profile={profile}/>}
    <div className="settings-grid"><Panel title="Your profile"><div className="profile-detail"><span className="avatar large">{initials(profile.displayName)}</span><div><h3>{profile.displayName}</h3><p>{institution}</p></div></div>
      <div className="profile-roles">{(profile.roles.length?profile.roles:['MEMBER']).map(role=><Badge key={role} state={role}/>)}</div><div className="panel-actions">{signOut}</div></Panel>
      <Panel title="Appearance" subtitle="Choose how CampusOS looks in this institution."><div className="theme-options">{modes.map(([mode,icon,description])=><button disabled={command.busy} aria-pressed={theme===mode} onClick={()=>void command.run(()=>setTheme(mode))} key={mode}><Icon name={icon}/><strong>{words(mode)}</strong><small>{description}</small>{theme===mode && <Icon name="check" size={17}/>}</button>)}</div>{command.error && <ErrorState message={command.error}/>}</Panel></div>
  </>
}
