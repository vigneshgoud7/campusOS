import { useCallback, useEffect, useState, type FormEvent } from 'react'

import type { components } from './api/schema'

type Models = components['schemas']
type Definition = Models['Definition']
type Catalog = Models['Catalog']
type RequestView = Models['RequestView']
type Task = Models['TaskView']

export default function WorkflowWorkspace({tenant, csrf}:{tenant:string; csrf:string}) {
  const [catalog,setCatalog] = useState<Catalog>()
  const [requests,setRequests] = useState<RequestView[]>([])
  const [tasks,setTasks] = useState<Task[]>([])
  const [editing,setEditing] = useState<Definition>()
  const [graph,setGraph] = useState('')
  const [error,setError] = useState('')
  const [busy,setBusy] = useState(false)
  const call = useCallback(async <T,>(path:string, body?:unknown):Promise<T> => {
    const response = await fetch('/api/v1/'+path, {
      method:body === undefined ? 'GET':'POST',
      headers:{'X-Institution-Id':tenant,'X-CSRF-TOKEN':csrf,'Content-Type':'application/json'},
      body:JSON.stringify(body),
    })
    const text = await response.text()
    if (response.status===409 && text && JSON.parse(text).state==='ALLOCATION_CONFLICT') {
      throw new Error('Approval recorded. The reservation interval is unavailable. Refresh to see the updated task list.')
    }
    if (!response.ok) throw new Error((text && JSON.parse(text).detail) || 'Request failed ('+response.status+'). Refresh and try again.')
    return JSON.parse(text || "null")
  },[tenant,csrf])
  const refresh = useCallback(async () => {
    const [definitions,mine,inbox] = await Promise.all([
      call<Catalog>('workflows'),call<RequestView[]>('requests'),call<Task[]>('tasks'),
    ])
    setCatalog(definitions); setRequests(mine); setTasks(inbox)
  },[call])
  useEffect(()=>{ refresh().catch(e=>setError(e.message)) },[refresh])
  function form(action:(data:FormData)=>Promise<unknown>, reset=false) {
    return async (event:FormEvent<HTMLFormElement>) => {
      event.preventDefault()
      const element=event.currentTarget
      const data=new FormData(element)
      const submitter=(event.nativeEvent as SubmitEvent).submitter as HTMLButtonElement|null
      if (submitter?.name) data.set(submitter.name,submitter.value)
      setBusy(true); setError('')
      try { await action(data); await refresh(); if(reset) element.reset() }
      catch(e) { setError(e instanceof Error ? e.message : 'Could not save the change.') }
      finally { setBusy(false) }
    }
  }
  function edit(definition:Definition) {
    setEditing(definition); setGraph(JSON.stringify(JSON.parse(definition.draftGraph!),null,2))
  }
  const templates=catalog?.workflows?.filter(d=>d.published) ?? []
  return <section className="admin"><h2>Workflows</h2>
    {error && <p role="alert">{error}</p>}
    {catalog?.publisher && <details><summary>Workflow editor</summary>
      <form onSubmit={form(async data=>{
        const id=await call<string>('workflows',{name:data.get('name'),departmentId:data.get('department') || null})
        const updated=await call<Catalog>('workflows')
        edit(updated.workflows!.find(d=>d.id===id)!)
      },true)}><fieldset disabled={busy}><legend>Create workflow</legend>
        <label>Workflow name<input name="name" required maxLength={160}/></label>
        <label>Department ID (optional)<input name="department"/></label><button>Create draft</button>
      </fieldset></form>
      <ul>{catalog.workflows?.filter(d=>d.draftGraph).map(d=><li key={d.id}><button className="secondary" onClick={()=>edit(d)}>Edit {d.name}</button></li>)}</ul>
      {editing && <form onSubmit={form(async data=>{
        const action=data.get('command')
        await call('workflows/'+editing.id+'/'+action,{expectedVersion:editing.version,graph:JSON.parse(graph)})
        const updated=await call<Catalog>('workflows')
        edit(updated.workflows!.find(d=>d.id===editing.id)!)
      })}><fieldset disabled={busy}><legend>{editing.name} · draft {editing.version}{editing.published ? ' · published v'+editing.published : ''}</legend>
        <label>Graph JSON<textarea rows={14} value={graph} onChange={e=>setGraph(e.target.value)}/></label>
        <button name="command" value="draft">Save draft</button><button name="command" value="publish">Publish version</button>
      </fieldset></form>}
    </details>}
    <details><summary>Submit a request</summary>{templates.length ? <form onSubmit={form(data=>call('requests',{
      definitionId:data.get('workflow'),purpose:data.get('purpose'),note:data.get('note'),clubId:data.get('club') || null,key:crypto.randomUUID(),
    }),true)}><fieldset disabled={busy}><legend>New request</legend>
      <label>Published workflow<select name="workflow">{templates.map(d=><option key={d.id} value={d.id}>{d.name} · v{d.published}</option>)}</select></label>
      <label>Purpose<input name="purpose" required maxLength={160}/></label><label>Notes<textarea name="note"/></label>
      <label>Club ID (optional)<input name="club"/></label><button>Submit request</button>
    </fieldset></form> : <p>No published workflows are available.</p>}</details>
    <details><summary>My requests ({requests.length})</summary>{requests.map(r=><article key={r.id}>
      <h3>{r.purpose} · {r.state}</h3><p>Workflow version {r.publication}</p>
      <ol>{r.events?.map((e,i)=><li key={i}>{new Date(e.at!).toLocaleString()} · {e.outcome ?? e.kind} {e.node} {e.reason}</li>)}</ol>
      {r.state==='RETURNED' && <form onSubmit={form(data=>call('requests/'+r.id+'/resubmissions',{
        key:crypto.randomUUID(),expectedVersion:r.version,purpose:data.get('purpose'),note:data.get('note'),
      }))}><fieldset disabled={busy}><legend>Revise request</legend><label>Revised purpose<input name="purpose" defaultValue={r.purpose} required maxLength={160}/></label>
        <label>Revised notes<textarea name="note" defaultValue={r.note}/></label><button>Resubmit</button></fieldset></form>}
    </article>)}</details>
    <details><summary>Review inbox ({tasks.length})</summary>{tasks.map(t=><form key={t.executionId} onSubmit={form(data=>
      t.unstaffed ? call('tasks/waiting/'+t.executionId+'/assign',{}) : call('tasks/'+t.id+'/decisions',{
        key:crypto.randomUUID(),expectedVersion:t.version,outcome:data.get('outcome'),reason:data.get('reason'),
      }))}><fieldset disabled={busy}><legend>{t.purpose} · {t.node}</legend>{t.unstaffed ? <><p>Waiting for an eligible reviewer.</p><button>Retry assignment</button></> :
        <><label htmlFor={'outcome-'+t.id}>Decision</label><select id={'outcome-'+t.id} name="outcome">{['APPROVE','RETURN','REJECT'].map(v=><option key={v}>{v}</option>)}</select>
        <label>Reason<textarea name="reason"/></label><button>Record decision</button></>}</fieldset></form>)}</details>
    <button className="secondary" disabled={busy} onClick={()=>refresh().then(()=>setError('')).catch(e=>setError(e.message))}>Refresh workflows</button>
  </section>
}
