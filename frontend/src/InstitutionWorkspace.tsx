import { useEffect, useState, type ReactNode } from 'react'
import createClient from 'openapi-fetch'
import type { components, paths } from './api/schema'
import { SignOut, useTheme, WorkspaceShell } from './WorkspaceShell'
import { Brand, ErrorState, Icon, Loading } from './ui'
import type { Campus } from './operations'

const api=createClient<paths>()
type Account=components['schemas']['Me']
type View={kind:'loading'|'signed-out'|'unavailable'} | {kind:'denied';csrf:string} | {kind:'member';account:Account;csrf:string;campuses:Campus[]}

function ServiceStatus() {
  const [state,setState]=useState('Checking connection…')
  const [key,setKey]=useState(0)
  useEffect(()=>{
    const controller=new AbortController()
    api.GET('/api/v1/environment',{signal:controller.signal}).then(({data})=>{
      if (!controller.signal.aborted) setState(data?.database==='connected'?'PostgreSQL connected':'Connection unavailable')
    }).catch(()=>{if(!controller.signal.aborted)setState('Connection unavailable')})
    return()=>controller.abort()
  },[key])
  return <div className="service-status"><span className={state==='PostgreSQL connected'?'service-dot connected':'service-dot'}/><span role="status">{state}</span>
    <button className="link" onClick={()=>{setState('Checking connection…');setKey(key+1)}}>Check again</button></div>
}

function Entrance({children}:{children:ReactNode}) {
  return <main className="entrance">
    <div className="entrance-main"><Brand/><section className="entrance-form">{children}</section><ServiceStatus/></div>
    <div className="entrance-visual"><div className="entrance-grid" aria-hidden="true"/><div className="entrance-illustration" aria-hidden="true">
      <div className="illustration-halo"/><div className="illustration-center"><Icon name="campus" size={130}/></div>
      <span className="illustration-chip chip-calendar"><Icon name="calendar" size={27}/></span>
      <span className="illustration-chip chip-approval"><Icon name="approvals" size={27}/></span>
      <span className="illustration-chip chip-maintenance"><Icon name="maintenance" size={26}/></span></div>
      <div className="entrance-copy"><h2>Campus operations<br/>in one workspace.</h2><p>Coordinate requests, shared spaces, and maintenance across your institution.</p></div>
    </div>
  </main>
}

export default function InstitutionWorkspace() {
  const [view,setView]=useState<View>({kind:'loading'})
  const [busy,setBusy]=useState(false)
  const [message,setMessage]=useState('')
  const {theme,setTheme}=useTheme()
  useEffect(()=>{
    const controller=new AbortController()
    const options={signal:controller.signal}
    const changes=new BroadcastChannel('campusos-session')
    changes.onmessage=()=>window.location.reload()
    async function load() {
      const me=await api.GET('/api/v1/me',options)
      if (me.response.status===401) return setView({kind:'signed-out'})
      const csrf=(await api.GET('/api/v1/csrf',options)).data?.token
      if (!csrf) throw new Error()
      if (me.response.status===403) return setView({kind:'denied',csrf})
      if (!me.data) throw new Error()
      const active=me.data.activeInstitutionId
      let campuses:Campus[]=[]
      if (active) {
        const response=await api.GET('/api/v1/workspace',{...options,params:{header:{'X-Institution-Id':active}}})
        if (!response.data) throw new Error()
        campuses=(response.data.campuses??[]).flatMap(c=>c.id&&c.name?[{id:c.id,name:c.name}]:[])
      }
      if (!controller.signal.aborted) setView({kind:'member',account:me.data,csrf,campuses})
    }
    load().catch(()=>{if(!controller.signal.aborted)setView({kind:'unavailable'})})
    return()=>{controller.abort();changes.close()}
  },[])

  async function select(institutionId:string) {
    if (view.kind!=='member'||!institutionId||busy) return
    setBusy(true)
    setMessage('')
    try {
      const response=await api.POST('/api/v1/me/active-institution',{headers:{'X-CSRF-TOKEN':view.csrf},
        body:{institutionId,expectedActiveInstitutionId:view.account.activeInstitutionId??undefined}})
      if (response.response.ok) {
        location.hash='/overview'
        const channel=new BroadcastChannel('campusos-session')
        channel.postMessage('institution changed')
        channel.close()
        return window.location.reload()
      }
      if ([401,403,409].includes(response.response.status)) return window.location.reload()
      throw new Error()
    } catch {
      setMessage('Could not switch institutions. Try again.')
      setBusy(false)
    }
  }

  if (view.kind==='member') {
    const id=view.account.activeInstitutionId
    const institutions=view.account.institutions??[]
    const selected=institutions.find(i=>i.id===id)
    const selector=<label className="institution-select"><span>{selected?'Active institution':'Institution workspace'}</span>
      <select aria-label="Active institution" value={id??''} disabled={busy} onChange={e=>void select(e.target.value)}>
        <option value="" disabled>Choose an institution</option>{institutions.map(item=><option key={item.id} value={item.id}>{item.name}</option>)}
      </select></label>
    if (id && selected) return <WorkspaceShell key={id} tenant={id} institution={selected.name??'Campus workspace'}
      campuses={view.campuses} csrf={view.csrf} switcher={<>{selector}{message && <small role="alert">{message}</small>}</>} theme={theme} setTheme={setTheme}/>
    return <Entrance><div className="entrance-icon"><Icon name="campus" size={25}/></div><h1>Choose your institution</h1>
      <p>{institutions.length?'Select a workspace to continue.':'You have no active institution memberships.'}</p>
      {!!institutions.length && selector}{message && <ErrorState message={message}/>}<div className="entrance-actions"><SignOut csrf={view.csrf}/></div></Entrance>
  }

  return <Entrance><div className="entrance-icon"><Icon name="logo" size={26}/></div><h1>Institution workspace</h1>
    {view.kind==='loading'?<Loading label="Checking session"/>:view.kind==='denied'?
      <><p>This account has no active CampusOS profile.</p><SignOut csrf={view.csrf}/></>:
      <><p>Sign in with your institutional account to access CampusOS.</p>
      {view.kind==='unavailable' && <ErrorState message="Workspace unavailable. Check the connection and try again." retry={()=>location.reload()}/>}
      {new URLSearchParams(location.search).get('login')==='failed' && <ErrorState message="Sign-in could not be completed. Try again."/>}
      <a className="button primary sign-in" href="/api/login/start/keycloak">Sign in with Keycloak <Icon name="arrow" size={18}/></a></>}
  </Entrance>
}
