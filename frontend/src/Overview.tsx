import { useRemote, type Campus, type Overview as OverviewData, type Profile, type WorkspaceApi } from './operations'
import { Badge } from './ui'
import { Content, type Navigate } from './Planning'

export function Overview({api,profile,campuses,navigate}:{
  api:WorkspaceApi; profile:Profile; campuses:Campus[]; navigate:Navigate
}) {
  const overview=useRemote<OverviewData>(api,'/overview',30000)
  const tasks=profile.views.includes('approvals') ? overview.data?.approvals??[] : []
  const reviewing=tasks.length>0
  const page=reviewing ? 'approvals' : 'requests'
  const items=reviewing ? tasks.slice(0,5).map(task=>({
    id:task.id,title:task.title,detail:task.stage,state:undefined,
  })) : overview.data?.requests.slice(0,5).map(request=>({
    id:request.id,title:request.title,detail:request.resourceName??request.workflowName,state:request.state,
  })) ?? []

  return <div className="workspace-overview">
    <header className="overview-heading">
      <div>
        <h1>Overview</h1>
        <p className="overview-campuses">{campuses.length>2 ? campuses.length+' campuses' :
          campuses.length ? campuses.map(campus=><span key={campus.id}>{campus.name}</span>) : 'No campuses have been added.'}</p>
      </div>
      <button className="button primary" onClick={()=>navigate('requests','new')}>New request</button>
    </header>
    <Content remote={overview}>{overview.data && <section className="overview-work" aria-labelledby="overview-work-title">
      <header>
        <h2 id="overview-work-title">{reviewing?'Awaiting your review':'Recent requests'}</h2>
        {items.length>0 && <a className="link" href={'#/'+page}>{reviewing?'Open inbox':'All requests'}</a>}
      </header>
      {items.length>0 ? <ul className="overview-list">{items.map(item=><li key={item.id}>
        <a href={'#/'+page+'/'+item.id}>
          <span><strong>{item.title}</strong><small>{item.detail}</small></span>
          {item.state && <Badge state={item.state}/>}
        </a>
      </li>)}</ul> : <p className="overview-empty">No requests yet.</p>}
    </section>}</Content>
  </div>
}
