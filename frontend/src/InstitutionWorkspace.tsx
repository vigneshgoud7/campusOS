import ResourceWorkspace from './ResourceWorkspace'
import WorkflowWorkspace from './WorkflowWorkspace'
import MaintenanceWorkspace from './MaintenanceWorkspace'
import { useEffect, useState } from 'react'
import createClient from 'openapi-fetch'
import type { components, paths } from './api/schema'
import Administration from './Administration'

const api = createClient<paths>()
type Account = components['schemas']['Me']
type Workspace = components['schemas']['Workspace']
type View =
  | { kind: 'loading' | 'signed-out' | 'unavailable' }
  | { kind: 'denied'; csrf: string }
  | { kind: 'member'; account: Account; workspace?: Workspace; csrf: string }

function SignOut({ csrf }: { csrf: string }) {
  return <form method="post" action="/api/logout">
    <input type="hidden" name="_csrf" value={csrf} />
    <button className="secondary">Sign out</button>
  </form>
}

export default function InstitutionWorkspace() {
  const [view, setView] = useState<View>({ kind: 'loading' })
  const [busy, setBusy] = useState(false)
  const [message, setMessage] = useState('')

  useEffect(() => {
    const controller = new AbortController()
    const options = { signal: controller.signal }
    const changes = new BroadcastChannel('campusos-session')
    changes.onmessage = () => window.location.reload()
    async function load() {
      const me = await api.GET('/api/v1/me', options)
      if (me.response.status === 401) return setView({ kind: 'signed-out' })
      const csrf = (await api.GET('/api/v1/csrf', options)).data?.token
      if (!csrf) throw new Error()
      if (me.response.status === 403) return setView({ kind: 'denied', csrf })
      if (!me.data) throw new Error()
      const selected = me.data.activeInstitutionId
      let workspace: Workspace | undefined
      if (selected) {
        const result = await api.GET('/api/v1/workspace', {
          ...options, params: { header: { 'X-Institution-Id': selected } },
        })
        if (!result.data) throw new Error()
        workspace = result.data
      }
      setView({ kind: 'member', account: me.data, workspace, csrf })
    }
    load().catch(() => { if (!controller.signal.aborted) setView({ kind: 'unavailable' }) })
    return () => { controller.abort(); changes.close() }
  }, [])

  async function select(institutionId: string) {
    if (view.kind !== 'member') return
    setBusy(true)
    setMessage('')
    try {
      const result = await api.POST('/api/v1/me/active-institution', {
        headers: { 'X-CSRF-TOKEN': view.csrf },
        body: { institutionId, expectedActiveInstitutionId: view.account.activeInstitutionId ?? undefined },
      })
      if (!result.response.ok) {
        if ([401, 403, 409].includes(result.response.status)) return window.location.reload()
        throw new Error()
      }
      const changes = new BroadcastChannel('campusos-session')
      changes.postMessage('institution changed')
      changes.close()
      window.location.reload()
    } catch {
      setMessage('Could not switch institutions. Refresh to check your current selection.')
      setBusy(false)
    }
  }

  return <section aria-labelledby="institution-heading">
    <h2 id="institution-heading">Institution workspace</h2>
    {view.kind === 'loading' && <p>Checking your session…</p>}
    {view.kind === 'unavailable' && <p>Workspace unavailable. <button onClick={() => location.reload()}>Retry</button></p>}
    {view.kind === 'signed-out' && <>
      {new URLSearchParams(location.search).get('login') === 'failed' && <p role="alert">Sign-in could not be completed. Please try again.</p>}
      <a className="action" href="/api/login/start/keycloak">Sign in with Keycloak</a>
    </>}
    {view.kind === 'denied' && <><p>This account has no active CampusOS profile.</p><SignOut csrf={view.csrf} /></>}
    {view.kind === 'member' && <>
      {view.account.institutions?.length ? <label>Active institution
        <select value={view.account.activeInstitutionId ?? ''} disabled={busy}
          onChange={event => void select(event.target.value)}>
          <option value="" disabled>Choose an institution</option>
          {view.account.institutions.map(item => <option key={item.id} value={item.id}>{item.name}</option>)}
        </select>
      </label> : <p>You have no active institution memberships.</p>}
      {view.workspace && !busy && <><h3>Campuses</h3>
        {view.workspace.campuses?.length
          ? <ul>{view.workspace.campuses.map(campus => <li key={campus.id}>{campus.name}</li>)}</ul>
          : <p>No campuses have been added.</p>}
      </>}
      {message && <p role="alert">{message}</p>}
      {view.account.activeInstitutionId && !busy && <Administration key={view.account.activeInstitutionId}
        tenant={view.account.activeInstitutionId} csrf={view.csrf} />}
      {view.account.activeInstitutionId && !busy && <WorkflowWorkspace key={view.account.activeInstitutionId}
        tenant={view.account.activeInstitutionId} csrf={view.csrf} />}
      {view.account.activeInstitutionId && !busy && <ResourceWorkspace key={view.account.activeInstitutionId}
        tenant={view.account.activeInstitutionId} csrf={view.csrf} />}
      {view.account.activeInstitutionId && !busy && <MaintenanceWorkspace key={view.account.activeInstitutionId + '-maint'}
        tenant={view.account.activeInstitutionId} csrf={view.csrf} campuses={view.workspace?.campuses ?? []} />}
      <SignOut csrf={view.csrf} />
    </>}
  </section>
}
