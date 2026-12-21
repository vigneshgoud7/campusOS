import { useEffect, useState, type ReactNode } from 'react'
import Administration from './Administration'
import MaintenanceWorkspace from './MaintenanceWorkspace'
import ResourceWorkspace from './ResourceWorkspace'
import WorkflowWorkspace from './WorkflowWorkspace'
import { Maintenance, Resources } from './Facilities'
import { AnalyticsPage, Audit, Notifications, Settings, Workflows } from './Management'
import { Overview } from './Overview'
import { Approvals, Calendar, Content, Requests, type Navigate } from './Planning'
import { useRemote, useWorkspaceApi, words, type Campus, type Inbox, type Profile, type SearchHit, type Theme, type View, type WorkspaceApi } from './operations'
import { Brand, Dialog, Empty, Icon, initials, Loading, PageTitle, type IconName } from './ui'

const mainViews:View[]=['overview','requests','approvals','calendar']
const moreViews:View[]=['resources','maintenance','workflows','analytics','audit','administration']
const labels:Record<View,string>={overview:'Overview',calendar:'Resource calendar',requests:'My requests',approvals:'Approval inbox',
  resources:'Resources',maintenance:'Maintenance',analytics:'Analytics',audit:'Audit history',workflows:'Workflow designer',
  notifications:'Notifications',settings:'Profile & settings',administration:'Administration',
  'graph-workflows':'Graph workflows','resource-policies':'Reservation policies','maintenance-outages':'Maintenance and outages'}
const featureIcons:Partial<Record<View, IconName>> = {
  'graph-workflows':'workflows', 'resource-policies':'resources', 'maintenance-outages':'maintenance',
}
const featureParents:Partial<Record<View,View>> = {
  'graph-workflows':'requests', 'resource-policies':'resources', 'maintenance-outages':'maintenance',
}

function viewIcon(view:View):IconName {
  return featureIcons[view] ?? view as IconName
}
const routes=new Set(Object.keys(labels))
const route=()=>{
  const [name,id]=location.hash.replace(/^#\/?/,'').split('/')
  return {view:routes.has(name)?name as View:'overview' as View,id:id||undefined}
}
const initialTheme=():Theme=>{
  const local=localStorage.getItem('campusos-theme')
  return local==='LIGHT'||local==='DARK'?local:'SYSTEM'
}

export function useTheme() {
  const [theme,setTheme]=useState<Theme>(initialTheme)
  const [systemDark,setSystemDark]=useState(()=>matchMedia('(prefers-color-scheme: dark)').matches)
  useEffect(()=>{
    const media=matchMedia('(prefers-color-scheme: dark)')
    const change=(event:MediaQueryListEvent)=>setSystemDark(event.matches)
    media.addEventListener('change',change)
    return()=>media.removeEventListener('change',change)
  },[])
  const dark=theme==='DARK'||(theme==='SYSTEM'&&systemDark)
  useEffect(()=>{
    document.documentElement.dataset.theme=dark?'dark':'light'
    localStorage.setItem('campusos-theme',theme)
  },[dark,theme])
  return {theme,setTheme}
}

type ShellProps={tenant:string;institution:string;csrf:string;campuses:Campus[];switcher:ReactNode;theme:Theme;setTheme:(theme:Theme)=>void}
export function WorkspaceShell(input:ShellProps) {
  const api=useWorkspaceApi(input.tenant,input.csrf)
  const profile=useRemote<Profile>(api,'/profile',30000)
  if (!profile.data) return <div className="shell-bootstrap"><Brand/><Content remote={profile}><Loading/></Content></div>
  return <Shell {...input} api={api} initialProfile={profile.data} refreshProfile={profile.reload}/>
}

function Shell({tenant,csrf,institution,campuses,switcher,theme,setTheme,api,initialProfile,refreshProfile}:ShellProps&{api:WorkspaceApi;initialProfile:Profile;refreshProfile:()=>void}) {
  const [current,setCurrent]=useState(route)
  const [collapsed,setCollapsed]=useState(()=>localStorage.getItem('campusos-sidebar')==='collapsed')
  const [mobile,setMobile]=useState(false)
  const [search,setSearch]=useState(false)
  const [moreOpen,setMoreOpen]=useState(false)
  const notifications=useRemote<Inbox>(api,'/notifications',20000)
  const profile=initialProfile
  const view=profile.views.includes(current.view)?current.view:'overview'
  const id=view===current.view?current.id:undefined
  const activeNav=featureParents[view]??view
  const navigate:Navigate=(page,record)=>{
    location.hash='/'+page+(record?'/'+record:'')
    setMobile(false)
  }

  useEffect(()=>{
    const change=()=>setCurrent(route())
    window.addEventListener('hashchange',change)
    return()=>window.removeEventListener('hashchange',change)
  },[])
  useEffect(()=>{
    function shortcut(event:KeyboardEvent) {
      if ((event.ctrlKey||event.metaKey)&&event.key.toLowerCase()==='k') {event.preventDefault();setSearch(open=>!open)}
    }
    window.addEventListener('keydown',shortcut)
    return()=>window.removeEventListener('keydown',shortcut)
  },[])
  useEffect(()=>{
    if (!mobile) return
    function escape(event:KeyboardEvent) { if(event.key==='Escape')setMobile(false) }
    const viewport=matchMedia('(max-width: 700px)')
    const closeAtDesktop=()=>{if(!viewport.matches)setMobile(false)}
    document.querySelector<HTMLButtonElement>('.sidebar-close')?.focus()
    window.addEventListener('keydown',escape)
    viewport.addEventListener('change',closeAtDesktop)
    return()=>{
      window.removeEventListener('keydown',escape)
      viewport.removeEventListener('change',closeAtDesktop)
    }
  },[mobile])
  useEffect(()=>{
    setTheme(profile.theme)
  },[profile.theme,setTheme])
  useEffect(()=>{
    localStorage.setItem('campusos-sidebar',collapsed?'collapsed':'expanded')
  },[collapsed])
  useEffect(()=>{
    setMoreOpen(moreViews.includes(activeNav))
  },[activeNav])

  async function updateTheme(mode:Theme) {
    const saved=await api<Profile>('/profile',{method:'PUT',body:{theme:mode}})
    setTheme(saved.theme)
    refreshProfile()
  }

  let content: ReactNode
  switch (view) {
    case 'calendar': content=<Calendar api={api} navigate={navigate}/>; break
    case 'requests': content=<Requests api={api} navigate={navigate} id={id}/>; break
    case 'approvals': content=<Approvals api={api} navigate={navigate} id={id}/>; break
    case 'resources': content=<Resources api={api} navigate={navigate} id={id} campuses={campuses} profile={profile}/>; break
    case 'maintenance': content=<Maintenance api={api} navigate={navigate} id={id} campuses={campuses}/>; break
    case 'analytics': content=<AnalyticsPage api={api}/>; break
    case 'audit': content=<Audit api={api}/>; break
    case 'workflows': content=<Workflows api={api} navigate={navigate} id={id}/>; break
    case 'graph-workflows': content=<DomainPage parent="requests"><WorkflowWorkspace tenant={tenant} csrf={csrf}/></DomainPage>; break
    case 'resource-policies': content=<DomainPage parent="resources"><ResourceWorkspace tenant={tenant} csrf={csrf}/></DomainPage>; break
    case 'maintenance-outages': content=<DomainPage parent="maintenance"><MaintenanceWorkspace tenant={tenant} csrf={csrf} campuses={campuses}/></DomainPage>; break
    case 'notifications': content=<Notifications api={api} onRead={notifications.reload}/>; break
    case 'settings': content=<Settings profile={profile} theme={theme} setTheme={updateTheme} institution={institution} signOut={<SignOut csrf={csrf}/>}/>; break
    case 'administration': content=<><PageTitle title="Administration" description="Manage organization units, memberships, and scoped role grants."/><section className="panel admin-panel"><Administration tenant={tenant} csrf={csrf} initiallyOpen/></section></>; break
    default:content=<Overview api={api} profile={profile} campuses={campuses} navigate={navigate}/>
  }
  const unread=notifications.data?.unread??0
  const availableTools=moreViews.filter(page=>profile.views.includes(page))
  const navLink=(page:View)=><a className="nav-link" key={page} title={labels[page]} aria-label={labels[page]}
    aria-current={page===activeNav?'page':undefined} href={'#/'+page} onClick={()=>setMobile(false)}>
    <Icon name={viewIcon(page)} size={18}/><span>{labels[page]}</span>
  </a>

  return <div className={'app-shell'+(collapsed?' collapsed':'')+(mobile?' nav-open':'')}>
    <a className="skip-link" href="#workspace-main" onClick={event=>{event.preventDefault();document.querySelector<HTMLElement>('#workspace-main')?.focus()}}>Skip to content</a>
    {mobile && <button className="nav-scrim" aria-label="Close navigation" onClick={()=>setMobile(false)}/>}
    <aside className="sidebar" id="workspace-navigation">
      <div className="sidebar-top"><a href="#/overview" aria-label="CampusOS overview"><Brand/></a><button className="icon-button sidebar-close" onClick={()=>setMobile(false)} aria-label="Close navigation"><Icon name="close"/></button></div>
      <div className="tenant-box"><span className="tenant-icon"><Icon name="campus" size={20}/></span><div>{switcher}</div><Icon name="chevronDown" size={15}/></div>
      <nav className="sidebar-nav" aria-label="Workspace navigation">
        {mainViews.filter(page=>profile.views.includes(page)).map(navLink)}
        {!!availableTools.length && <div className="nav-additional">
          <button type="button" className="nav-link nav-more" title="More" aria-label="More"
            aria-expanded={moreOpen} aria-controls="workspace-tools" onClick={()=>setMoreOpen(open=>!open)}>
            <Icon name="more" size={18}/><span>More</span><span className="nav-chevron"><Icon name={moreOpen?'chevronUp':'chevronDown'} size={14}/></span>
          </button>
          <div id="workspace-tools" hidden={!moreOpen}>{availableTools.map(navLink)}</div>
        </div>}
      </nav>
      <div className="sidebar-bottom"><SignOut csrf={csrf}/></div>
    </aside>
    <div className={'workspace-body'+(view==='overview'?' overview-body':'')} inert={mobile}>
      <header className="topbar">
        <div className="topbar-start"><button className="icon-button mobile-menu" aria-label="Open navigation" aria-controls="workspace-navigation" aria-expanded={mobile} onClick={()=>setMobile(open=>!open)}><Icon name="menu"/></button>
          <button className="icon-button desktop-menu" aria-label={collapsed?'Expand sidebar':'Collapse sidebar'} aria-controls="workspace-navigation" aria-expanded={!collapsed} onClick={()=>setCollapsed(open=>!open)}><Icon name="collapse"/></button>
          <button className="global-trigger" onClick={()=>setSearch(true)} aria-label="Search workspace"><Icon name="search" size={17}/><span>Search workspace</span><kbd>Ctrl K</kbd></button>
        </div>
        <div className="topbar-end">
          <a href="#/notifications" className="icon-button bell" aria-label="Notifications"
            aria-description={unread>0?unread+' unread':undefined} title="Notifications"><Icon name="notifications" size={20}/>{unread>0&&<i/>}</a>
          <a href="#/settings" aria-label="Profile & settings" title="Profile & settings" className="avatar top-avatar">{initials(profile.displayName)}</a></div>
      </header>
      <main id="workspace-main" className="content" tabIndex={-1}>
        {content}
      </main>
    </div>
    {search && <GlobalSearch api={api} close={()=>setSearch(false)} navigate={(page,record)=>{setSearch(false);navigate(page,record)}}/>}
  </div>
}

function DomainPage({parent,children}:{parent:View;children:ReactNode}) {
  return <>
    <a className="domain-back" href={'#/'+parent}><Icon name="chevronLeft" size={16}/>{labels[parent]}</a>
    <div className="panel domain-workspace">{children}</div>
  </>
}

export function SignOut({csrf}:{csrf:string}) {
  return <form method="post" action="/api/logout"><input type="hidden" name="_csrf" value={csrf}/>
    <button className="button secondary" aria-label="Sign out" title="Sign out"><Icon name="logout" size={17}/><span>Sign out</span></button>
  </form>
}

function GlobalSearch({api,close,navigate}:{api:WorkspaceApi;close:()=>void;navigate:Navigate}) {
  const [query,setQuery]=useState('')
  const [term,setTerm]=useState('')
  useEffect(()=>{
    const timer=setTimeout(()=>setTerm(query.trim()),220)
    return()=>clearTimeout(timer)
  },[query])
  const results=useRemote<SearchHit[]>(api,term.length>1?'/search?q='+encodeURIComponent(term):null)
  return <Dialog title="Search workspace" onClose={close} wide>
    <label className="search-dialog-field"><Icon name="search"/><input autoFocus type="search" aria-label="Search authorized records" placeholder="Search requests, resources, and tickets…" value={query} maxLength={120} onChange={e=>setQuery(e.target.value)}/></label>
    {term.length<2 ? <p className="field-hint">Enter at least two characters.</p>: <Content remote={results}>{results.data?.length ?
      <div className="record-list">{results.data.map(hit=><button className="record-row" key={hit.kind+hit.id} onClick={()=>navigate(hit.kind,hit.id)}>
        <span className="row-icon accent"><Icon name={viewIcon(hit.kind)} size={17}/></span><span><strong>{hit.title}</strong><small>{labels[hit.kind]} · {words(hit.context)}</small></span><Icon name="arrowUpRight" size={16}/>
      </button>)}</div> : <Empty icon="search" title="No results" description="Try another name, title, or campus."/ >}</Content>}
  </Dialog>
}
