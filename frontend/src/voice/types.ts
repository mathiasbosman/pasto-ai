import type { Visualization } from '../visual/data'

export const phases = ['Idle', 'Connecting', 'Listening', 'Thinking', 'Speaking', 'Error', 'Disconnected'] as const
export type Phase = typeof phases[number]

export interface Config {
  csrf: string
  configured: boolean
  idleSeconds: number
  maxSeconds: number
  model: string
  voice: string
}

export type Line = { id: string; speaker: 'You' | 'Pasto'; text: string }
export interface Levels { input: number; output: number }
export interface Session {
  start(device: string): Promise<void>
  stop(): void
  mute(muted: boolean): void
}
export interface SessionEvents {
  phase(state: Phase): void
  transcript(line: Line, append: boolean): void
  ended(state: Phase, message: string): void
  visualization?(view: Visualization | null): void
}
