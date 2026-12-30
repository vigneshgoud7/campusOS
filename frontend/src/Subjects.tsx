import { useState, type FormEvent } from 'react'
import { useRemote, value, type WorkspaceApi } from './operations'
import { Content, useCommand } from './Planning'
import { Dialog, Empty, ErrorState, PageTitle, Panel } from './ui'
import './subjects.css'

type Option={id:string;name:string}
type Department=Option & {campus:string}
type Subject={id:string;departmentId:string;department:string;code:string;title:string;academicYear:string;semester:number;
  section:string;facultyId:string;faculty:string;revision:number;editable:boolean;teaching:boolean;office?:string;officeHours?:string}
type Directory={departments:Department[];subjects:Subject[]}
type Options={sections:Option[];faculty:Option[]}
type Editor={mode:'add'}|{mode:'change'|'archive';subject:Subject}

export function Subjects({api}:{api:WorkspaceApi}) {
  const directory=useRemote<Directory>(api,'/subjects',30000)
  const [editor,setEditor]=useState<Editor>()
  const [roster,setRoster]=useState<Subject>()
  const [query,setQuery]=useState('')
  const [notice,setNotice]=useState('')
  const [mine,setMine]=useState(false)
  const departments=directory.data?.departments??[]
  const subjects=directory.error?[]:directory.data?.subjects??[]
  const head=departments.length>0
  const visible=subjects.filter(s=>(!mine||s.teaching)&&
    [s.code,s.title,s.faculty,s.department,s.section].join(' ').toLowerCase().includes(query.trim().toLowerCase()))
  return <>
    <PageTitle title="Subjects" description={head?'Manage who teaches each section this semester.':'Your current subjects, sections and instructors.'}
      action={head&&<button className="button primary" onClick={()=>setEditor({mode:'add'})}>Allocate subject</button>}/>
    {notice&&<p className="inline-info" role="status">{notice}</p>}
    <Content remote={directory}>
      {subjects.length>0&&<section className="panel subject-tools">
        <input type="search" aria-label="Search subjects" placeholder="Search subject, section or faculty" value={query} onChange={e=>setQuery(e.target.value)}/>
        {head&&<label className="checkbox"><input type="checkbox" checked={mine} onChange={e=>setMine(e.target.checked)}/>Only subjects I teach</label>}
      </section>}
      {!visible.length?<section className="panel"><Empty icon="workflows" title={subjects.length?'No matching subjects':'No subjects yet'}
        description={subjects.length?'Clear the search or filters.':head?'Allocate a subject to a section and choose who will teach it.':'Check your section or teaching allocation with your department head.'}/></section>:
        <Panel title="Current semester" subtitle={visible.length+' '+(visible.length===1?'subject':'subjects')}>
          {visible.map(s=><article className="subject-row" key={s.id}>
            <div><strong>{s.code} · {s.title}</strong><small>{s.department} · {s.section}</small>
              <small>{s.academicYear} · Semester {s.semester} · {s.faculty}</small>
              {s.officeHours&&<small>Office hours · {s.officeHours}{s.office&&' · '+s.office}</small>}</div>
            {(s.editable||s.teaching)&&<div className="subject-actions">
              <button className="button secondary compact" onClick={()=>setRoster(s)}>Class list</button>
              {s.editable&&<>
                <button className="button secondary compact" onClick={()=>setEditor({mode:'change',subject:s})}>Change faculty</button>
                <button className="button secondary compact" onClick={()=>setEditor({mode:'archive',subject:s})}>Archive</button>
              </>}
            </div>}
          </article>)}
        </Panel>}
    </Content>
    {editor&&<Allocation api={api} departments={departments} editor={editor} close={()=>setEditor(undefined)}
      saved={message=>{setEditor(undefined);setQuery('');setMine(false);setNotice(message);directory.reload()}}/>}
    {roster&&subjects.some(s=>s.id===roster.id&&(s.teaching||s.editable))&&
      <Roster api={api} subject={roster} close={()=>setRoster(undefined)}/>}
  </>
}

function Roster({api,subject,close}:{api:WorkspaceApi;subject:Subject;close:()=>void}) {
  const names=useRemote<string[]>(api,'/subjects/'+subject.id+'/roster',15000)
  const [query,setQuery]=useState('')
  const matches=names.data?.filter(name=>name.toLowerCase().includes(query.trim().toLowerCase()))??[]
  return <Dialog title="Class list" onClose={close}>
    <div className="form"><strong>{subject.code} · {subject.title}</strong><span>{subject.section}</span>
      <Content remote={names.error?{...names,data:undefined}:names}>
        <label>Find a student<input type="search" value={query} onChange={e=>setQuery(e.target.value)}/></label>
        <small>{matches.length} of {names.data?.length} enrolled students</small>
        <ol>{matches.map((name,i)=><li key={i}>{name}</li>)}</ol>
      </Content>
    </div>
  </Dialog>
}

function Allocation({api,departments,editor,close,saved}:{api:WorkspaceApi;departments:Department[];editor:Editor;
  close:()=>void;saved:(message:string)=>void}) {
  const current=editor.mode==='add'?undefined:editor.subject
  const archive=editor.mode==='archive'
  const [dept,setDept]=useState(current?.departmentId??departments[0]?.id)
  const options=useRemote<Options>(api,!archive&&dept?'/timetable/options?departmentId='+dept:null)
  const command=useCommand()
  const title=archive?'Archive subject':current?'Change faculty':'Allocate subject'
  function submit(e:FormEvent<HTMLFormElement>){
    e.preventDefault()
    const data=new FormData(e.currentTarget)
    void command.run(async()=>{
      const facultyId=archive?undefined:value(data,'faculty')
      if(current) await api('/subjects/'+current.id,{method:'POST',body:{revision:current.revision,facultyId,archive}})
      else await api('/subjects',{method:'POST',body:{departmentId:dept,sectionId:value(data,'section'),
        code:value(data,'code'),title:value(data,'title'),facultyId}})
      saved(archive?'Subject archived.':current?'Faculty updated.':'Subject allocated.')
    })
  }
  const choices=options.data?.faculty.filter(f=>f.id!==current?.facultyId)??[]
  return <Dialog title={title} onClose={close}>
    <form className="form" onSubmit={submit}>
      {current?<><strong>{current.code} · {current.title}</strong><span>{current.section} · {current.faculty}</span>
        <p className="inline-info">{archive?'This removes the subject from current lists.':'The new instructor will get access to the class list.'} Existing timetable sessions stay unchanged.</p></>:
        <><label>Department<select value={dept} onChange={e=>setDept(e.target.value)}>
          {departments.map(d=><option key={d.id} value={d.id}>{d.name} · {d.campus}</option>)}</select></label>
          <div className="input-grid"><label>Subject code<input name="code" required maxLength={24} placeholder="CS301"/></label>
          <label>Subject name<input name="title" required maxLength={120} placeholder="Database systems"/></label></div></>}
      {!archive&&<Content remote={options}>{options.data&&<div className="form" key={dept}>
        {!current&&<label>Section<select aria-label="Section" name="section" required defaultValue="">
          <option value="">Choose section</option>{options.data.sections.map(s=><option key={s.id} value={s.id}>{s.name}</option>)}</select></label>}
        <label>Faculty<select aria-label="Faculty" name="faculty" required defaultValue=""><option value="">Choose instructor</option>
          {choices.map(f=><option key={f.id} value={f.id}>{f.name}</option>)}</select></label>
        {!options.data.sections.length&&<p>Create a section in Academics first.</p>}
        {!choices.length&&<p>No eligible instructor available. Check department faculty roles.</p>}
        {!current&&<p className="field-hint">Uses the section’s current semester. Students see the subject immediately. Schedule class times separately in Timetable.</p>}
      </div>}</Content>}
      {command.error&&<ErrorState message={command.error}/>}
      <div className="form-actions"><button type="button" className="button secondary" onClick={close}>Back</button>
        <button className="button primary" disabled={command.busy||(!archive&&(!choices.length||!options.data?.sections.length))}>{title}</button></div>
    </form>
  </Dialog>
}
