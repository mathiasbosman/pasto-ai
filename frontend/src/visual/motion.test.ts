import { describe, expect, it } from 'vitest'
import type { Phase } from '../voice/types'
import { demoLevel } from './demo'
import { OrbMotion } from './motion'

const silence = { input: 0, output: 0 }
const dt = 1 / 36

function advance(motion: OrbMotion, phase: Phase, frames: number, levels = silence) {
  let active = true
  for (let frame = 0; frame < frames; frame++) active = motion.step(phase, levels, dt, false)
  return active
}

describe('orb motion', () => {
  it('carries microphone pulses inward and playback pulses outward', () => {
    const listener = new OrbMotion()
    const speaker = new OrbMotion()
    const levels = { input: 0.6, output: 0.8 }
    advance(listener, 'Listening', 5, levels)
    advance(speaker, 'Speaking', 5, levels)
    expect(listener.inward.strengths[0]).toBeGreaterThan(0.3)
    expect(speaker.outward.strengths[0]).toBeGreaterThan(0.3)
    const inward = listener.inward.radii[0]
    const outward = speaker.outward.radii[0]

    advance(listener, 'Listening', 8)
    advance(speaker, 'Speaking', 8)
    expect(listener.inward.radii[0]).toBeLessThan(inward)
    expect(speaker.outward.radii[0]).toBeGreaterThan(outward)
  })

  it('does not send speaking waves from microphone levels or during playback silence', () => {
    const motion = new OrbMotion()
    advance(motion, 'Speaking', 55, { input: 1, output: 0 })
    expect([...motion.outward.strengths]).toEqual([0, 0, 0, 0])
    advance(motion, 'Speaking', 8, { input: 0, output: 0.7 })
    expect(Math.max(...motion.outward.strengths)).toBeGreaterThan(0.3)
    advance(motion, 'Speaking', 50)
    expect([...motion.outward.strengths]).toEqual([0, 0, 0, 0])
  })

  it('uses a single brief disruption and stops rendering once resting states settle', () => {
    const motion = new OrbMotion()
    advance(motion, 'Error', 6)
    expect(motion.disruption).toBeGreaterThan(0.45)
    expect(advance(motion, 'Error', 80)).toBe(false)
    expect(motion.disruption).toBe(0)
    expect(advance(motion, 'Disconnected', 80)).toBe(false)
    expect(motion.mix.Disconnected).toBeCloseTo(1)
  })

  it('keeps state-specific shapes without advancing time in reduced motion', () => {
    const motion = new OrbMotion()
    expect(motion.step('Thinking', silence, 2, true)).toBe(false)
    expect(motion.mix.Thinking).toBe(1)
    expect(motion.step('Speaking', { input: 1, output: 1 }, 2, true)).toBe(false)
    expect(motion.mix.Thinking).toBe(0)
    expect(motion.mix.Speaking).toBe(1)
    expect(motion.time).toBe(0)
    expect(motion.output).toBe(0)
  })

  it('simulates speech with pauses and different cadences for both directions', () => {
    expect(demoLevel('Listening', 0.3)).toBe(0)
    expect(demoLevel('Speaking', 0.3)).toBeGreaterThan(0.3)
    expect(demoLevel('Listening', 2.72)).toBeGreaterThan(0)
    expect(demoLevel('Speaking', 2.72)).toBeGreaterThan(0)
    expect(demoLevel('Listening', 3.8)).toBe(0)
    expect(demoLevel('Speaking', 4.4)).toBe(0)
    expect(demoLevel('Thinking', 0.3)).toBe(0)
  })
})
