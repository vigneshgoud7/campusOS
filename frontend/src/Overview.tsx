import { date, useRemote, type Campus, type Overview as OverviewData, type Profile, type WorkspaceApi } from './operations'
import { Badge, Chart, Empty, Icon, PageTitle, Panel, type IconName } from './ui'
import { Content, RequestTable, type Navigate } from './Planning'

export function Overview({api,profile,institution,campuses,navigate}:{api:WorkspaceApi;profile:Profile;institution:string;campuses:Campus[];navigate:Navigate}) {
  const remote=useRemote<OverviewData>(api,'/overview',30000)
  const data=remote.data
  const first=profile.displayName.trim().split(' ')[0] || 'there'
  const metrics:{title:string;value:number;icon:IconName;tone:string;desc:string}[]=data ? [
    {title:'My requests',value:data.totals.requests,icon:'requests',tone:'purple',desc:'All submitted requests'},
    profile.views.includes('approvals')
      ? {title:'Pending approvals',value:data.totals.approvals,icon:'approvals',tone:'orange',desc:'Assigned to you'}
      : {title:'Unread updates',value:data.totals.unread,icon:'notifications',tone:'orange',desc:'In your notification center'},
    {title:'Active resources',value:data.totals.resources,icon:'resources',tone:'blue',desc:'Across your institution'},
    {title:'Open maintenance',value:data.totals.maintenance,icon:'maintenance',tone:'green',desc:'Tickets in your workspace'},
  ] : []
  return <>
    <PageTitle title="Overview" description={date(new Date().toISOString(),{weekday:'long',month:'long',day:'numeric',year:'numeric'})} action={<button className="button primary" onClick={()=>navigate('requests','new')}><Icon name="plus" size={17}/> New request</button>}/>
    <section className="welcome"><div className="welcome-copy"><div className="welcome-institution"><Icon name="campus" size={17}/>{institution}</div><h2>Welcome, {first}.</h2><p>Manage campus requests, resources, and service activity from one workspace.</p><button className="button welcome-button" onClick={()=>navigate('calendar')}>View resource calendar <Icon name="arrow" size={16}/></button></div>
      <div className="welcome-art" aria-hidden="true"><span className="orbit one"/><span className="orbit two"/><span className="orbit three"/><span className="art-building"><Icon name="campus" size={110}/></span><span className="art-star first"/><span className="art-star second"/><span className="art-star third"/></div>
    </section>
    <Content remote={remote}>{data && <>
      <div className="summary-grid">{metrics.map(metric=><article className="summary-card" key={metric.title}><span className={'row-icon '+metric.tone}><Icon name={metric.icon} size={21}/></span><span>{metric.title}</span><strong>{metric.value.toLocaleString()}</strong><small>{metric.desc}</small></article>)}</div>
      <div className="overview-grid">
        <Panel title="Request activity" subtitle="Your submissions over the last 7 days" action={<span className="chart-legend"><i/> Requests</span>}>
          <Chart days={data.activity}/>
        </Panel>
        <Panel title="Needs your attention"><div className="attention-list">
          {profile.views.includes('approvals')
            ? <button onClick={()=>navigate('approvals')}><span className="row-icon orange"><Icon name="approvals" size={18}/></span><span><strong>Approval inbox</strong><small>Requests assigned to you</small></span><b>{data.totals.approvals}</b><Icon name="chevronRight" size={16}/></button>
            : <button onClick={()=>navigate('requests')}><span className="row-icon orange"><Icon name="requests" size={18}/></span><span><strong>My requests</strong><small>Follow your submissions</small></span><b>{data.totals.requests}</b><Icon name="chevronRight" size={16}/></button>}
          <button onClick={()=>navigate('maintenance')}><span className="row-icon green"><Icon name="maintenance" size={18}/></span><span><strong>Open maintenance</strong><small>Track repair progress</small></span><b>{data.totals.maintenance}</b><Icon name="chevronRight" size={16}/></button>
          <button onClick={()=>navigate('notifications')}><span className="row-icon blue"><Icon name="notifications" size={18}/></span><span><strong>Unread notifications</strong><small>Updates in your inbox</small></span><b>{data.totals.unread}</b><Icon name="chevronRight" size={16}/></button>
        </div></Panel>
      </div>
      <div className="overview-grid">
        <Panel title="Recent requests" subtitle="Your latest campus requests" action={<button className="button secondary compact" onClick={()=>navigate('requests')}>View all <Icon name="arrow" size={14}/></button>}>
          {data.requests.length?<RequestTable items={data.requests} open={id=>navigate('requests',id)}/>:<Empty icon="requests" title="No requests yet" description="Requests you submit will appear here."/>}
        </Panel>
        <Panel title="Campuses" action={profile.views.includes('administration')?<button className="button secondary compact" onClick={()=>navigate('administration')}>Administration</button>:undefined}>
          {campuses.length ? <ul className="campus-list">{campuses.map(c=><li key={c.id}><span className="row-icon purple"><Icon name="campus" size={17}/></span><span>{c.name}</span></li>)}</ul> : <Empty icon="campus" title="No campuses have been added."/>}
        </Panel>
      </div>
      {data.tickets.length>0 && <Panel title="Maintenance to follow" action={<button className="button secondary compact" onClick={()=>navigate('maintenance')}>Open board<Icon name="arrow" size={15}/></button>}>
        <div className="record-list">{data.tickets.map(ticket=><button className="record-row" key={ticket.id} onClick={()=>navigate('maintenance',ticket.id)}><span className="row-icon green"><Icon name="maintenance" size={17}/></span><span><strong>{ticket.category}</strong><small>{ticket.campusName}</small></span><Badge state={ticket.state}/><Icon name="chevronRight" size={17}/></button>)}</div>
      </Panel>}
    </>}</Content>
    {!data && <Panel title="Campuses" action={profile.views.includes('administration')?<button className="button secondary compact" onClick={()=>navigate('administration')}>Administration</button>:undefined}>{campuses.length?<ul className="campus-list">{campuses.map(c=><li key={c.id}>{c.name}</li>)}</ul>:<Empty icon="campus" title="No campuses have been added."/>}</Panel>}
  </>
}
