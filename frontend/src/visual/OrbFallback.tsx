import { useEffect, useRef, useState } from 'react'
import { animateOrb, OrbMotion } from './motion'
import type { OrbProps } from './Orb'

const ribbons = Array.from({ length: 92 }, (_, i) => ({
  rx: 98 - i % 7, ry: 45 + 39 * Math.cos(i / 17), angle: i * 2.25,
}))
const arms = Array.from({ length: 16 }, (_, arm) =>
  Array.from({ length: 63 }, (_, i) => {
    const radius = 13 + 1.45 * i
    const theta = arm * Math.PI / 2 + i * 0.145 + Math.floor(arm / 4) * 0.12
    return `${i === 0 ? 'M' : 'L'}${(radius * Math.cos(theta)).toFixed(1)} ${(radius * Math.sin(theta)).toFixed(1)}`
  }).join(' '),
)
const streams = Array.from({ length: 12 }, (_, lane) =>
  Array.from({ length: 25 }, (_, i) => {
    const radius = 120 - i * 4.7
    const theta = lane * Math.PI / 6 + i * (0.057 + 0.012 * Math.sin(lane))
    return `${i === 0 ? 'M' : 'L'}${(radius * Math.cos(theta)).toFixed(1)} ${(radius * Math.sin(theta)).toFixed(1)}`
  }).join(' '),
)

export default function OrbFallback({ levels, phase, demo, reduced }: OrbProps) {
  const [motion] = useState(() => new OrbMotion())
  const root = useRef<SVGSVGElement>(null)
  const globe = useRef<SVGGElement>(null)
  const vortex = useRef<SVGGElement>(null)
  const vortexArms = useRef<SVGGElement>(null)
  const convergence = useRef<SVGGElement>(null)
  const pulses = useRef<SVGGElement>(null)

  useEffect(() => {
    const svg = root.current
    const body = globe.current
    const disk = vortex.current
    const spiral = vortexArms.current
    const trails = convergence.current
    const rings = pulses.current?.querySelectorAll('circle')
    if (!svg || !body || !disk || !spiral || !trails || !rings) return
    return animateOrb(phase, dt => {
      const active = motion.step(phase, levels, dt, reduced, demo)
      const mix = motion.mix
      const t = reduced ? 0 : motion.time
      const squeeze = (1 - mix.Disconnected) * (0.026 * Math.sin(t * 0.95) + 0.009 * Math.sin(t * 0.61))
      const scale = 1 + squeeze - 0.10 * mix.Listening + 0.075 * mix.Speaking + 0.07 * motion.output
      const skew = 19 * motion.disruption * Math.sin(t * 21)
      body.setAttribute('transform', `skewX(${skew}) scale(${scale}) rotate(${t * 3.5})`)
      body.style.opacity = String(Math.max(0, 1 - mix.Thinking - mix.Connecting - 0.45 * mix.Listening))
      svg.style.opacity = String(1 - 0.78 * mix.Disconnected)
      svg.style.color = `color-mix(in srgb, #44e8ff, #ffae67 ${25 * mix.Error + 65 * motion.disruption}%)`
      disk.style.opacity = String(mix.Thinking)
      spiral.setAttribute('transform', `rotate(${t * 70})`)
      trails.style.opacity = String(mix.Connecting)
      trails.style.strokeDashoffset = String(-t * 46)
      for (let i = 0; i < rings.length; i++) {
        const inward = i < motion.inward.radii.length
        const wave = inward ? motion.inward : motion.outward
        const slot = i % wave.radii.length
        rings[i].setAttribute('r', String(wave.radii[slot] * 98))
        rings[i].style.opacity = String(wave.strengths[slot] * (inward ? mix.Listening : mix.Speaking))
      }
      return active
    })
  }, [levels, phase, demo, reduced, motion])

  return <div className="fallback">
    <svg ref={root} viewBox="-140 -140 280 280" fill="none" stroke="currentColor">
      <g ref={globe} strokeWidth=".42" strokeDasharray=".6 1.3">
        {ribbons.map(({ rx, ry, angle }) =>
          <ellipse key={angle} rx={rx} ry={ry} transform={`rotate(${angle})`} />)}
      </g>
      <g ref={vortex} opacity="0" transform="rotate(-28) scale(1 .56)" strokeWidth=".85" strokeDasharray=".8 1.8">
        <ellipse rx="115" ry="115" opacity=".34" />
        <ellipse rx="107" ry="107" opacity=".45" />
        <g ref={vortexArms}>{arms.map(path => <path key={path} d={path} />)}</g>
      </g>
      <g ref={convergence} opacity="0" strokeWidth="1.5" strokeDasharray="2 7 1 4">
        {streams.map(path => <path key={path} d={path} />)}
        <circle r="8" strokeDasharray="1 2" />
      </g>
      <g ref={pulses}>
        {Array.from({ length: motion.inward.radii.length + motion.outward.radii.length }, (_, i) =>
          <circle key={i} style={{ opacity: 0 }} strokeWidth={i < motion.inward.radii.length ? 1.6 : 2.8}
            strokeDasharray={i < motion.inward.radii.length ? '1 2.6' : '2 1.9'} />)}
      </g>
    </svg>
  </div>
}
