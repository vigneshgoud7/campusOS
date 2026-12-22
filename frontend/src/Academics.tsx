import { useEffect, useState, type FormEvent } from 'react'
import { Icon, type IconName } from './ui'
import './academics.css'
import createClient from 'openapi-fetch'
import type { components, paths } from './api/schema'

type Model = components['schemas']
type Unit = Model['AcademicUnit']
type Level = NonNullable<Unit['kind']>
type Props = {tenant:string; csrf:string; directory:Model['Directory']}
const api = createClient<paths>()
const levels: Level[] = ['PROGRAMME','BRANCH','BATCH','SECTION']
const labels = {PROGRAMME:'Programme', BRANCH:'Branch', BATCH:'Batch', SECTION:'Section'}
const tasks = ['Programmes','Student assignments','Department settings','Booking policies'] as const
type Task = typeof tasks[number]
const icons: Record<Task,IconName> = {'Programmes':'workflows','Student assignments':'administration','Department settings':'settings','Booking policies':'calendar'}
const plural = {PROGRAMME:'Programmes',BRANCH:'Branches',BATCH:'Batches',SECTION:'Sections'}
const examples = {PROGRAMME:'B.Tech',BRANCH:'Computer Science',BATCH:'2026–2030',SECTION:'A'}
const field = (data: FormData, name:string) => String(data.get(name) ?? '').trim()

export default function Academics(props: Props) {
  const units = props.directory.units ?? []
  const departments = units.filter(u=>u.kind==='DEPARTMENT')
  const [selected,setSelected] = useState('')
  const department = departments.find(d=>d.id===selected)?.id ?? departments[0]?.id
  if (!department) return <p>Add a campus and department in Organization to start academic setup.</p>
  return <div className="academic">
    <div className="academic-top"><h3>Academics</h3>
    <label>Academic department<select value={department} onChange={e=>setSelected(e.target.value)}>
      {departments.map(d=><option key={d.id} value={d.id}>{d.name} · {units.find(c=>c.id===d.campusId)?.name}</option>)}
    </select></label></div>
    <Department key={props.tenant+department} {...props} department={department}/>
  </div>
}

function Department({tenant,csrf,directory,department}:Props & {department:string}) {
  const [plan,setPlan] = useState<Model['AcademicPlan']>()
  const [version,reload] = useState(0)
  const [busy,setBusy] = useState(false)
  const [error,setError] = useState('')
  const [message,setMessage] = useState('')
  const [edit,setEdit] = useState<Unit>()
  const [task,setTask] = useState<Task>('Programmes')
  const [parentId,setParentId] = useState<string>()
  const [savedName,setSavedName] = useState('')
  const menu = directory.institutionWide ? tasks : tasks.slice(0,2)
  function open(next:Task, parent?:string) {
    setTask(next); setParentId(parent); setSavedName(''); setEdit(undefined); setError(''); setMessage('')
  }
  const [venue,setVenue] = useState('')
  const [student,setStudent] = useState('')
  const params = {header:{'X-Institution-Id':tenant},path:{department}}
  const headers = {'X-CSRF-TOKEN':csrf}
  useEffect(()=>{
    const controller = new AbortController()
    api.GET('/api/v1/admin/academics/{department}',{params:{header:{'X-Institution-Id':tenant},path:{department}},signal:controller.signal})
      .then(result=>{
        if (!result.data) throw new Error()
        if (!controller.signal.aborted) setPlan(result.data)
      }).catch(()=>{if(!controller.signal.aborted) setError('Could not load academic data. Refresh and check your permissions.')})
    return ()=>controller.abort()
  },[tenant,department,version])
  async function save(command:()=>Promise<{response:Response;error?:unknown}>,success:string) {
    setBusy(true); setError(''); setMessage('')
    try {
      const result = await command()
      if (!result.response.ok) throw new Error((result.error as {detail?:string})?.detail ?? 'Check your permissions and selections.')
      setEdit(undefined); setMessage(success); setPlan(undefined); reload(v=>v+1)
    } catch(e) { setError(e instanceof Error ? e.message : 'Could not save change.') }
    finally { setBusy(false) }
  }
  if (!plan) return error ? <p role="alert">{error}</p> : <p>Loading academic data…</p>
  const settings = plan.settings
  const units = plan.units ?? []
  const members = directory.members ?? []
  const people = (role:string) => members.filter(m=>m.status==='ACTIVE' && (!m.validUntil || Date.parse(m.validUntil)>Date.now())
    && directory.grants?.some(g=>g.membershipId===m.id && g.roleCode===role && g.scopeId===department && g.scopeKind==='DEPARTMENT'))
  const memberOptions = (role:string,current?:string) => {
    const eligible = people(role)
    return <>
      {current && !eligible.some(m=>m.id===current) && <option disabled value={current}>Assignment unavailable — choose a replacement</option>}
      {eligible.map(m=><option key={m.id} value={m.id}>{m.displayName}</option>)}
    </>
  }
  function path(unit:Unit):string {
    const parent = units.find(p=>p.id===unit.parentId)
    return (parent ? path(parent)+' / ' : '')+unit.name
  }
  const parent = units.find(u=>u.id===parentId)
  const kind = levels[parent?.kind ? levels.indexOf(parent.kind)+1 : 0]
  const children = units.filter(u=>(u.parentId ?? undefined)===parentId).sort((a,b)=>
    Number(b.name===savedName)-Number(a.name===savedName) || a.name!.localeCompare(b.name!))
  const trail:Unit[] = []
  for (let node=parent; node; node=units.find(u=>u.id===node?.parentId)) trail.unshift(node)
  const next = levels[levels.indexOf(kind)+1]
  const name = labels[kind].toLowerCase()
  const resource = plan.venues?.find(r=>r.id===venue)
  const enrolment = plan.enrolments?.find(e=>e.studentId===student)
  function saveUnit(event:FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const data = new FormData(event.currentTarget)
    const body = {id:edit?.id,kind,name:field(data,'name'),parentId,
      academicYear:field(data,'year') || undefined,semester:Number(field(data,'semester')) || undefined,
      advisorId:field(data,'advisor') || undefined}
    setMessage('')
    if (!body.name) { setError('Enter a '+name+' name.'); return }
    if (children.some(u=>u.id!==edit?.id && u.name?.toLowerCase()===body.name.toLowerCase())) {
      setError('This '+name+' already exists. Choose it below or enter another name.')
      return
    }
    setSavedName(body.name)
    void save(()=>api.POST('/api/v1/admin/academics/{department}/units',{params,headers,body}), body.name+(edit?' updated.':' created.'))
  }
  const routeSelect = (name:string,label:string,current?:string) => <label>{label}
    <select name={name} defaultValue={current ?? ''} required={name==='defaultId'}>
      <option value="">{name==='defaultId'?'Choose workflow':'Use default workflow'}</option>
      {plan.workflows?.map(w=><option key={w.id} value={w.id}>{w.name}</option>)}
    </select>
  </label>
  return <div className="academic-layout">
    <label className="academic-picker">Manage
      <select value={task} disabled={busy} onChange={e=>open(e.target.value as Task)}>
        {menu.map(item=><option key={item}>{item}</option>)}
      </select>
    </label>
    <div className="academic-menu" role="group" aria-label="Academic tasks">
      {menu.map(item=><button key={item} disabled={busy} aria-pressed={item===task} onClick={()=>open(item)}>
        <Icon name={icons[item]} size={17}/>{item}
      </button>)}
    </div>
    <div className="academic-content">
      {error && <p role="alert">{error}</p>}
      {message && <p role="status">{message}</p>}
      {task==='Programmes' && <>
        {parent && <div className="academic-trail">
          <button onClick={()=>open('Programmes')} disabled={busy}>Programmes</button>
          {trail.map(u=><span key={u.id}> / {u===parent?u.name:
            <button disabled={busy} onClick={()=>open('Programmes',u.id)}>{u.name}</button>}</span>)}
        </div>}
        <form key={edit?.id ?? parentId ?? 'root'} onSubmit={saveUnit}>
          <fieldset disabled={busy}>
            <legend>{edit?'Edit':'Add'} {name}</legend>
            {!parent && !edit && <p>Enter the degree or qualification offered by this department. You can add branches after saving.</p>}
            <div className="academic-entry">
              <label>{labels[kind]} name<input name="name" required maxLength={100} placeholder={'e.g. '+examples[kind]} defaultValue={edit?.name}/></label>
              {kind==='BATCH' && <>
                <label>Academic year<input name="year" required maxLength={30} placeholder="e.g. 2026–27" defaultValue={edit?.academicYear}/></label>
                <label>Current semester<input type="number" name="semester" required min={1} max={40} defaultValue={edit?.semester}/></label>
              </>}
              {kind==='SECTION' && <label>Faculty advisor<select name="advisor" defaultValue={edit?.advisorId ?? ''}>
                <option value="">Any eligible faculty</option>{memberOptions('FACULTY',edit?.advisorId)}</select></label>}
              <div className="academic-actions">
                <button>{!edit && <Icon name="plus" size={16}/>}{edit?'Save':'Create'} {name}</button>
                {edit && <button className="secondary" type="button" onClick={()=>{setEdit(undefined);setError('')}}>Cancel</button>}
              </div>
            </div>
          </fieldset>
        </form>
        <h4>{plural[kind]} ({children.length})</h4>
        {!children.length && <p>No {plural[kind].toLowerCase()} added yet.</p>}
        {children.map(u=>{
          const count=units.filter(c=>c.parentId===u.id).length
          return <div key={u.id} className="academic-row" ref={node=>{
            if (node && message && u.name===savedName) node.scrollIntoView({block:'nearest'})
          }}>
            <div><strong>{u.name}</strong>
              <p>{next && (count===1?'1 '+labels[next].toLowerCase():count+' '+plural[next].toLowerCase())}
                {u.semester && ' · '+u.academicYear+' · Semester '+u.semester}
                {kind==='SECTION' && (u.advisorId?'Advisor · '+(members.find(m=>m.id===u.advisorId)?.displayName ?? 'Unavailable'):'Any eligible faculty')}
              </p>
            </div>
            <div className="academic-actions">
              <button className="secondary" disabled={busy} aria-label={'Edit '+u.name} onClick={()=>{
                setEdit(u);setError('');setMessage('')
                requestAnimationFrame(()=>document.querySelector<HTMLInputElement>('.academic-entry input')?.focus())
              }}>Edit</button>
              {next && <button disabled={busy} onClick={()=>open('Programmes',u.id)}>
                {count? 'View '+plural[next].toLowerCase():'Add '+labels[next].toLowerCase()} <Icon name="arrow" size={15}/>
              </button>}
            </div>
          </div>
        })}
      </>}
    {task==='Department settings' && directory.institutionWide && <form onSubmit={event=>{
      event.preventDefault()
      const data = new FormData(event.currentTarget)
      const body = {code:field(data,'code'),hodId:field(data,'hod') || undefined,active:data.has('active')}
      void save(()=>api.POST('/api/v1/admin/academics/{department}/settings',{params,headers,body}),'Department settings saved.')
    }}><fieldset disabled={busy}><legend>Department settings</legend>
      <label>Department code<input name="code" required maxLength={24} defaultValue={settings?.code}/></label>
      <label>Designated HOD<select name="hod" defaultValue={settings?.hodId ?? ''}><option value="">Any eligible HOD</option>{memberOptions('HOD',settings?.hodId)}</select></label>
      <label><input type="checkbox" name="active" defaultChecked={settings?.active}/> Accept new workspace requests</label>
      <button>Save department settings</button>
    </fieldset></form>}
    {task==='Student assignments' && <>
    {!units.some(u=>u.kind==='SECTION') && <p>Add a section under Programmes before assigning students.</p>}
    {!people('STUDENT').length && <p>Use Role grants to assign students to this department.</p>}
    <form onSubmit={event=>{
      event.preventDefault()
      const sectionId = field(new FormData(event.currentTarget),'section') || undefined
      void save(()=>api.POST('/api/v1/admin/academics/{department}/enrolments',{params,headers,body:{studentId:student,sectionId}}),'Student assignment saved.')
    }}><fieldset disabled={busy}><legend>Student assignment</legend>
      <label>Department student<select required value={student} onChange={e=>setStudent(e.target.value)}>
        <option value="">Choose student</option>{memberOptions('STUDENT')}</select></label>
      <label>Assigned section<select key={student} name="section" defaultValue={enrolment?.sectionId ?? ''}>
        <option value="">No section</option>{units.filter(u=>u.kind==='SECTION').map(u=><option key={u.id} value={u.id}>{path(u)}</option>)}
      </select></label><button>Save student assignment</button>
    </fieldset></form>
    <ul className="directory">{plan.enrolments?.map(e=>{
      const section = units.find(u=>u.id===e.sectionId)
      return <li key={e.studentId}>{members.find(m=>m.id===e.studentId)?.displayName ?? 'Unavailable member'} · {section && path(section)}</li>
    })}</ul>
    </>}
    {task==='Booking policies' && directory.institutionWide && <form onSubmit={event=>{
      event.preventDefault()
      if (!resource) return
      const data = new FormData(event.currentTarget)
      const body = {resourceId:venue,revision:resource.revision,defaultId:field(data,'defaultId'),
        facultyId:field(data,'facultyId')||undefined,hodId:field(data,'hodId')||undefined,adminId:field(data,'adminId')||undefined}
      void save(()=>api.POST('/api/v1/admin/academics/{department}/routes',{params,headers,body}),'Booking policy saved.')
    }}><fieldset disabled={busy}><legend>Department booking policy</legend>
      <p>Publish workflows in Workflow designer. Select a department resource or assign an unconfigured campus resource to this department.</p>
      <label>Booking resource<select value={venue} required onChange={e=>setVenue(e.target.value)}>
        <option value="">Choose resource</option>{plan.venues?.map(r=><option key={r.id} value={r.id}>{r.name}{!r.departmentId?' · Unassigned':''}</option>)}
      </select></label>
      {resource && <div key={venue}>
        {!resource.departmentId && <label><input type="checkbox" required/> Assign this resource to the selected department</label>}
        {routeSelect('defaultId','Default workflow',resource.defaultId)}
        {routeSelect('facultyId','Faculty workflow',resource.facultyId)}
        {routeSelect('hodId','HOD workflow',resource.hodId)}
        {routeSelect('adminId','Campus admin workflow',resource.adminId)}
        <button>Save booking policy</button>
      </div>}
    </fieldset></form>}
    </div>
  </div>
}
