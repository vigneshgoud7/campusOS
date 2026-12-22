import { date, useRemote, type Campus, type Overview as OverviewData, type Profile, type View, type WorkspaceApi } from './operations'
import { Badge, Chart, Empty, Icon, type IconName } from './ui'
import { Content, type Navigate } from './Planning'

type DashboardProps = { data: OverviewData; profile: Profile }
type SummaryItem = {
  page: 'requests' | 'approvals' | 'resources' | 'notifications'
  label: string
  value: number
  color: string
}

function Summary({data,profile}: DashboardProps) {
  const {totals} = data
  const metrics: SummaryItem[] = [
    {page:'requests', label:'My requests', value:totals.requests, color:'blue'},
    {page:'approvals', label:'Pending reviews', value:totals.approvals, color:'orange'},
    {page:'resources', label:'Active resources', value:totals.resources, color:'accent'},
    {page:'notifications', label:'Unread notifications', value:totals.unread, color:'violet'},
  ]
  return <section className="summary" aria-label="Workspace summary">
    {metrics.filter(item=>profile.views.includes(item.page)).map(item=>
      <a key={item.page} className="panel metric" href={'#/'+item.page}>
        <span className={'row-icon '+item.color}><Icon name={item.page} size={22}/></span>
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
          id:task.id, title:task.title, detail:[task.stage,task.resourceName].filter(Boolean).join(' · '), state:'PENDING',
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

function QuickActions({profile}:{profile:Profile}) {
  const actions: {page:View; target?:string; icon:IconName; label:string}[] = [
    {page:'resources', icon:'resources', label:'Find a resource'},
    {page:'calendar', icon:'calendar', label:'Check the calendar'},
    {page:'maintenance', target:'new', icon:'maintenance', label:'Report an issue'},
  ]
  return <section className="panel shortcuts" aria-label="Quick actions">
    <h2>Quick actions</h2>
    {actions.filter(action=>profile.views.includes(action.page)).map(action=>
      <a key={action.page} href={'#/'+action.page+(action.target?'/'+action.target:'')}>
        <Icon name={action.icon} size={18}/>{action.label}<Icon name="arrowUpRight" size={16}/>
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
    <Content remote={overview}>{data && <>
      <Summary data={data} profile={profile}/>
      <div className="overview-grid">
        <WorkQueue data={data} profile={profile}/>
        <div className="overview-column">
          <QuickActions profile={profile}/>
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
