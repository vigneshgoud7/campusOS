import { useEffect, useId, useRef, type ReactNode } from 'react'
import { date, words, type Day } from './operations'

const paths = {
  logo:'M3 9l9-5 9 5-9 5-9-5Z M6 11v6c3.6 2.5 8.4 2.5 12 0v-6 M21 9v7',
  overview:'M3 3h7v7H3z M14 3h7v4h-7z M14 11h7v10h-7z M3 14h7v7H3z',
  calendar:'M7 3v4m10-4v4M3 10h18M5 5h14a2 2 0 012 2v12a2 2 0 01-2 2H5a2 2 0 01-2-2V7a2 2 0 012-2z M8 15h2m4 0h2',
  requests:'M7 3h8l4 4v14H5V3h2Zm7 0v5h5M8 12h8m-8 4h6',
  approvals:'m8 12 3 3 5-5M9 4H5v17h14V4h-4M9 2h6v5H9z',
  maintenance:'M14 6a5 5 0 0 0-6.4 6.4l-4 4a2.1 2.1 0 0 0 3 3l4-4A5 5 0 0 0 17 9l-3 3-2-2 3-3Z',
  resources:'M4 4h16v16H4z M4 9h16M9 9v11M13 13h4m-4 3h4',
  analytics:'M3 3v18h18M8 16v-4m5 4V6m5 10V9',
  audit:'M12 22s7-3 7-10V5l-7-3-7 3v7c0 7 7 10 7 10Z M9 12l2 2 4-4',
  workflows:'M3 3h6v6H3zM15 3h6v6h-6zM9 15h6v6H9zM9 6h6M6 9v4h6v2',
  notifications:'M18 8a6 6 0 0 0-12 0c0 7-3 7-3 9h18c0-2-3-2-3-9m-8 12a2 2 0 0 0 4 0',
  settings:'M12 8a4 4 0 1 0 0 8 4 4 0 0 0 0-8Zm-2-5h4l1 3 3 1 3 2v5l-3 2-3 1-1 4h-4l-1-4-3-1-3-2V9l3-2 3-1 1-3Z',
  administration:'M16 21v-2.5A3.5 3.5 0 0 0 12.5 15h-6A3.5 3.5 0 0 0 3 18.5V21 M9.5 11.5a3.5 3.5 0 1 0 0-7 3.5 3.5 0 0 0 0 7ZM17 5a3.5 3.5 0 0 1 0 7m4 9v-2a4 4 0 0 0-3-4',
  search:'M10.5 18a7.5 7.5 0 1 0 0-15 7.5 7.5 0 0 0 0 15Zm5.5-2 5 5',
  menu:'M3 5h18M3 12h18M3 19h18',collapse:'M4 4h16v16H4z M9 4v16m7-11-3 3 3 3',
  campus:'M3 21h18M4 9l8-5 8 5v2H4V9Zm2 2v7m4-7v7m4-7v7m4-7v7M3 18h18',
  chevronDown:'m6 9 6 6 6-6',chevronRight:'m9 6 6 6-6 6',chevronLeft:'m15 6-6 6 6 6',chevronUp:'m6 15 6-6 6 6',
  arrow:'M4 12h15m-6-6 6 6-6 6',arrowUpRight:'M7 17 17 7M7 7h10v10',
  plus:'M12 5v14M5 12h14',close:'m6 6 12 12M18 6 6 18',
  sun:'M12 8a4 4 0 1 0 0 8 4 4 0 0 0 0-8Zm0-6v2m0 16v2M2 12h2m16 0h2M5 5l1 1m12 12 1 1M5 19l1-1M18 6l1-1',
  moon:'M21 13A9 9 0 0 1 11 3a9 9 0 1 0 10 10Z',
  monitor:'M3 4h18v13H3z M8 21h8m-4-4v4',
  logout:'M12 4H4v16h8m-2-8h11m-4-4 4 4-4 4',
  clock:'M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18Zm0-14v6l4 2',
  check:'m4 12 5 5L20 6',
  refresh:'M20 6v5h-5M4 18v-5h5m-5 0a8 8 0 0 1 14-6l2 4m0 0a8 8 0 0 1-14 6l-2-4',
  info:'M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18Zm0-10v5m0-8h.01',
  pencil:'m4 16-1 5 5-1L20 8l-4-4L4 16Zm10-10 4 4',
  chart:'M4 20h16M7 16v-4m5 4v-8m5 8V4',filter:'M4 6h16M7 12h10m-7 6h4',
  user:'M5 21v-2a4 4 0 0 1 4-4h6a4 4 0 0 1 4 4v2M12 11a4 4 0 1 0 0-8 4 4 0 0 0 0 8Z',
  layers:'m12 3 9 5-9 5-9-5 9-5ZM3 12l9 5 9-5M3 16l9 5 9-5',
} as const

export type IconName = keyof typeof paths
export function Icon({name,size=20}:{name:IconName;size?:number}) {
  return <svg aria-hidden="true" width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.65" strokeLinecap="round" strokeLinejoin="round"><path d={paths[name]}/></svg>
}
export function Badge({state}:{state:string}) {
  return <span className={'badge badge-' + state.toLowerCase().replaceAll('_','-')}><span />{words(state)}</span>
}
export function Brand() {
  return <span className="brand"><span className="brand-mark"><Icon name="logo" size={23}/></span><span className="brand-text">Campus<span>OS</span><small>OPERATIONS PLATFORM</small></span></span>
}
export function Empty({icon='layers',title,description,action}:{icon?:IconName;title:string;description?:string;action?:ReactNode}) {
  return <div className="empty"><span className="empty-icon"><Icon name={icon} size={24}/></span><strong>{title}</strong>{description && <p>{description}</p>}{action}</div>
}
export function Loading({label='Loading workspace'}:{label?:string}) {
  return <div className="skeleton" aria-busy="true" aria-label={label}><span/><span/><span/></div>
}
export function ErrorState({message,retry}:{message:string;retry?:()=>void}) {
  return <div className="error-state" role="alert"><Icon name="info"/><span>{message}</span>{retry && <button className="button secondary compact" onClick={retry}>Try again</button>}</div>
}
export function PageTitle({title,description,action}:{title:string;description?:string;action?:ReactNode}) {
  return <header className="page-title"><div><h1>{title}</h1>{description && <p>{description}</p>}</div>{action && <div className="page-action">{action}</div>}</header>
}
export function Panel({title,subtitle,action,children,className=''}:{title:string;subtitle?:string;action?:ReactNode;children:ReactNode;className?:string}) {
  return <section className={'panel '+className}><div className="panel-head"><div><h2>{title}</h2>{subtitle && <p>{subtitle}</p>}</div>{action}</div>{children}</section>
}
export function Dialog({title,children,onClose,wide=false}:{title:string;children:ReactNode;onClose:()=>void;wide?:boolean}) {
  const ref=useRef<HTMLDialogElement>(null)
  const titleId=useId()
  useEffect(() => {
    const dialog=ref.current
    dialog?.showModal()
    return () => dialog?.close()
  },[])
  return <dialog ref={ref} aria-labelledby={titleId} className={wide?'modal wide':'modal'}
    onCancel={event=>{event.preventDefault();onClose()}} onClick={event=>{if(event.target===ref.current)onClose()}}>
    <div className="modal-body"><header><h2 id={titleId}>{title}</h2><button className="icon-button" aria-label="Close dialog" onClick={onClose}><Icon name="close"/></button></header>{children}</div>
  </dialog>
}
export function Chart({days}:{days:Day[]}) {
  const max=Math.max(1,...days.map(d=>d.count))
  const dashes=[...new Set([max,Math.ceil(max*.75),Math.ceil(max*.5),Math.ceil(max*.25),0])]
  return <div className="chart" role="img" aria-label={days.map(d=>date(d.day+'T12:00:00',{month:'short',day:'numeric'})+' '+d.count).join(', ') || 'No requests in this period'}>
    <div className="chart-axis" aria-hidden="true">{dashes.map(n=><span key={n}>{n}</span>)}</div>
    <div className="chart-area" aria-hidden="true"><div className="chart-grid">{dashes.map(n=><span key={n}/>)}</div>
      <div className="chart-bars">{days.map((d,i)=><div className="chart-column" key={d.day} title={d.day+' · '+d.count}>
        <div className={d.count>0?'chart-bar':'chart-bar zero'} style={{height:d.count/max*100+'%'}} />
        <span>{days.length<9 ? date(d.day+'T12:00:00',{weekday:'short'}) : (i===0 || i===days.length-1 || i%Math.ceil(days.length/5)===0 ? date(d.day+'T12:00:00',{month:'short',day:'numeric'}) : '')}</span>
      </div>)}</div></div>
  </div>
}
export function initials(name: string) { return name.trim().split(/\s+/).slice(0,2).map(piece=>piece[0]).join('').toUpperCase() || 'C' }
