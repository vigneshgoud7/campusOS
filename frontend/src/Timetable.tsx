import { useState, type FormEvent } from 'react'
import { date, useRemote, value, words, type WorkspaceApi } from './operations'
import { Content, useCommand } from './Planning'
import { Dialog, Empty, ErrorState, Icon, PageTitle, Panel } from './ui'
import './timetable.css'
import { AttendanceDialog } from './Attendance'

type Option = {id:string; name:string}
type Department = Option & {campus:string;zone:string}
type Options = {sections:Option[];faculty:Option[];rooms:Option[];subjects:{id:string;title:string;sectionId:string;facultyId:string}[]}
type Lesson = {id:string;attendance?:string;departmentId:string;department:string;campus:string;zone:string;section:string;sectionId:string;
  faculty:string;facultyId:string;room:string;course:string;kind:string;startAt:string;endAt:string;disrupted:boolean;editable:boolean}
type Week = {lessons:Lesson[];departments:Department[]}

const dayKey=(instant:string,zone?:string)=>new Intl.DateTimeFormat('sv-SE',{timeZone:zone}).format(new Date(instant))
const dayDate=(day:string)=>new Date(day+'T12:00:00Z')
const shift=(day:string,n:number)=>new Date(+dayDate(day)+n*86400000).toISOString().slice(0,10)
const monday=(day:string)=>shift(day,-((dayDate(day).getUTCDay()+6)%7))
const short=(day:string)=>date(dayDate(day).toISOString(),{day:'numeric',month:'short',timeZone:'UTC'})
const clock=(instant:string,zone:string)=>date(instant,{hour:'numeric',minute:'2-digit',timeZone:zone})
const formatLesson=(lesson:Lesson)=>clock(lesson.startAt,lesson.zone)+' – '+clock(lesson.endAt,lesson.zone)

export function Timetable({api}:{api:WorkspaceApi}) {
  const today=dayKey(new Date().toISOString())
  const [start,setStart]=useState(()=>monday(today))
  const [filter,setFilter]=useState('')
  const [section,setSection]=useState('')
  const [editor,setEditor]=useState(false)
  const [cancel,setCancel]=useState<Lesson>()
  const [register,setRegister]=useState<Lesson>()
  const [notice,setNotice]=useState('')
  const week=useRemote<Week>(api,'/timetable?start='+start,30000)
  const managers=week.data?.departments??[]
  const all=week.data?.lessons??[]
  const sections=new Map(all.filter(l=>!filter||l.departmentId===filter).map(l=>[l.sectionId,l.section]))
  const lessons=all.filter(l=>(!filter||l.departmentId===filter)&&(!section||l.sectionId===section))
  const selectWeek=(day:string)=>{setStart(monday(day));setSection('');setNotice('')}
  return <>
    <PageTitle title="Timetable" description="Classes, practicals and examinations in each campus’s local time."
      action={managers.length>0 && <button className="button primary" onClick={()=>setEditor(true)}><Icon name="plus" size={18}/> Schedule class</button>}/>
    <section className="panel week-tools" aria-label="Week controls">
      <div className="toolbar">
        <button className="icon-button" aria-label="Previous week" onClick={()=>selectWeek(shift(start,-7))}><Icon name="chevronLeft"/></button>
        <strong>{short(start)} – {short(shift(start,6))} {shift(start,6).slice(0,4)}</strong>
        <button className="icon-button" aria-label="Next week" onClick={()=>selectWeek(shift(start,7))}><Icon name="chevronRight"/></button>
        <button className="button secondary compact" onClick={()=>selectWeek(today)}>Today</button>
      </div>
      <div className="toolbar">
        <input type="date" aria-label="Jump to date" value={start} onChange={e=>{if(e.target.value)selectWeek(e.target.value)}}/>
        {managers.length>0 && <select aria-label="Filter department" value={filter} onChange={e=>{setFilter(e.target.value);setSection('')}}>
          <option value="">All departments</option>{managers.map(d=><option key={d.id} value={d.id}>{d.name} · {d.campus}</option>)}</select>}
        {(sections.size>1||section) && <select aria-label="Filter section" value={section} onChange={e=>setSection(e.target.value)}>
          <option value="">All sections</option>{Array.from(sections).map(([id,name])=><option key={id} value={id}>{name}</option>)}</select>}
      </div>
    </section>
    {notice && <p className="inline-info" role="status">{notice}</p>}
    <Content remote={week}>
      {lessons.length===0 ? <section className="panel"><Empty icon="calendar" title="No classes this week"
        description={managers.length?'Schedule a class or choose a different week.':'Check another week or ask your department to verify your section or teaching assignment.'}/></section> :
      Array.from({length:7},(_,i)=>{
        const day=shift(start,i)
        const items=lessons.filter(l=>dayKey(l.startAt,l.zone)===day)
        if (!items.length) return null
        return <Panel key={day} title={date(dayDate(day).toISOString(),{weekday:'long',day:'numeric',month:'long',timeZone:'UTC'})}
          subtitle={items.length+(items.length===1?' session':' sessions')}>
          {items.map(l=><article key={l.id} className="lesson">
            <div><strong>{formatLesson(l)}</strong><small>{l.zone}</small></div>
            <div><strong>{l.course}</strong><small>{words(l.kind)} · {l.section}</small></div>
            <div><strong>{l.room}</strong><small>{l.faculty} · {l.campus}</small></div>
            {l.disrupted && <span className="lesson-warning">Venue unavailable · contact department</span>}
            {l.attendance&&<button className="button secondary compact" onClick={()=>setRegister(l)}>
              {l.attendance==='Submitted'?'View attendance':l.attendance}</button>}
            {l.editable && Date.parse(l.startAt)>Date.now() && <button className="button secondary compact" onClick={()=>setCancel(l)}>Cancel class</button>}
          </article>)}
        </Panel>
      })}
    </Content>
    {register&&<AttendanceDialog api={api} id={register.id} title={register.course}
      subtitle={register.section+' · '+short(dayKey(register.startAt,register.zone))+' · '+formatLesson(register)}
      close={()=>setRegister(undefined)} saved={message=>{setRegister(undefined);week.reload();setNotice(message)}}/>}
    {editor && <ScheduleForm api={api} departments={managers} initial={filter} close={()=>setEditor(false)}
      saved={(day,count,dept)=>{setEditor(false);selectWeek(day);setFilter(dept);week.reload();setNotice(count+(count===1?' session published.':' sessions published.'))}}/>}
    {cancel && <CancelLesson api={api} lesson={cancel} close={()=>setCancel(undefined)} saved={count=>{
      setCancel(undefined);setSection('');week.reload();setNotice(count+(count===1?' session cancelled.':' sessions cancelled.'))
    }}/>}
  </>
}

function ScheduleForm({api,departments,initial,close,saved}:{api:WorkspaceApi;departments:Department[];initial:string;
  close:()=>void;saved:(day:string,count:number,dept:string)=>void}) {
  const [dept,setDept]=useState(initial || departments[0]?.id)
  const department=departments.find(d=>d.id===dept)
  const options=useRemote<Options>(api,dept?'/timetable/options?departmentId='+dept:null)
  const [offering,setOffering]=useState('')
  const subject=options.data?.subjects.find(s=>s.id===offering)
  const [day,setDay]=useState('')
  const [weeks,setWeeks]=useState('1')
  const [skip,setSkip]=useState<string[]>([])
  const command=useCommand()
  const dates=day?Array.from({length:Math.min(26,Math.max(0,Number(weeks)))},(_,i)=>shift(day,i*7)):[]
  const held=dates.filter(d=>!skip.includes(d))
  const ready=options.data && options.data.rooms.length && options.data.sections.length && options.data.faculty.length
  function submit(e:FormEvent<HTMLFormElement>){
    e.preventDefault()
    const data=new FormData(e.currentTarget)
    void command.run(async()=>{
      const body={departmentId:dept,offeringId:subject?.id,course:subject?.title??value(data,'course'),
        sectionId:subject?.sectionId??value(data,'section'),facultyId:subject?.facultyId??value(data,'faculty'),
        resourceId:value(data,'room'),kind:value(data,'kind'),firstDate:day,startTime:value(data,'start'),endTime:value(data,'end'),
        weeks:Number(weeks),skipDates:skip}
      if(body.startTime>=body.endTime) throw new Error('End time must follow the start on the same day.')
      const count=await api<number>('/timetable',{method:'POST',body})
      saved(held[0],count,dept)
    })
  }
  const select=(name:string,label:string,items:Option[])=><label>{label}<select aria-label={label} name={name} required defaultValue="">
    <option value="">Choose {label.toLowerCase()}</option>{items.map(item=><option key={item.id} value={item.id}>{item.name}</option>)}
  </select></label>
  return <Dialog title="Schedule class" onClose={close} wide>
    <form className="form" onSubmit={submit}>
      <strong>Class details</strong>
      <label>Department<select aria-label="Department" value={dept} onChange={e=>{setDept(e.target.value);setOffering('');setSkip([]);setDay('')}}>
        {departments.map(d=><option key={d.id} value={d.id}>{d.name} · {d.campus}</option>)}</select></label>
      <Content remote={options}>{options.data && (!ready ? <p className="inline-info">
        {!options.data.sections.length?'Create a section in Academics. ':''}
        {!options.data.faculty.length?'Assign a department faculty role. ':''}
        {!options.data.rooms.length?'Ask an administrator to assign a room or lab to this department.':''}
      </p>:<>
        <label>Allocated subject<select aria-label="Allocated subject" value={offering} onChange={e=>setOffering(e.target.value)}>
          <option value="">Other session · no attendance</option>
          {options.data.subjects.map(s=><option key={s.id} value={s.id}>{s.title} · {options.data?.sections.find(x=>x.id===s.sectionId)?.name}</option>)}
        </select></label>
        {subject?<p className="inline-info">{options.data.sections.find(x=>x.id===subject.sectionId)?.name} · {options.data.faculty.find(x=>x.id===subject.facultyId)?.name??'Update faculty allocation before scheduling'}</p>:
          <p className="field-hint">Choose a subject for attendance in classes and practicals. HODs can allocate one in Subjects.</p>}
        <div className="input-grid">
          {!subject&&<label>Course<input name="course" maxLength={120} required placeholder="e.g. CS301 · Database systems"/></label>}
          <label>Session type<select name="kind"><option value="CLASS">Class</option><option value="PRACTICAL">Lab practical</option><option value="EXAM">Examination</option></select></label>
        </div>
        {!subject&&select('section','Section',options.data.sections)}
        <div className="input-grid">{!subject&&select('faculty','Faculty',options.data.faculty)}{select('room','Room',options.data.rooms)}</div>
        <strong className="lesson-divider">Dates and times · {department?.zone}</strong>
        <p className="field-hint">Use campus local time. Choose 1 week for a single session or up to 26 weeks to repeat on the same weekday.</p>
        <div className="input-grid">
          <label>First date<input type="date" required min={dayKey(new Date().toISOString(),department?.zone)} value={day} onChange={e=>{setDay(e.target.value);setSkip([])}}/></label>
          <label>Number of weeks<input type="number" min={1} max={26} value={weeks} required onChange={e=>{setWeeks(e.target.value);setSkip([])}}/></label>
          <label>Start time<input name="start" type="time" required/></label>
          <label>End time<input name="end" type="time" required/></label>
        </div>
        {dates.length>1 && <details className="review-path"><summary>Skip dates for holidays or breaks ({skip.length})</summary>
          <div className="skip-dates">{dates.map(d=><label key={d} className="checkbox"><input type="checkbox" checked={skip.includes(d)}
            onChange={e=>setSkip(e.target.checked?[...skip,d]:skip.filter(item=>item!==d))}/>{short(d)}</label>)}</div>
        </details>}
        <p className="inline-info" aria-live="polite">
          {held.length>0 && <><strong>{date(dayDate(held[0]).toISOString(),{weekday:'long',timeZone:'UTC'})} · {short(held[0])}
            {held.length>1 && ' – '+short(held[held.length-1])}</strong><br/></>}
          Publishing reserves the room and updates student and faculty timetables immediately.</p>
        {command.error && <ErrorState message={command.error}/>}
        <div className="form-actions"><button className="button secondary" type="button" onClick={close}>Back</button>
          <button className="button primary" disabled={command.busy||!held.length}>{command.busy?'Publishing…':'Publish '+held.length+(held.length===1?' session':' sessions')}</button></div>
      </>)}</Content>
    </form>
  </Dialog>
}

function CancelLesson({api,lesson,close,saved}:{api:WorkspaceApi;lesson:Lesson;close:()=>void;saved:(count:number)=>void}){
  const [remaining,setRemaining]=useState(false)
  const command=useCommand()
  return <Dialog title="Cancel class" onClose={close}>
    <div className="form"><strong>{lesson.course} · {short(dayKey(lesson.startAt,lesson.zone))} · {formatLesson(lesson)}</strong>
      <p>{lesson.section} · {lesson.room}</p>
      <label>Cancel which sessions?<select value={String(remaining)} onChange={e=>setRemaining(e.target.value==='true')}>
        <option value="false">Only this session</option><option value="true">This and all later sessions in this series</option>
      </select></label>
      <p className="field-hint">This removes the selected sessions from the timetable and releases their room holds.</p>
      {command.error && <ErrorState message={command.error}/>}
      <div className="form-actions"><button className="button secondary" onClick={close}>Keep class</button>
        <button disabled={command.busy} className="button primary" onClick={()=>void command.run(async()=>{
          saved(await api<number>('/timetable/'+lesson.id+'/cancel?remaining='+remaining,{method:'POST'}))
        })}>Confirm cancellation</button></div>
    </div>
  </Dialog>
}
