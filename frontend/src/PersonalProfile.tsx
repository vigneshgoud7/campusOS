import { useState, type FormEvent } from 'react'
import type { components } from './api/schema'
import { useRemote, type Profile, type WorkspaceApi } from './operations'
import { Content, useCommand } from './Planning'
import { Panel, Dialog, ErrorState } from './ui'
import './personal-profile.css'

type Details=components['schemas']['PersonalDetails']
type CollegeProfile=components['schemas']['CollegeProfile']
const path='/profile/details'

export function PersonalProfile({api,profile}:{api:WorkspaceApi;profile:Profile}) {
  const remote=useRemote<CollegeProfile>(api,path)
  const [editing,setEditing]=useState<Details>()
  const [saved,setSaved]=useState(false)
  const faculty=profile.roles.includes('FACULTY')
  const student=profile.roles.includes('STUDENT')
  const record=remote.data
  const details=record?.details
  return <Content remote={remote}>
    {record&&details&&<>
      {saved&&<p role="status" className="inline-info">Profile saved.</p>}
      <div className="profile-columns">
        <Panel title="Personal details" subtitle="Private to your account at this college."
          action={<button className="button primary compact" onClick={()=>{setSaved(false);setEditing(details)}}>Edit profile</button>}>
          <dl className="profile-fields">
            <dt>Preferred name</dt><dd>{details.preferredName||profile.displayName}</dd>
            <dt>Contact email</dt><dd>{details.contactEmail||'Not added'}</dd>
            <dt>Phone</dt><dd>{details.phone||'Not added'}</dd>
            <dt>Academic interests</dt><dd>{details.interests||'Not added'}</dd>
          </dl>
          {faculty&&<div className="profile-office">
            <strong>Office hours</strong>
            <p>{[details.officeHours,details.office].filter(Boolean).join(' · ')||'Not added'}</p>
            <small>{details.shareWithClasses?'Visible to enrolled students in Subjects.':'Only visible to you.'}</small>
          </div>}
        </Panel>
        <Panel title="College record" subtitle="Contact your college to correct these details.">
          <dl className="profile-fields">
            <dt>Registered name</dt><dd>{profile.displayName}</dd>
            {record.collegeId&&<><dt>College ID</dt><dd>{record.collegeId}</dd></>}
            <dt>Campus</dt><dd>{record.campus||'Not assigned'}</dd>
            <dt>Departments</dt><dd>{record.departments?.join(', ')||'Not assigned'}</dd>
            {student&&!record.sections?.length&&<><dt>Section</dt><dd>Awaiting enrolment</dd></>}
          </dl>
          {record.sections?.map((s,i)=><div className="profile-office" key={i}>
            <strong>{s.section}</strong><p>{s.academicYear} · Semester {s.semester}</p>
            <small>Class advisor · {s.advisor||'Not assigned'}</small>
          </div>)}
          <div className="panel-actions">
            <a href="#/subjects" className="button secondary compact">Subjects</a>
            <a href="#/timetable" className="button secondary compact">Timetable</a>
          </div>
        </Panel>
      </div>
    </>}
    {editing&&<EditProfile api={api} initial={editing} faculty={faculty}
      close={()=>{setEditing(undefined);remote.reload()}}
      saved={()=>{setEditing(undefined);setSaved(true);remote.reload()}}/>}
  </Content>
}

function EditProfile({api,initial,faculty,close,saved}:{api:WorkspaceApi;initial:Details;faculty:boolean;close:()=>void;saved:()=>void}) {
  const command=useCommand()
  const [share,setShare]=useState(initial.shareWithClasses??false)
  function submit(e:FormEvent<HTMLFormElement>) {
    e.preventDefault()
    const form=new FormData(e.currentTarget)
    const field=(name:string)=>String(form.get(name)??'').trim()
    const body:Details={revision:initial.revision,preferredName:field('preferredName'),contactEmail:field('contactEmail'),
      phone:field('phone'),interests:field('interests'),office:field('office'),officeHours:field('officeHours'),
      shareWithClasses:faculty&&share}
    void command.run(async()=>{await api(path,{method:'PUT',body});saved()})
  }
  return <Dialog title="Edit profile" onClose={()=>{if(!command.busy)close()}}>
    <form className="form" onSubmit={submit}>
      <p className="field-hint">These optional details are private. They won’t change your registered name or sign-in email. Clear a field to remove it.</p>
      <label>Preferred name<input name="preferredName" autoComplete="nickname" maxLength={80} defaultValue={initial.preferredName}/></label>
      <div className="input-grid">
        <label>Contact email<input type="email" autoComplete="email" name="contactEmail" maxLength={254} defaultValue={initial.contactEmail}/></label>
        <label>Phone<input type="tel" autoComplete="tel" name="phone" maxLength={32} defaultValue={initial.phone}/></label>
      </div>
      <label>Academic interests<input name="interests" maxLength={300} defaultValue={initial.interests} placeholder="e.g. Databases, distributed systems"/></label>
      {faculty&&<>
        <strong className="profile-divider">Student consultations</strong>
        <label>Office location<input name="office" maxLength={100} defaultValue={initial.office} placeholder="e.g. Block B, Room 204"/></label>
        <label>Office hours<input name="officeHours" maxLength={180} required={share} defaultValue={initial.officeHours} placeholder="e.g. Mon and Wed, 2–3 pm"/></label>
        <label className="checkbox"><input type="checkbox" checked={share} onChange={e=>setShare(e.target.checked)}/>
          Show office location and hours to students enrolled in my subjects</label>
      </>}
      {command.error&&<ErrorState message={command.error}/>}
      <div className="form-actions"><button type="button" disabled={command.busy} className="button secondary" onClick={close}>Cancel</button>
        <button className="button primary" disabled={command.busy}>{command.busy?'Saving…':'Save changes'}</button></div>
    </form>
  </Dialog>
}
