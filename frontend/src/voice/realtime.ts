import { AudioGraph } from './audio'
import { Conversation } from './events'
import { completedCalls, ToolRelay } from './tools'
import type { Config, Levels, Phase, Session, SessionEvents } from './types'

const errors: Record<number, string> = {
  400: 'The browser sent an invalid voice offer. Reload and try again.',
  401: 'Sign in again to start a session.',
  403: 'Sign in again to start a session.',
  409: 'A session is already running. End it before reconnecting.',
  410: 'Session expired. Start a new session.',
  429: 'Hourly session limit reached. Try again later.',
  502: 'OpenAI could not start the voice session. Try again or check the server logs.',
  503: 'Set OPENAI_API_KEY on the server to enable voice, or try demo mode.',
  504: 'OpenAI took too long to start the voice session. Try again.',
}

const providerErrors = new Map([
  ['provider_credentials', 'OpenAI denied access. Check OPENAI_API_KEY and the project’s Realtime permissions on the server.'],
  ['provider_configuration', 'OpenAI rejected the session setup. Check the server’s model and voice, and try clearing PASTO_TRANSCRIPTION.'],
  ['provider_offer_rejected', 'OpenAI rejected the browser’s WebRTC offer. Reload and retry in an up-to-date browser.'],
  ['provider_rate_limit', 'OpenAI is rate-limiting voice requests. Wait a moment and try again.'],
  ['provider_quota', 'The OpenAI project has reached a billing or usage limit. Check its billing and limits.'],
  ['provider_network', 'The server could not reach OpenAI. Check its outbound HTTPS connection and try again.'],
])

async function sessionStartError(response: Response): Promise<string> {
  const fallback = errors[response.status] ?? 'Voice service unavailable. Try again or use demo mode.'
  if (response.status !== 502 || !response.headers.get('Content-Type')?.startsWith('application/json')) return fallback
  try {
    const body = await response.json()
    return typeof body?.code === 'string' ? providerErrors.get(body.code) ?? fallback : fallback
  } catch {
    return fallback
  }
}

export class RealtimeSession implements Session {
  private controller = new AbortController()
  private peer?: RTCPeerConnection
  private channel?: RTCDataChannel
  private audio?: AudioGraph
  private stream?: MediaStream
  private conversation: Conversation
  private tools = new ToolRelay()
  private path?: string
  private timer?: number
  private started = 0
  private ready = false
  private lastActivity = 0
  private lastReport = 0

  constructor(private config: Config, private levels: Levels, private events: SessionEvents) {
    this.conversation = new Conversation(events)
  }

  private get stopped() { return this.controller.signal.aborted }

  private post(suffix: string, body?: string) {
    const ending = suffix === '/end'
    return fetch(this.path + suffix, {
      method: 'POST', body, keepalive: ending, redirect: 'error',
      signal: ending ? undefined : this.controller.signal,
      headers: { 'X-CSRF-TOKEN': this.config.csrf, 'Content-Type': 'application/sdp' },
    })
  }

  private finish = (phase: Phase, message: string) => {
    if (this.stopped) return
    this.stop()
    this.events.ended(phase, message)
  }

  private disconnected = () => this.finish('Disconnected', 'Connection lost. Start a new session to reconnect.')

  async start(device: string) {
    if (!window.isSecureContext || !navigator.mediaDevices?.getUserMedia) {
      this.finish('Error', 'Microphone access requires HTTPS or localhost.')
      return
    }
    try {
      this.audio = new AudioGraph(this.levels)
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
      this.audio.attach(stream, 'input')
      const track = stream.getAudioTracks()[0]
      track.onended = () => this.finish('Disconnected', 'Microphone disconnected.')
      const peer = this.peer = new RTCPeerConnection()
      peer.addTrack(track, stream)
      peer.ontrack = ({ track }) => {
        if (this.stopped) return
        track.onended = this.disconnected
        this.audio?.attach(new MediaStream([track]), 'output')
      }
      peer.onconnectionstatechange = () => {
        if (['disconnected', 'failed', 'closed'].includes(peer.connectionState)) this.disconnected()
      }
      const channel = this.channel = peer.createDataChannel('oai-events')
      channel.onclose = channel.onerror = this.disconnected
      channel.onmessage = ({ data }) => {
        if (this.stopped) return
        try {
          const event = JSON.parse(data)
          if (event.type === 'session.created') this.ready = true
          if (event.type === 'input_audio_buffer.speech_started') {
            this.tools.interrupt()
            this.events.visualization?.(null)
          }
          const calls = event.type === 'response.done' && event.response ? completedCalls(event.response) : []
          const wasActive = this.conversation.active
          this.conversation.receive(event, calls.length > 0)
          if (calls.length > 0) {
            void this.tools.respond(calls, this.runTool, this.send, view => this.events.visualization?.(view))
              .then(continued => {
                if (!this.stopped && !continued) this.conversation.toolsFinished()
              })
          }
          if (wasActive || this.conversation.active) this.lastActivity = Date.now()
        } catch { this.finish('Error', 'Unexpected voice service response.') }
      }
      this.started = this.lastActivity = this.lastReport = Date.now()
      this.timer = window.setInterval(this.checkLimits, 1000)
      const offer = await peer.createOffer()
      await peer.setLocalDescription(offer)
      if (this.stopped) return
      this.path = '/api/sessions/' + crypto.randomUUID()
      const answer = await this.post('', offer.sdp)
      if (!answer.ok) {
        this.finish('Error', await sessionStartError(answer))
        return
      }
      await peer.setRemoteDescription({ type: 'answer', sdp: await answer.text() })
    } catch (error) {
      const reason = error instanceof DOMException ? error.name : ''
      this.finish('Error', reason === 'NotAllowedError' ? 'Allow microphone access in browser settings.'
        : ['NotFoundError', 'NotReadableError', 'OverconstrainedError'].includes(reason)
          ? 'Microphone unavailable. Check your input device.' : 'Unable to connect. Check your network and audio device.')
    }
  }

  private runTool = async (name: string) => {
    if (this.stopped || !this.path) throw new Error()
    const response = await this.post('/tools/' + encodeURIComponent(name))
    if (!response.ok) throw new Error()
    return response.json()
  }

  private send = (event: object) => {
    if (this.stopped || this.channel?.readyState !== 'open') return false
    try {
      this.channel.send(JSON.stringify(event))
      return true
    } catch {
      this.disconnected()
      return false
    }
  }

  private checkLimits = () => {
    const now = Date.now()
    if (this.conversation.active) this.lastActivity = now
    if (now - this.started >= this.config.maxSeconds * 1000) return this.finish('Idle', 'Session time limit reached.')
    if (!this.ready && now - this.started >= 30000) return this.finish('Error', 'Connection timed out.')
    if (now - this.lastActivity >= this.config.idleSeconds * 1000) return this.finish('Idle', 'Session ended due to inactivity.')
    if (this.ready && this.lastActivity > this.lastReport && now - this.lastReport >= 4000) {
      this.lastReport = now
      void this.post('/activity').then(response => {
        if (!response.ok) this.finish('Disconnected', errors[response.status] ?? 'Session ended.')
      }).catch(this.disconnected)
    }
  }

  mute(muted: boolean) {
    this.stream?.getAudioTracks().forEach(track => { track.enabled = !muted })
  }

  stop() {
    if (this.stopped) return
    this.tools.stop()
    this.controller.abort()
    window.clearInterval(this.timer)
    this.stream?.getTracks().forEach(track => track.stop())
    this.peer?.getReceivers().forEach(receiver => receiver.track.stop())
    this.channel?.close()
    this.peer?.close()
    this.audio?.close()
    if (this.path) void this.post('/end').catch(() => {})
  }
}
