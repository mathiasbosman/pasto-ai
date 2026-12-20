import { Component, lazy, Suspense, useState, type ReactNode } from 'react'
import type { Phase, Levels } from '../voice/types'
import OrbFallback from './OrbFallback'

export interface OrbProps { phase: Phase; levels: Levels; demo: boolean; reduced: boolean }

const ParticleCanvas = lazy(() => import('./ParticleCanvas'))

class Boundary extends Component<{ children: ReactNode; fallback: ReactNode }> {
  state = { failed: false }
  static getDerivedStateFromError() { return { failed: true } }
  render() { return this.state.failed ? this.props.fallback : this.props.children }
}

export default function Orb(props: OrbProps) {
  const fallback = <OrbFallback {...props} />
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
