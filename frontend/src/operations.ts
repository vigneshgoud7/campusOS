import { useCallback, useEffect, useState } from 'react'

export type Theme = 'SYSTEM' | 'LIGHT' | 'DARK'
export type View = 'subjects' | 'timetable' | 'overview' | 'calendar' | 'requests' | 'approvals' | 'maintenance' | 'resources' | 'analytics' | 'audit' | 'workflows' | 'notifications' | 'settings' | 'administration' | 'graph-workflows' | 'resource-policies' | 'maintenance-outages'
export type Profile = {memberId:string; resourceCreationCampuses:string[]; displayName: string; theme: Theme; roles: string[]; views: View[]}
export type Campus = {id: string; name: string}
export type Day = {day: string; count: number}
export type Event = {id: string; action: string; targetKind: string; targetId: string; label: string; actorName?: string; occurredAt: string}
export type Notice = {id: string; summary: string; read: boolean; sequence: number}
export type Inbox = {items: Notice[]; unread: number}
export type SearchHit = {id: string; kind: View; title: string; context: string}
export type RequestItem = {
  id: string; title: string; workflowName: string; workflowVersion: number; state: string; submittedAt: string;
  resourceName?: string; startAt?: string; endAt?: string; cancellable: boolean
}
export type BookingDetails = {kind:string; attendees:number; course?:string; sectionId?:string}
export type RequestDetail = {request: RequestItem; purpose: string; timeline: Event[]; booking?:BookingDetails; sectionLabel?:string}
export type Task = {id: string; requestId: string; title: string; purpose: string; stage: string; resourceName?: string; requesterName: string; startAt?: string; endAt?: string; version: number; dueAt?: string; bookingKind?:string; course?:string; sectionLabel?:string; attendees?:number; capacity?:number}
export type Resource = {
  id: string; name: string; type: string; campusName: string; campusId: string; departmentId?: string;
  capacity: number; status: string; version: number; editable: boolean; workspaceWorkflowId?: string
}
export type CalendarEntry = {id: string; resourceId: string; resourceName: string; startAt: string; endAt?: string; state: 'CONFIRMED' | 'CLOSED' | 'SCHEDULED'}
export type Ticket = {
  id: string; campusId: string; campusName: string; resourceId?: string; resourceName?: string; location?: string;
  category: string; description: string; priority: string; state: string; assigneeId?:string; reporterId:string; assigneeName?: string; dueAt?: string;
  version: number; transitions: string[]
}
export type TicketEvent = {fromState?: string; toState: string; notes?: string; occurredAt: string}
export type Technician = {id:string; displayName:string}
export type Metric = {key: string; count: number}
export type Analytics = {activity: Day[]; requests: Metric[]; maintenance: Metric[]; resources: Metric[]}
export type Overview = {
  totals: {resources: number; requests: number; approvals: number; maintenance: number; unread: number};
  requests: RequestItem[]; approvals: Task[]; tickets: Ticket[]; notifications: Notice[]; activity: Day[]
}
export type Outcome = {id: string; state: string}
export type Stage = {label: string; role: string; scope: string}
export type Definition = {id:string; name:string; departmentId?:string; version:number; published?:number; stages:Stage[]}
export type Template = {id:string; name:string; departmentId?:string; number:number; bookingOnly:boolean; reviewSteps:string[]}
export type Department = {id:string; name:string; campusName:string}

export class ApiError extends Error {
  constructor(readonly status: number, message: string) { super(message) }
}

export type WorkspaceApi = <T>(path: string, options?: {method?: string; body?: unknown; signal?: AbortSignal; key?: string; decision?: boolean}) => Promise<T>

export function useWorkspaceApi(tenant: string, csrf: string): WorkspaceApi {
  return useCallback(async <T>(path: string, options: Parameters<WorkspaceApi>[1] = {}) => {
    const headers: Record<string,string> = {Accept: 'application/json', 'X-Institution-Id': tenant}
    if (options.method && options.method !== 'GET') headers['X-CSRF-TOKEN'] = csrf
    if (options.body !== undefined) headers['Content-Type'] = 'application/json'
    if (options.key) headers['Idempotency-Key'] = options.key
    const response = await fetch('/api/v1/operations' + path, {
      method: options.method, headers, signal: options.signal,
      body: options.body === undefined ? undefined : JSON.stringify(options.body),
    })
    if (response.status === 401) {
      window.location.reload()
      throw new ApiError(401, 'Your session expired.')
    }
    const data = response.status === 204 ? undefined : await response.json().catch(() => undefined)
    if (!response.ok && !(options.decision && response.status === 409 && data?.state === 'ALLOCATION_CONFLICT')) {
      const detail = data?.detail ?? (response.status === 403 ? 'You do not have access to this action.' :
        response.status === 409 ? 'The record changed. Refresh this view and try again.' : 'CampusOS could not complete the request.')
      throw new ApiError(response.status, detail)
    }
    return data as T
  }, [tenant, csrf])
}

type Remote<T> = {data?: T; error?: string; loading: boolean; reload: () => void}

export function useRemote<T>(api: WorkspaceApi, path: string | null, interval?: number): Remote<T> {
  const [revision, changeRevision] = useState(0)
  const [state, setState] = useState<{path: string; data?: T; error?: string; revision: number}>()
  const reload = useCallback(() => changeRevision(n => n + 1), [])
  useEffect(() => {
    if (!path) return
    const controller = new AbortController()
    async function load() {
      if (!path) return
      try {
        const data = await api<T>(path, {signal:controller.signal})
        if (!controller.signal.aborted) setState({path,data,revision})
      } catch (error) {
        if (!controller.signal.aborted) setState(prev => ({path, data:prev?.path === path ? prev.data : undefined,
          error:error instanceof Error ? error.message : 'Connection unavailable.', revision}))
      }
    }
    void load()
    const timer = interval ? window.setInterval(() => {
      if (document.visibilityState === 'visible') void load()
    },interval) : undefined
    return () => { controller.abort(); window.clearInterval(timer) }
  },[api,path,revision,interval])
  const current = state?.path === path ? state : undefined
  return {data:current?.data,error:current?.error,loading:!!path && current?.revision !== revision,reload}
}

export function words(value = '') {
  return value.toLowerCase().replaceAll('_',' ').replace(/^./, first => first.toUpperCase())
}

export function date(value?: string, options: Intl.DateTimeFormatOptions = {month:'short',day:'numeric',hour:'numeric',minute:'2-digit'}) {
  return value ? new Intl.DateTimeFormat(undefined,options).format(new Date(value)) : '—'
}

export function dateValue(value: FormDataEntryValue | null) {
  if (typeof value !== 'string' || !value) return undefined
  const time = new Date(value)
  if (Number.isNaN(time.getTime())) throw new Error('Enter a valid date and time.')
  return time.toISOString()
}

export const value = (data: FormData, key: string) => String(data.get(key) ?? '').trim()
