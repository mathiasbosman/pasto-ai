import type { Levels, Phase } from '../voice/types'
import { demoLevel } from './demo'

const waveCount = 4
const animatedShapes = ['Listening', 'Speaking', 'Thinking', 'Connecting', 'Error', 'Disconnected'] as const
const approach = (value: number, target: number, rate: number, dt: number) =>
  target + (value - target) * Math.exp(-rate * dt)

class WaveTrain {
  readonly radii = new Float32Array(waveCount)
  readonly strengths = new Float32Array(waveCount)
  private born = new Float64Array(waveCount).fill(-Infinity)
  private peaks = new Float32Array(waveCount)
  private slot = 0
  private lastPulse = -Infinity

  update(time: number, level: number, active: boolean, inward: boolean, reduced: boolean) {
    const duration = inward ? 1.12 : 0.85
    const elapsed = time - this.lastPulse
    const sound = active && level > 0.065 && elapsed >= (inward ? 0.30 : 0.23)
    const standby = active && inward && elapsed >= 1.3
    if (reduced) {
      this.born.fill(-Infinity)
      this.lastPulse = -Infinity
    } else if (sound || standby) {
      this.born[this.slot] = this.lastPulse = time
      this.peaks[this.slot] = sound ? 0.28 + 0.72 * level : 0.25
      this.slot = (this.slot + 1) % waveCount
    }

    for (let i = 0; i < waveCount; i++) {
      const age = Math.min(1, (time - this.born[i]) / duration)
      const radius = inward ? 1.16 - 1.04 * age : 0.18 + 1.18 * age
      this.radii[i] = reduced ? (inward ? 0.42 + i * 0.21 : 0.39 + i * 0.28) : radius
      this.strengths[i] = reduced
        ? (active && i < 3 ? (inward ? 0.28 : 0.33) - i * 0.055 : 0)
        : this.peaks[i] * Math.min(1, age * 10, (1 - age) * 4)
    }
  }
}

export class OrbMotion {
  readonly mix = { Listening: 0, Speaking: 0, Thinking: 0, Connecting: 0, Error: 0, Disconnected: 0 }
  readonly inward = new WaveTrain()
  readonly outward = new WaveTrain()
  time = 0
  age = 0
  input = 0
  output = 0
  disruption = 0
  private phase: Phase = 'Idle'

  step(phase: Phase, levels: Levels, dt: number, reduced: boolean, demo = false) {
    if (phase !== this.phase) {
      this.phase = phase
      this.age = 0
    }
    const listening = phase === 'Listening'
    const speaking = phase === 'Speaking'
    if (!reduced) {
      this.time += dt
      this.age += dt
    }
    for (const shape of animatedShapes) {
      const target = phase === shape ? 1 : 0
      this.mix[shape] = reduced ? target : approach(this.mix[shape], target, 5.2, dt)
    }
    const sample = demo ? demoLevel(phase, this.age) : 0
    this.input = reduced ? 0 : approach(this.input, listening ? (demo ? sample : levels.input) : 0, 17, dt)
    this.output = reduced ? 0 : approach(this.output, speaking ? (demo ? sample : levels.output) : 0, 21, dt)
    this.inward.update(this.time, this.input, listening, true, reduced)
    this.outward.update(this.time, this.output, speaking, false, reduced)
    const envelope = Math.max(0, Math.min(this.age * 9, (1.1 - this.age) * 1.16))
    const flash = reduced ? 0.40 : envelope
    this.disruption = phase === 'Error' ? flash : reduced ? 0 : approach(this.disruption, 0, 10, dt)
    return !reduced && !((phase === 'Disconnected' || phase === 'Error') && this.age >= 2.2)
  }
}

// Drive the demand-rendered canvas and the SVG with the same clock, including after tab switches.
export function animateOrb(phase: Phase, draw: (dt: number) => boolean) {
  const period = 1000 / (phase === 'Idle' ? 24 : 36)
  let timer: number | undefined
  let last = performance.now()

  function tick() {
    const now = performance.now()
    const active = draw(Math.min(0.08, (now - last) / 1000))
    last = now
    if (active && !document.hidden) timer = window.setTimeout(tick, period)
  }

  function sync() {
    window.clearTimeout(timer)
    last = performance.now()
    if (!document.hidden) tick()
  }

  sync()
  document.addEventListener('visibilitychange', sync)
  return () => {
    window.clearTimeout(timer)
    document.removeEventListener('visibilitychange', sync)
  }
}
