import { ArrowRight, BatteryCharging, X } from 'lucide-react'
import type { Visualization } from './data'

const format = new Intl.NumberFormat(undefined, { maximumFractionDigits: 2 })

function Reading({ value, unit }: { value: number; unit?: string }) {
  return <div className="reading">{format.format(value)} <span>{unit}</span></div>
}

function Content({ view }: { view: Visualization }) {
  switch (view.kind) {
    case 'metric': return <Reading value={view.value} unit={view.unit} />
    case 'gauge': {
      const percent = Math.max(0, Math.min(1, (view.value - view.min) / (view.max - view.min)))
      return <>
        <Reading value={view.value} unit={view.unit}/>
        <progress aria-label={view.title} value={percent} max={1}/>
        <div className="range"><span>{format.format(view.min)}</span><span>{format.format(view.max)}</span></div>
      </>
    }
    case 'battery': return <>
      <div className="flex items-center gap-3"><BatteryCharging size={22}/><Reading value={view.value} unit="%"/></div>
      <progress aria-label="Battery level" value={view.value} max={100}/>
    </>
    case 'line': {
      const min = Math.min(...view.values)
      const max = Math.max(...view.values)
      const points = view.values.map((value, i) => {
        const x = 4 + 232 * i / Math.max(1, view.values.length - 1)
        const y = 42 - (max === min ? 0.5 : (value - min) / (max - min)) * 38
        return `${x},${y}`
      })
      return <>
        <Reading value={view.values[view.values.length - 1]} unit={view.unit}/>
        <svg viewBox="0 0 240 48" role="img" aria-label="Readings in time order">
          <polyline points={points.length === 1 ? `4,23 236,23` : points.join(' ')}
            fill="none" stroke="currentColor" strokeWidth="2"/>
        </svg>
        <div className="range"><span>Min {format.format(min)}</span><span>Max {format.format(max)}</span></div>
      </>
    }
    case 'energyFlow': return <ul className="flows">
      {view.flows.map(({ from, to, value }, i) => {
        const [source, target] = value < 0 ? [to, from] : [from, to]
        return <li key={i}>
          <div className="flex items-center gap-2">{source}<ArrowRight size={14}/>{target}</div>
          <strong>{format.format(Math.abs(value))} {view.unit}</strong>
        </li>
      })}
    </ul>
  }
}

export default function VisualizationPanel({ view, dismiss, demo = false }: { view: Visualization; dismiss(): void; demo?: boolean }) {
  return <aside className="panel data-panel" aria-label={demo ? 'Visualization preview' : 'Current reading'}>
    <div className="flex items-center justify-between gap-2">
      <h2>{view.title}</h2><button className="close" aria-label="Dismiss reading" onClick={dismiss}><X size={18}/></button>
    </div>
    {demo && <p className="fictional-data">Fictional demo data</p>}
    <Content view={view}/>
  </aside>
}
