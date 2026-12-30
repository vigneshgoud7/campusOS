import { date, useRemote, type Campus, type Overview as OverviewData, type Profile, type View, type WorkspaceApi } from './operations'
import { Badge, Chart, Empty, Icon, type IconName } from './ui'
import { Content, type Navigate } from './Planning'
import { AttendanceSummary } from './Attendance'

type DashboardProps = { data: OverviewData; profile: Profile }
type SummaryItem = {
  page: 'requests' | 'approvals' | 'resources' | 'notifications'
  label: string
  value: number
}

function Summary({data,profile}: DashboardProps) {
  const {totals} = data
  const metrics: SummaryItem[] = [
    {page:'requests', label:'My requests', value:totals.requests},
    {page:'approvals', label:'Pending reviews', value:totals.approvals},
    {page:'resources', label:'Active resources', value:totals.resources},
    {page:'notifications', label:'Unread notifications', value:totals.unread},
  ]
  return <section className="summary" aria-label="Workspace summary">
    {metrics.filter(item=>profile.views.includes(item.page)).map(item=>
      <a key={item.page} className="panel metric" href={'#/'+item.page}>
        <span className="row-icon"><Icon name={item.page} size={22}/></span>
        <span className="metric-value">{item.label}<strong>{item.value.toLocaleString()}</strong></span>
        <Icon name="arrowUpRight" size={16}/>
      </a>
    )}
  </section>
}

type Entry = {id:string; title:string; detail:string; state:string}
function WorkList({title,page,icon,items,link,empty}: {
  title:string; page:View; icon:IconName; items:Entry[]; link:string; empty:string
}) {
  const heading=page+'-heading'
  return <section className="panel overview-work" aria-labelledby={heading}>
    <header>
      <h2 id={heading}>{title}</h2>
      <a href={'#/'+page}>{link}<Icon name="arrow" size={15}/></a>
    </header>
    {items.length ? <ul className="overview-list">{items.map(item=><li key={item.id}>
      <a href={'#/'+page+'/'+item.id}>
        <span className="row-icon"><Icon name={icon} size={18}/></span>
        <span className="entry-text"><strong>{item.title}</strong><small>{item.detail}</small></span>
        <Badge state={item.state}/>
        <Icon name="chevronRight" size={16}/>
      </a>
    </li>)}</ul> : <Empty icon={icon} title={empty}/>}
  </section>
}

function WorkQueue({data,profile}: DashboardProps) {
  const reviewing = profile.views.includes('approvals') && data.approvals.length>0
  const work = reviewing
    ? <WorkList title="Awaiting your review" page="approvals" icon="approvals" link="Open inbox" empty="No pending reviews."
        items={data.approvals.map(task=>({
          id:task.id, title:task.title, detail:[task.requesterName,task.stage,task.resourceName].filter(Boolean).join(' · '), state:'PENDING',
        }))}/>
    : <WorkList title="Recent requests" page="requests" icon="requests" link="All requests" empty="No requests yet."
        items={data.requests.map(request=>({
          id:request.id, title:request.title, state:request.state,
          detail:(request.resourceName??request.workflowName)+' · '+date(request.submittedAt,{month:'short',day:'numeric'}),
        }))}/>
  const facilities = profile.roles.some(role=>role==='FACILITIES_DISPATCHER'||role==='TECHNICIAN')
  const maintenance = profile.views.includes('maintenance') && (facilities || data.tickets.length>0) &&
    <WorkList title="Maintenance tickets" page="maintenance" icon="maintenance" link="Open board" empty="No active tickets."
      items={data.tickets.map(ticket=>({
        id:ticket.id, title:ticket.category, state:ticket.state,
        detail:[ticket.resourceName||ticket.location||ticket.campusName, ticket.dueAt && 'Due '+date(ticket.dueAt)].filter(Boolean).join(' · '),
      }))}/>
  const maintenanceFirst = facilities && !profile.roles.includes('STUDENT') && !reviewing
  return <div className="overview-column">
    {maintenanceFirst && maintenance}
    {work}
    {!maintenanceFirst && maintenance}
    {profile.views.includes('notifications') && data.notifications.length>0 &&
      <section className="panel overview-work" aria-label="Latest notifications">
        <header><h2>Latest notifications</h2><a href="#/notifications">Open inbox <Icon name="arrow" size={15}/></a></header>
        <ul className="notice-preview">{data.notifications.map(notice=>
          <li key={notice.id}><span>{notice.summary}</span>{!notice.read && <strong>Unread</strong>}</li>
        )}</ul>
      </section>}
  </div>
}

type Shortcut = [View, IconName, string, string, string?]
const find:Shortcut=['resources','resources','Find a resource','Compare rooms, labs and equipment']
const calendar:Shortcut=['calendar','calendar','Check the calendar','See confirmed bookings and closures']
const report:Shortcut=['maintenance','maintenance','Report an issue','Send a repair request to facilities','new']
const track:Shortcut=['requests','requests','Track my requests','Check decisions or update a returned request']
const review:Shortcut=['approvals','approvals','Review requests','Check the time, purpose and requester']
const academic:Shortcut=['administration','workflows','Academic setup','Manage programmes and sections','academics']
const assign:Shortcut=['administration','administration','Assign roles','Choose a member and a scope','grants']
const audit:Shortcut=['audit','audit','Inspect events','Search by record and action']
const actionsByRole: Record<string,Shortcut[]> = {
  STUDENT:[find,track,report],
  FACULTY:[review,['resources','resources','Book a room or lab','Choose a venue for a class or exam'],track],
  HOD:[review,calendar,track],
  CLUB_ORGANIZER:[['requests','calendar','Request an event venue','Choose a venue, date and purpose','new'],calendar,track],
  RESOURCE_MANAGER:[['resources','resources','Manage inventory','See only resources you can edit','managed'],calendar,review],
  FACILITIES_DISPATCHER:[['maintenance','maintenance','Triage and assign','Set deadlines and assign technicians','dispatch'],
    ['maintenance','clock','Check overdue work','Follow up on missed deadlines','overdue'],report],
  TECHNICIAN:[['maintenance','maintenance','My assigned repairs','Start or resolve an assigned ticket','assigned'],
    ['maintenance','clock','Check overdue work','Find tickets past their deadline','overdue'],report],
  AUDITOR:[audit,['analytics','analytics','View activity','Compare requests and maintenance by period'],calendar],
  CAMPUS_ADMIN:[review,academic,assign],
  INSTITUTION_ADMIN:[academic,assign,['workflows','workflows','Design approvals','Set review stages and publish workflows']],
}

function QuickActions({profile}:{profile:Profile}) {
  // Surface one entry per responsibility before filling the remaining slots.
  const roles=profile.roles.map(role=>actionsByRole[role]).filter(Boolean)
  const candidates=[...roles.map(items=>items[0]),...roles.flat(),find,calendar,report]
  const actions=candidates.filter(([page,,,,target],index)=>profile.views.includes(page) &&
    candidates.findIndex(a=>a[0]===page && a[4]===target)===index).slice(0,3)
  return <section className="panel role-actions" aria-label="Quick actions">
    {actions.map(([page,icon,label,detail,target])=>
      <a key={label} href={'#/'+page+(target?'/'+target:'')}>
        <span className="row-icon"><Icon name={icon} size={19}/></span>
        <span><strong>{label}</strong><small>{detail}</small></span>
        <Icon name="chevronRight" size={15}/>
      </a>
    )}
  </section>
}

export function Overview({api,profile,campuses,navigate}:{
  api:WorkspaceApi; profile:Profile; campuses:Campus[]; navigate:Navigate
}) {
  const overview=useRemote<OverviewData>(api,'/overview',30000)
  const data=overview.data
  const submitted=data?.activity.reduce((total,day)=>total+day.count,0)
  return <div className="workspace-overview">
    <header className="page-title overview-heading">
      <div>
        <h1>Overview</h1>
        <p className="overview-campuses">
          <span>{new Date().toLocaleDateString(undefined,{weekday:'long',month:'short',day:'numeric'})}</span>
          {campuses.length>2 ? <span>{campuses.length} campuses</span> :
            campuses.length ? campuses.map(campus=><span key={campus.id}>{campus.name}</span>) : <span>No campuses have been added.</span>}
        </p>
      </div>
      {profile.views.includes('requests') && <button className="button primary" onClick={()=>navigate('requests','new')}>
        <Icon name="plus" size={18}/>New request
      </button>}
    </header>
    <QuickActions profile={profile}/>
    {profile.roles.includes('STUDENT')&&<AttendanceSummary api={api}/>}
    <Content remote={overview}>{data && <>
      <Summary data={data} profile={profile}/>
      <div className="overview-grid">
        <WorkQueue data={data} profile={profile}/>
        <div className="overview-column">
          <section className="panel activity" aria-label="Your request activity">
            <header className="panel-head"><div><h2>Request activity</h2>
              <p>{submitted ? submitted+' submitted by you in the last 7 days' : 'No submissions in the last 7 days.'}</p>
            </div></header>
            {!!submitted && <Chart days={data.activity}/>}
          </section>
        </div>
      </div>
    </>}</Content>
  </div>
}
