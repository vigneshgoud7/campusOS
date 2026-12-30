import { useState } from 'react'
import { useRemote, type WorkspaceApi } from './operations'
import { Content, useCommand } from './Planning'
import { Dialog, ErrorState, Panel } from './ui'
import './attendance.css'

type Total={id:string;code:string;title:string;attended:number;conducted:number;semester:number;academicYear:string}
type Pupil={id:string;name:string;collegeId:string;present?:boolean|null}
type Sheet={revision:number;submitted:boolean;locked:boolean;pupils:Pupil[]}
const percentage=(a:number,n:number)=>Number((100*a/n).toFixed(1))+'%'

export function AttendanceSummary({api}:{api:WorkspaceApi}){
  const remote=useRemote<Total[]>(api,'/attendance',30000)
  const totals=remote.data??[]
  const attended=totals.reduce((sum,t)=>sum+t.attended,0)
  const conducted=totals.reduce((sum,t)=>sum+t.conducted,0)
  return <Panel title="My attendance" subtitle="Current semester · Submitted classes and practicals">
    <Content remote={remote.error?{...remote,data:undefined}:remote}>
      {conducted?<div className="attendance-summary">
        <div><strong>Overall attendance</strong><span>{attended} of {conducted} sessions</span>
          <strong>{percentage(attended,conducted)}</strong></div>
        {totals.map(t=><div key={t.id}><span>{t.code} · {t.title}</span><span>{t.attended} of {t.conducted}</span>
          <strong>{percentage(t.attended,t.conducted)}</strong></div>)}
      </div>:<p className="attendance-empty">Your percentages will appear when faculty submit attendance.</p>}
    </Content>
  </Panel>
}

type Props={api:WorkspaceApi;id:string;title:string;subtitle:string;close:()=>void;saved:(message:string)=>void}
export function AttendanceDialog(props:Props){
  const sheet=useRemote<Sheet>(props.api,'/timetable/'+props.id+'/attendance')
  return <Dialog title="Class attendance" onClose={props.close} wide>
    <strong>{props.title}</strong><p className="field-hint">{props.subtitle}</p>
    <Content remote={sheet}>{sheet.data&&<Register {...props} sheet={sheet.data}/>}</Content>
  </Dialog>
}

function Register({sheet,api,id,saved,close}:Props&{sheet:Sheet}){
  const [pupils,setPupils]=useState(sheet.pupils)
  const [search,setSearch]=useState('')
  const command=useCommand()
  const visible=pupils.filter(p=>(p.name+' '+p.collegeId).toLowerCase().includes(search.trim().toLowerCase()))
  const present=pupils.filter(p=>p.present===true).length
  const absent=pupils.filter(p=>p.present===false).length
  const remaining=pupils.length-present-absent
  const save=(submit:boolean)=>void command.run(async()=>{
    const marks=pupils.map(p=>({id:p.id,present:p.present??null}))
    await api('/timetable/'+id+'/attendance',{method:'PUT',body:{revision:sheet.revision,submit,marks}})
    saved(submit?'Attendance submitted.':'Attendance draft saved.')
  })
  if(!pupils.length)return <p className="inline-info">No eligible students were enrolled when this class started.</p>
  return <div className="form register">
    {sheet.submitted&&<p className="inline-info">{sheet.locked?'This register is locked.':'Submitted. Corrections are available for 24 hours after the first submission.'}</p>}
    <label>Find a student<input type="search" placeholder="Name or college ID" value={search} onChange={e=>setSearch(e.target.value)}/></label>
    <div className="register-line"><strong aria-live="polite">{present} present · {absent} absent · {remaining} unmarked</strong>
      {!sheet.locked&&remaining>0&&!search&&<button className="button secondary compact" disabled={command.busy}
        onClick={()=>setPupils(pupils.map(p=>({...p,present:p.present??true})))}>{remaining===pupils.length?'Mark all present':'Mark remaining present'}</button>}</div>
    <div className="register-list">
      {visible.map(p=><div className="register-line" key={p.id} role="group" aria-label={p.name}>
        <div>{p.name}{p.collegeId&&<small> · {p.collegeId}</small>}</div>
        <div>{[true,false].map(v=><button key={String(v)} disabled={command.busy||sheet.locked}
          className={'button compact '+(p.present===v?'primary':'secondary')} aria-pressed={p.present===v}
          onClick={()=>setPupils(pupils.map(x=>x.id===p.id?{...x,present:v}:x))}>{v?'Present':'Absent'}</button>)}</div>
      </div>)}
      {!visible.length&&<p>No matching students.</p>}
    </div>
    {command.error&&<ErrorState message={command.error}/>}
    <div className="form-actions">
      <button className="button secondary" disabled={command.busy} onClick={close}>Close</button>
      {!sheet.submitted&&<button className="button secondary" disabled={command.busy} onClick={()=>save(false)}>Save draft</button>}
      {!sheet.locked&&<button className="button primary" disabled={command.busy||remaining>0} onClick={()=>save(true)}>
        {sheet.submitted?'Save corrections':'Submit attendance'}</button>}
    </div>
  </div>
}
