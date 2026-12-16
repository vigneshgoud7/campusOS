import { useEffect, useState } from 'react'
import { createRoot } from 'react-dom/client'
import createClient from 'openapi-fetch'
import type { paths } from './api/schema'
import './style.css'
import InstitutionWorkspace from './InstitutionWorkspace'

const api = createClient<paths>()

function Environment() {
  const [status, setStatus] = useState('Checking connection…')
  const [attempt, setAttempt] = useState(0)

  useEffect(() => {
    const controller = new AbortController()
    async function check() {
      try {
        const { data } = await api.GET('/api/v1/environment', { signal: controller.signal })
        if (data?.database !== 'connected') throw new Error('Unavailable')
        setStatus('PostgreSQL connected')
      } catch {
        if (!controller.signal.aborted) setStatus('Connection unavailable')
      }
    }
    void check()
    return () => controller.abort()
  }, [attempt])

  return <main>
    <header>CampusOS</header>
    <h1>Campus workspace</h1>
    <InstitutionWorkspace />
    <section aria-label="Connection status">
      <h2>Campus API</h2><p role="status">{status}</p>
      <button onClick={() => { setStatus('Checking connection…'); setAttempt(attempt + 1) }}>Check again</button>
    </section>
  </main>
}

createRoot(document.getElementById('root')!).render(<Environment />)
