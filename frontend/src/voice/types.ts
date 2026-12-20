import type { Visualization } from '../visual/data'

export const phases = ['Idle', 'Connecting', 'Listening', 'Thinking', 'Speaking', 'Error', 'Disconnected'] as const
export type Phase = typeof phases[number]
export type VoiceMode = 'realtime' | 'pipeline'
export type PipelineStage = 'STT' | 'LLM' | 'TTS'
export type PipelineStatus = 'ready' | 'recording' | 'sending' | PipelineStage | 'playing'

export interface Config {
  csrf: string
  configured: boolean
  idleSeconds: number
  maxSeconds: number
  model: string
  voice: string
  defaultProvider?: VoiceMode
  pipeline?: {
    configured: boolean
    sttConfigured: boolean
    llmConfigured: boolean
    ttsConfigured: boolean
    sttModel: string
    sttLanguage: string
    llmProvider: 'OLLAMA' | 'OPENAI_COMPATIBLE'
    llmModel: string
    ttsVoice: string
  }
}

export type Line = { id: string; speaker: 'You' | 'Pasto'; text: string }
export interface Levels { input: number; output: number }
export interface Session {
  start(device: string): Promise<void>
  stop(): void
  mute(muted: boolean): void
  toggleRecording?(): void
}
export interface SessionEvents {
  phase(state: Phase): void
  transcript(line: Line, append: boolean): void
  ended(state: Phase, message: string): void
  visualization?(view: Visualization | null): void
  pipelineStatus?(status: PipelineStatus): void
  latency?(stage: PipelineStage, millis: number): void
  notice?(message: string): void
}
