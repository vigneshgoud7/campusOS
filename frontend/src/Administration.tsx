import { useCallback, useEffect, useState, type FormEvent } from 'react'
import createClient from 'openapi-fetch'
import type { components, paths } from './api/schema'

import Academics from './Academics'
import BulkImport from './BulkImport'

const api = createClient<paths>()
type Model = components['schemas']
type Unit = Model['Unit']
type Member = Model['Member']
type Kind = NonNullable<Unit['kind']>
type Tab = 'Organization' | 'Academics' | 'Members' | 'Role grants' | 'Bulk import'
type Form = FormEvent<HTMLFormElement>
const label = (value?: string) => (value ?? '').toLowerCase().replaceAll('_',' ')
const field = (form: FormData, name: string) => String(form.get(name) ?? '').trim()
const expiry = (form: FormData) => field(form,'expiry') ? new Date(field(form,'expiry')).toISOString() : undefined
function localTime(value?: string) {
  if (!value) return ''
  const date = new Date(value)
  return new Date(date.getTime() - date.getTimezoneOffset()*60000).toISOString().slice(0,16)
}

export default function Administration({ tenant, csrf, initiallyOpen=false, initialTab='Organization' }: {initialTab?:Tab;tenant:string; csrf:string; initiallyOpen?:boolean}) {
  const [directory,setDirectory] = useState<Model['Directory']>()
  const [open,setOpen] = useState(initiallyOpen)
  const [tab,setTab] = useState<Tab>(initialTab)
  const [error,setError] = useState('')
  const [busy,setBusy] = useState(false)
  const [editUnit,setEditUnit] = useState<Unit>()
  const [editMember,setEditMember] = useState<Member>()
  const [kind,setKind] = useState<Kind>('DEPARTMENT')
  const [filter,setFilter]=useState('')
  const matches=(...text:(string|undefined)[])=>text.join(' ').toLowerCase().includes(filter.trim().toLowerCase())
  const [role,setRole] = useState('')
  const [revision,setRevision] = useState(0)
  const reload = useCallback(async (signal?: AbortSignal) => {
    const response = await api.GET('/api/v1/admin',{params:{header:{'X-Institution-Id':tenant}},signal})
    if (response.response.status===403) { setDirectory(undefined); return }
    if (!response.data) throw new Error('Administration unavailable. Reload the workspace.')
    setDirectory(response.data)
    if(response.data.institutionWide && !response.data.units?.some(u=>u.kind==='CAMPUS')) setKind('CAMPUS')
  },[tenant])
  useEffect(() => {
    const controller = new AbortController()
    reload(controller.signal).catch(() => { if (!controller.signal.aborted) setError('Could not load administration.') })
    return () => controller.abort()
  },[reload])
  if (!directory) return error ? <p role="alert">{error}</p> : null
  const units=directory.units ?? [], members=directory.members ?? [], grants=directory.grants ?? []
  const options=directory.roles ?? [], selectedRole=options.find(r=>r.code===role) ?? options[0]
  const unitName=(id?:string) => units.find(u=>u.id===id)?.name ?? 'Institution'
  const memberName=(id?:string) => members.find(m=>m.id===id)?.displayName ?? 'Member'
  const headers={'X-CSRF-TOKEN':csrf}
  const header={'X-Institution-Id':tenant}

  async function save(command:()=>Promise<{response:Response;error?:unknown}>) {
    setError(''); setBusy(true)
    try {
      const result=await command()
      if (!result.response.ok) {
        if (result.response.status===401) { window.location.reload(); return }
        const problem=result.error as {detail?:string}|undefined
        throw new Error(problem?.detail ?? 'Change rejected. Check your scope and grant expiry.')
      }
      setEditMember(undefined); setEditUnit(undefined); setRevision(n=>n+1)
      await reload()
    } catch (e) { setError(e instanceof Error ? e.message : 'Could not save change.') }
    finally { setBusy(false) }
  }

  function saveUnit(event:Form) {
    event.preventDefault()
    const data=new FormData(event.currentTarget)
    const body={kind,name:field(data,'name'),parentId:editUnit?.parentId ?? (field(data,'parent') || undefined),
      ianaZone:kind==='CAMPUS'?field(data,'zone'):undefined}
    void save(()=>editUnit?.id
      ? api.POST('/api/v1/admin/units/{id}',{params:{header,path:{id:editUnit.id}},headers,body})
      : api.POST('/api/v1/admin/units',{params:{header},headers,body}))
  }
  function saveMember(event:Form) {
    event.preventDefault()
    const data=new FormData(event.currentTarget)
    const body={displayName:field(data,'name'),subject:field(data,'subject')||undefined,status:field(data,'status'),
      homeCampusId:editMember?.homeCampusId ?? (field(data,'campus') || undefined),validUntil:expiry(data)}
    void save(()=>editMember?.id
      ? api.POST('/api/v1/admin/members/{id}',{params:{header,path:{id:editMember.id}},headers,body})
      : api.POST('/api/v1/admin/members',{params:{header},headers,body}))
  }
  function issue(event:Form) {
    event.preventDefault()
    const data=new FormData(event.currentTarget), scope=units.find(u=>u.id===field(data,'scope'))
    const body={membershipId:field(data,'member'),role:selectedRole?.code as Model['GrantEdit']['role'],
      scopeKind:scope?.kind ?? 'INSTITUTION',scopeId:scope?.id,validUntil:expiry(data)}
    void save(()=>api.POST('/api/v1/admin/grants',{params:{header},headers,body}))
  }
  return <div className="admin">
    {!initiallyOpen && <button className="secondary" aria-expanded={open} onClick={()=>setOpen(!open)}>Administration</button>}
    {open && <div><nav aria-label="Administration screens">{(['Organization','Members','Role grants','Academics',...(directory.institutionWide?['Bulk import']:[])] as Tab[]).map(t=>
      <button key={t} aria-pressed={tab===t} onClick={()=>{setTab(t);setError('');setFilter('')}}>{t}</button>)}</nav>
    {tab!=='Academics' && <h3>{tab}</h3>}
    {error && <p role="alert">{error}</p>}
    {tab==='Academics' && <Academics tenant={tenant} csrf={csrf} directory={directory}/>}
    {tab==='Bulk import' && directory.institutionWide && <BulkImport key={tenant} tenant={tenant} csrf={csrf}/>}
    {tab==='Organization' && <div className="admin-columns">
      <form onSubmit={saveUnit} key={editUnit?.id ?? revision}><fieldset disabled={busy}><legend>{editUnit?'Edit unit':'Add unit'}</legend>
        <label>Unit type<select value={kind} disabled={!!editUnit} onChange={e=>setKind(e.target.value as Kind)}>
          {(directory.institutionWide?['CAMPUS','DEPARTMENT','CLUB','LABORATORY']:['DEPARTMENT','CLUB','LABORATORY',...(editUnit?.kind==='CAMPUS'?['CAMPUS']:[])]).map(k=><option key={k} value={k}>{label(k)}</option>)}</select></label>
        <label>Unit name<input name="name" autoFocus={!!editUnit} defaultValue={editUnit?.name} maxLength={160} required /></label>
        {kind==='CAMPUS'?<label>Time zone<input name="zone" defaultValue={editUnit?.ianaZone ?? 'Asia/Kolkata'} required /></label>:
        <label>Parent unit<select key={kind} name="parent" defaultValue={editUnit?.parentId ?? ''} disabled={!!editUnit} required><option value="">Choose a parent</option>
          {units.filter(u=>u.kind===(kind==='LABORATORY'?'DEPARTMENT':'CAMPUS')).map(u=><option value={u.id} key={u.id}>{u.name}</option>)}</select></label>}
        <button>Save unit</button>{editUnit && <button type="button" className="secondary" onClick={()=>{setEditUnit(undefined);setKind('DEPARTMENT')}}>Cancel edit</button>}
      </fieldset></form>
      <div className="admin-list">
        <label>Search organization<input type="search" value={filter} onChange={e=>setFilter(e.target.value)}/></label>
        <ul className="directory">{units.filter(u=>matches(u.name,u.kind,unitName(u.parentId))).map(u=><li key={u.id}><span><strong>{u.name}</strong><small>{label(u.kind)} · {u.parentId?unitName(u.parentId):u.ianaZone}</small></span>
        <button className="secondary" onClick={()=>{setEditUnit(u);setKind(u.kind!)}}>Edit {u.name}</button></li>)}</ul>
        {filter && !units.some(u=>matches(u.name,u.kind,unitName(u.parentId))) && <p>No matching records.</p>}
      </div>
    </div>}
    {tab==='Members' && <div className="admin-columns">
      {directory.institutionWide && <form onSubmit={saveMember} key={editMember?.id ?? revision}><fieldset disabled={busy}><legend>{editMember?'Edit membership':'Add member'}</legend>
        {!editMember && <label>Keycloak subject<input name="subject" maxLength={255} required /></label>}
        <label>Display name<input name="name" autoFocus={!!editMember} defaultValue={editMember?.displayName} maxLength={160} required /></label>
        <label>Home campus<select name="campus" disabled={!!editMember} defaultValue={editMember?.homeCampusId ?? ''}><option value="">Institution-wide</option>
          {units.filter(u=>u.kind==='CAMPUS').map(u=><option key={u.id} value={u.id}>{u.name}</option>)}</select></label>
        <label>Membership status<select name="status" defaultValue={editMember?.status ?? 'INVITED'}>{['INVITED','ACTIVE','DISABLED'].map(s=><option key={s}>{s}</option>)}</select></label>
        <label>Membership expiry<input type="datetime-local" name="expiry" defaultValue={localTime(editMember?.validUntil)} /></label>
        <button>Save member</button>{editMember && <button type="button" className="secondary" onClick={()=>setEditMember(undefined)}>Cancel edit</button>}
      </fieldset></form>}
      <div className="admin-list">
        <label>Search members<input type="search" value={filter} onChange={e=>setFilter(e.target.value)}/></label>
        {members.length===0 && <p>No members in this scope.</p>}
      <ul className="directory">{members.filter(m=>matches(m.displayName,m.status,unitName(m.homeCampusId))).map(m=><li key={m.id}><span><strong>{m.displayName}</strong><small>{label(m.status)} · {unitName(m.homeCampusId)}</small></span>
        {directory.institutionWide && m.id!==directory.actorId && <button className="secondary" onClick={()=>setEditMember(m)}>Edit {m.displayName}</button>}</li>)}</ul>
        {filter && !members.some(m=>matches(m.displayName,m.status,unitName(m.homeCampusId))) && <p>No matching records.</p>}
      </div>
    </div>}
    {tab==='Role grants' && <div className="admin-columns">
      <form onSubmit={issue} key={revision}><fieldset disabled={busy}><legend>Issue grant</legend>
        <div className="field"><label htmlFor="grant-member">Member</label><select id="grant-member" name="member" required defaultValue=""><option value="">Choose a member</option>{members.filter(m=>m.status==='ACTIVE' && m.id!==directory.actorId).map(m=><option key={m.id} value={m.id}>{m.displayName}</option>)}</select></div>
        <div className="field"><label htmlFor="grant-role">Role</label><select id="grant-role" value={selectedRole?.code} onChange={e=>setRole(e.target.value)}>{options.map(r=><option key={r.code} value={r.code}>{label(r.code)}</option>)}</select></div>
        <div className="field"><label htmlFor="grant-scope">Grant scope</label><select id="grant-scope" key={selectedRole?.code} name="scope" required defaultValue=""><option value="">Choose a scope</option>{selectedRole?.kinds?.includes('INSTITUTION') && <option value="institution">Institution-wide</option>}
          {units.filter(u=>u.kind && selectedRole?.kinds?.includes(u.kind)).map(u=><option key={u.id} value={u.id}>{u.name} ({label(u.kind)})</option>)}</select></div>
        <label>Grant expiry<input type="datetime-local" name="expiry" /></label><button>Issue role grant</button>
      </fieldset></form>
      <div className="admin-list">
        <label>Search role grants<input type="search" value={filter} onChange={e=>setFilter(e.target.value)}/></label>
        {grants.length===0 && <p>No active grants in this scope.</p>}
      <ul className="directory">{grants.filter(g=>matches(memberName(g.membershipId),label(g.roleCode),unitName(g.scopeId))).map(g=><li key={g.id}><span><strong>{memberName(g.membershipId)} · {label(g.roleCode)}</strong>
        <small>{unitName(g.scopeId)} · {g.validUntil?new Date(g.validUntil).toLocaleString():'No expiry'}</small></span>
        {g.id && g.membershipId!==directory.actorId && options.some(r=>r.code===g.roleCode) &&
          <button className="secondary" disabled={busy} onClick={()=>{if(window.confirm('Revoke this role grant?')) void save(()=>api.DELETE('/api/v1/admin/grants/{id}',{params:{header,path:{id:g.id!}},headers}))}}>Revoke</button>}</li>)}</ul>
        {filter && !grants.some(g=>matches(memberName(g.membershipId),label(g.roleCode),unitName(g.scopeId))) && <p>No matching records.</p>}
      </div>
    </div>}
    </div>}
  </div>
}
