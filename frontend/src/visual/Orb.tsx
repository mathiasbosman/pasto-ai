import { Component, lazy, Suspense, useEffect, useState, type ReactNode } from 'react'
import type { Phase, Levels } from '../voice/types'

export interface OrbProps { phase: Phase; levels: Levels; demo: boolean; reduced: boolean }

const ParticleCanvas = lazy(() => import('./ParticleCanvas'))

class Boundary extends Component<{ children: ReactNode; fallback: ReactNode }> {
  state = { failed: false }
  static getDerivedStateFromError() { return { failed: true } }
  render() { return this.state.failed ? this.props.fallback : this.props.children }
}

function Fallback({ levels, phase, demo, reduced }: OrbProps) {
  const [pulse, setPulse] = useState(0)
  useEffect(() => {
    if (reduced || (phase !== 'Listening' && phase !== 'Speaking')) return
    const timer = window.setInterval(() => setPulse(demo ? 0.45 + 0.4*Math.sin(performance.now()/200)
      : phase === 'Listening' ? levels.input : levels.output), 70)
    return () => { clearInterval(timer); setPulse(0) }
  }, [levels, phase, demo, reduced])
  return <div className="fallback" style={{ scale: 1 + pulse * 0.15 }}>
    <svg viewBox="-110 -110 220 220" fill="none" stroke="currentColor" strokeWidth=".42" strokeDasharray=".6 1.3">
      {Array.from({ length: 92 }, (_, i) =>
        <ellipse key={i} rx={98 - i%7} ry={45 + 39*Math.cos(i/17)} transform={`rotate(${i*2.25})`} />)}
    </svg>
  </div>
}

export default function Orb(props: OrbProps) {
  const fallback = <Fallback {...props} />
  const [webgl] = useState(() => {
    try {
      const context = document.createElement('canvas').getContext('webgl2')
      context?.getExtension('WEBGL_lose_context')?.loseContext()
      return !!context
    } catch { return false }
  })
  return <div className="orb" aria-hidden="true">
    <div className="aura" />
    {webgl ? <Boundary fallback={fallback}>
      <Suspense fallback={fallback}><ParticleCanvas {...props} /></Suspense>
    </Boundary> : fallback}
  </div>
}
