import { MAX_RECORD_SECONDS, PipelineAudio } from './pipelineAudio'
import type { Config, Levels, Phase, PipelineStage, Session, SessionEvents } from './types'
import type { Visualization } from '../visual/data'

type PipelineEvent =
  | { type: 'stage'; stage: PipelineStage }
  | { type: 'timing'; stage: PipelineStage; millis: number }
  | { type: 'error'; stage: PipelineStage; millis: number; code: string }
  | { type: 'transcript'; text: string }
  | { type: 'reply'; text: string; visualization?: Visualization }
  | { type: 'empty' }
  | { type: 'audio'; audio: string }

const stageNames = { STT: 'Whisper', LLM: 'the language model', TTS: 'Piper' }

function requestError(status: number) {
  switch (status) {
    case 401:
    case 403: return 'Sign in again to start a voice session.'
    case 409: return 'A voice session or turn is already running. End it before reconnecting.'
    case 410: return 'The voice session ended. Start a new session.'
    case 429: return 'Hourly voice session limit reached. Try again later.'
    case 503: return 'Configure Whisper, the language model and Piper on the server.'
    default: return 'Could not exchange audio with Pasto. Check the connection and try again.'
  }
}

function stageError(stage: PipelineStage, code: string) {
  switch (code) {
    case 'TIMEOUT': return 'Timed out waiting for ' + stageNames[stage] + '. Try again or check its timeout.'
    case 'REJECTED': return 'The request to ' + stageNames[stage] + ' was rejected. Check the model, voice or access settings.'
    default: return 'Could not complete the request to ' + stageNames[stage] + '. Test its connection in Settings.'
  }
}

export class PipelineSession implements Session {
  private controller = new AbortController()
  private audio?: PipelineAudio
  private stream?: MediaStream
  private path?: string
  private timer?: number
  private recordTimer?: number
  private started = 0
  private lastActivity = 0
  private lastReport = 0
  private recording = false
  private busy = false
  private ready = false
  private muted = false

  constructor(private config: Config, private levels: Levels, private events: SessionEvents) {}

  private get stopped() { return this.controller.signal.aborted }

  private post(suffix: string, body?: ArrayBuffer) {
    const ending = suffix === '/end'
    return fetch(this.path + suffix, {
      method: 'POST', body, keepalive: ending, redirect: 'error',
      signal: ending ? undefined : this.controller.signal,
      headers: { 'X-CSRF-TOKEN': this.config.csrf, ...(body ? { 'Content-Type': 'application/octet-stream' } : {}) },
    })
  }

  private finish(phase: Phase, message: string) {
    if (this.stopped) return
    this.stop()
    this.events.ended(phase, message)
  }

  async start(device: string) {
    if (!window.isSecureContext || !navigator.mediaDevices?.getUserMedia) {
      this.finish('Error', 'Microphone access requires HTTPS or localhost.')
      return
    }
    try {
      this.audio = new PipelineAudio(this.levels)
      await this.audio.resume()
      if (this.stopped) return
      const stream = await navigator.mediaDevices.getUserMedia({
        audio: { deviceId: device ? { exact: device } : undefined, echoCancellation: true, noiseSuppression: true },
      })
      if (this.stopped) {
        stream.getTracks().forEach(track => track.stop())
        return
      }
      this.stream = stream
      stream.getAudioTracks().forEach(track => {
        track.enabled = false
        track.onended = () => this.finish('Disconnected', 'Microphone disconnected.')
      })
      await this.audio.attach(stream)
      if (this.stopped) return
      this.path = '/api/sessions/' + crypto.randomUUID()
      const response = await this.post('/pipeline').catch(() => undefined)
      if (this.stopped) return
      if (!response) return this.finish('Disconnected', 'Could not reach Pasto. Check the connection and try again.')
      if (!response.ok) return this.finish('Error', requestError(response.status))
      this.started = this.lastActivity = this.lastReport = Date.now()
      this.timer = window.setInterval(this.checkLimits, 1000)
      this.showReady()
    } catch (error) {
      const reason = error instanceof DOMException ? error.name : ''
      this.finish('Error', reason === 'NotAllowedError' ? 'Allow microphone access in browser settings.'
        : ['NotFoundError', 'NotReadableError', 'OverconstrainedError'].includes(reason)
          ? 'Microphone unavailable. Check your input device.' : 'Could not start audio capture. Check the browser and input device.')
    }
  }

  private showReady() {
    this.ready = true
    this.lastActivity = Date.now()
    this.events.phase('Idle')
    this.events.pipelineStatus?.('ready')
  }

  toggleRecording() {
    if (this.stopped || !this.ready || this.busy) return
    if (this.recording) {
      void this.sendTurn()
      return
    }
    if (this.muted) return
    this.recording = true
    this.lastActivity = Date.now()
    this.events.notice?.('')
    this.audio?.record()
    this.enableInput()
    this.events.phase('Listening')
    this.events.pipelineStatus?.('recording')
    this.recordTimer = window.setTimeout(() => void this.sendTurn(), MAX_RECORD_SECONDS * 1000)
  }

  private async sendTurn() {
    if (!this.recording || !this.audio || this.stopped) return
    this.recording = false
    this.busy = true
    this.enableInput()
    window.clearTimeout(this.recordTimer)
    this.events.phase('Thinking')
    this.events.pipelineStatus?.('sending')
    try {
      const pcm = await this.audio.finish()
      if (this.stopped) return
      if (!pcm.byteLength) {
        this.events.notice?.('No audio captured. Record another turn.')
        this.showReady()
        return
      }
      const response = await this.post('/turns', pcm)
      if (this.stopped) return
      if (!response.ok) return this.finish('Error', requestError(response.status))
      await this.readTurn(response)
    } catch {
      this.finish('Disconnected', 'The voice turn was interrupted. Start a new session to retry.')
    } finally {
      this.busy = false
    }
  }

  private async readTurn(response: Response) {
    if (!response.body) throw new Error()
    const reader = response.body.getReader()
    const decoder = new TextDecoder()
    const id = crypto.randomUUID()
    let pending = ''
    try {
      while (!this.stopped) {
        const { done, value } = await reader.read()
        if (done) break
        pending += decoder.decode(value, { stream: true })
        if (pending.length > 6 * 1024 * 1024) throw new Error()
        let end: number
        while (!this.stopped && (end = pending.indexOf('\n')) >= 0) {
          const event: PipelineEvent = JSON.parse(pending.slice(0, end))
          pending = pending.slice(end + 1)
          if (await this.receive(event, id)) {
            if (!this.stopped) this.showReady()
            return
          }
        }
      }
      if (!this.stopped) throw new Error()
    } finally {
      void reader.cancel().catch(() => {})
      reader.releaseLock()
    }
  }

  private async receive(event: PipelineEvent, id: string): Promise<boolean> {
    switch (event.type) {
      case 'stage': this.events.pipelineStatus?.(event.stage); break
      case 'timing': this.events.latency?.(event.stage, event.millis); break
      case 'error':
        this.events.latency?.(event.stage, event.millis)
        this.finish('Error', stageError(event.stage, event.code))
        return true
      case 'transcript':
        this.events.transcript({ id: id + '-input', speaker: 'You', text: event.text }, false)
        break
      case 'reply':
        this.events.transcript({ id: id + '-reply', speaker: 'Pasto', text: event.text }, false)
        this.events.visualization?.(event.visualization ?? null)
        break
      case 'empty':
        this.events.notice?.('No speech recognized. Record another turn.')
        return true
      case 'audio': {
        const raw = atob(event.audio)
        const bytes = new Uint8Array(raw.length)
        for (let index = 0; index < raw.length; index++) bytes[index] = raw.charCodeAt(index)
        await this.audio?.play(bytes.buffer, () => {
          this.events.phase('Speaking')
          this.events.pipelineStatus?.('playing')
        })
        return true
      }
    }
    return false
  }

  private checkLimits = () => {
    const now = Date.now()
    if (now - this.started >= this.config.maxSeconds * 1000) return this.finish('Idle', 'Session time limit reached.')
    if (this.recording || this.busy) this.lastActivity = now
    if (now - this.lastActivity >= this.config.idleSeconds * 1000) return this.finish('Idle', 'Session ended due to inactivity.')
    if (this.lastActivity > this.lastReport && now - this.lastReport >= 4000) {
      this.lastReport = now
      void this.post('/activity').then(response => {
        if (!response.ok) this.finish('Disconnected', requestError(response.status))
      }).catch(() => this.finish('Disconnected', 'Connection to Pasto lost. Start a new session.'))
    }
  }

  private enableInput() {
    this.stream?.getAudioTracks().forEach(track => { track.enabled = this.recording && !this.muted })
  }

  mute(muted: boolean) {
    this.muted = muted
    this.enableInput()
  }

  stop() {
    if (this.stopped) return
    this.controller.abort()
    window.clearInterval(this.timer)
    window.clearTimeout(this.recordTimer)
    this.stream?.getTracks().forEach(track => { track.onended = null; track.stop() })
    this.audio?.close()
    if (this.path) void this.post('/end').catch(() => {})
  }
}
