import { useEffect, useState } from 'react'
import type { components } from './api/schema'
import './bulk-import.css'

type Model=components['schemas']
type Row=Model['ImportRow']
type Status=Model['ImportStatus']
type Result=Model['ImportResult']
const header='college_id_number,full_name,college_email,role,campus,department,programme,branch,batch,section'
const keys=['collegeId','fullName','email','role','campus','department','programme','branch','batch','section'] as const

function parse(text:string):Row[] {
  const lines=text.replace(/^\uFEFF/,'').replace(/\r\n?/g,'\n').trimEnd().split('\n')
  if(lines.shift()?.trim().toLowerCase()!==header) throw new Error('Use the template columns in their original order.')
  if(!lines.length||lines.length>2000) throw new Error('Choose a file with 1 to 2,000 people.')
  return lines.map((line,index)=>{
    const fields:string[]=[]
    let current='',quoted=false,closed=false
    const problem=new Error('Check quotes and the 10 columns on row '+(index+2)+'. Keep each person on one line.')
    for(let i=0;i<line.length;i++) {
      const c=line[i]
      if(quoted){
        if(c!=='"') current+=c
        else if(line[i+1]==='"'){current+='"';i++}
        else {quoted=false;closed=true}
      }else if(c===','){fields.push(current.trim());current='';closed=false}
      else if(c==='"'&&!current&&!closed) quoted=true
      else if(c==='"'||closed) throw problem
      else current+=c
    }
    fields.push(current.trim())
    if(quoted||fields.length!==keys.length) throw problem
    return Object.fromEntries(keys.map((k,i)=>[k,fields[i]]))
  })
}

function download(name:string,text:string){
  const link=document.createElement('a')
  link.href=URL.createObjectURL(new Blob(['\uFEFF'+text],{type:'text/csv;charset=utf-8'}))
  link.download=name
  link.click()
  setTimeout(()=>URL.revokeObjectURL(link.href),1000)
}

export default function BulkImport({tenant,csrf}:{tenant:string;csrf:string}){
  const [rows,setRows]=useState<Row[]>([])
  const [result,setResult]=useState<Result>()
  const [history,setHistory]=useState<Status[]>([])
  const [search,setSearch]=useState('')
  const [limit,setLimit]=useState(20)
  const [heads,setHeads]=useState(false)
  const [busy,setBusy]=useState(false)
  const [error,setError]=useState('')
  const [notice,setNotice]=useState('')
  const [page,setPage]=useState(0)
  async function request<T>(path='',method='GET',body?:unknown):Promise<T>{
    const response=await fetch('/api/v1/admin/imports'+path,{method,
      headers:{'X-Institution-Id':tenant,'X-CSRF-TOKEN':csrf,'Content-Type':'application/json'},
      body:body?JSON.stringify(body):undefined})
    const data=await response.json().catch(()=>undefined)
    if(!response.ok||data===undefined) throw new Error(data?.detail??'Could not complete this action. Refresh and try again.')
    return data
  }
  async function run(task:()=>Promise<void>){
    setBusy(true);setError('');setNotice('')
    try{await task()}catch(e){setError(e instanceof Error?e.message:'Import failed.')}
    finally{setBusy(false)}
  }
  const reload=async()=>setHistory(await request<Status[]>())
  useEffect(()=>{void run(reload)},[tenant])
  const issues=result?.issues??[]
  const headsInFile=rows.filter(r=>r.role?.toUpperCase()==='HOD')
  const headCount=headsInFile.length
  const filtered=history.filter(h=>[h.collegeId,h.email,h.fullName,h.roleCode,h.status].join(' ').toLowerCase().includes(search.toLowerCase().trim()))
  return <div className="bulk-import">
    <section>
      <h4>1. Prepare the college list</h4>
      <p>Use one row per new person. Keep roll numbers and employee IDs as text. Enter the campus and department names exactly as configured.</p>
      <p>Use STUDENT, FACULTY or HOD. Fill programme, branch, batch and section only for students. Leave those four cells blank for staff.</p>
      <button className="secondary" onClick={()=>download('college-template.csv',header+'\r\n')}>Download CSV template</button>
    </section>
    <section>
      <h4>2. Check your file</h4>
      <p>Save as CSV UTF-8 in Excel. Up to 2,000 people per file. Uploading runs a preview only.</p>
      <label>College CSV<input disabled={busy} type="file" accept=".csv,text/csv" onChange={e=>{
        const file=e.target.files?.[0];e.target.value=''
        if(!file)return
        setRows([]);setResult(undefined);setHeads(false);setPage(0)
        void run(async()=>{
          if(!/\.csv$/i.test(file.name)||file.size>2_000_000)throw new Error('Choose a CSV file under 2 MB.')
          const data=parse(new TextDecoder('utf-8',{fatal:true}).decode(await file.arrayBuffer()))
          const preview=await request<Result>('/preview','POST',{rows:data,confirmHeads:false})
          setRows(data);setResult(preview)
        })
      }}/></label>
      {busy&&<p role="status">Working…</p>}
      {error&&<p role="alert">{error}</p>}
      {notice&&<p role="status">{notice}</p>}
      {result&&<>
        <strong>{result.accepted} ready · {issues.length} to correct · {headCount} HOD</strong>
        {issues.length>0&&<>
          <p>Nothing imported. Correct the file and upload again.</p>
          <ul>{issues.slice(0,8).map(i=><li key={i.row}>Row {i.row} · {i.reason}</li>)}</ul>
          <button className="secondary" onClick={()=>download('import-errors.csv','row,reason\r\n'+issues.map(i=>i.row+',"'+i.reason?.replaceAll('"','""')+'"').join('\r\n'))}>Download error report</button>
        </>}
        <ul className="directory">{rows.slice(page*10,page*10+10).map((r,i)=><li key={i}><span>
          <strong>{page*10+i+2} · {r.fullName} · {r.collegeId}</strong><small>{r.email} · {r.role}</small>
          <small>{[r.campus,r.department,r.programme,r.branch,r.batch,r.section].filter(Boolean).join(' / ')}</small>
        </span></li>)}</ul>
        {rows.length>10&&<div><button className="secondary" disabled={!page} onClick={()=>setPage(page-1)}>Previous</button>
          <span> {page+1} / {Math.ceil(rows.length/10)} </span>
          <button className="secondary" disabled={(page+1)*10>=rows.length} onClick={()=>setPage(page+1)}>Next</button></div>}
      </>}
    </section>
    {result&&!issues.length&&<section>
      <h4>3. Confirm access</h4>
      <p>New members have 30 days to sign in with a verified Keycloak account matching their college email. No email is sent. Existing memberships stay unchanged.</p>
      {headCount>0&&<>
        <strong>Review department head access</strong>
        <ul>{headsInFile.map(h=><li key={h.email}>{h.fullName} · {h.email} · {h.campus} / {h.department}</li>)}</ul>
        <label><input type="checkbox" checked={heads} onChange={e=>setHeads(e.target.checked)}/> I approve department head access for the listed staff</label>
      </>}
      <button disabled={busy||!!headCount&&!heads} onClick={()=>void run(async()=>{
        const saved=await request<Result>('','POST',{rows,confirmHeads:heads})
        if(!saved.batchId){setResult(saved);return}
        setRows([]);setResult(undefined);setNotice(saved.accepted+' pending sign-ins created.');setSearch('')
        await reload()
      })}>Confirm import</button>
    </section>}
    <section>
      <h4>Import history</h4>
      <label>Find an import<input type="search" placeholder="Name, ID, email, role or status" value={search} onChange={e=>{setSearch(e.target.value);setLimit(20)}}/></label>
      <button className="secondary" disabled={busy} onClick={()=>void run(reload)}>Refresh history</button>
      {!filtered.length&&<p>No matching imports.</p>}
      <ul className="directory">{filtered.slice(0,limit).map(h=><li key={h.id}>
        <span><strong>{h.fullName} · {h.collegeId}</strong><small>{h.email} · {h.roleCode}</small>
        <small>{h.status} · {new Date(h.createdAt!).toLocaleDateString()}</small></span>
        {(h.status==='Pending'||h.status==='Expired')&&<button className="secondary" disabled={busy} onClick={()=>{
          if(window.confirm('Cancel pending access for '+h.fullName+'?'))void run(async()=>{await request('/'+h.id,'DELETE');await reload()})
        }}>Cancel invitation</button>}
      </li>)}</ul>
      {filtered.length>limit&&<button className="secondary" onClick={()=>setLimit(limit+20)}>Show more</button>}
    </section>
  </div>
}
