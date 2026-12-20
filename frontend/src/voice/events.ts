import type { SessionEvents, Line } from './types'

interface RealtimeEvent {
  type: string
  item_id?: string
  transcript?: string
  delta?: string
  response?: { status: string }
}

export function updateLines(lines: Line[], line: Line, append: boolean): Line[] {
  const previous = lines.find(item => item.id === line.id)
  if (!previous) return [...lines.slice(-39), line]
  const text = append ? previous.text + line.text : line.text
  return lines.map(item => item === previous ? { ...line, text } : item)
}

export class Conversation {
  private playing = false
  private generating = false
  private talking = false

  constructor(private events: SessionEvents) {}

  get active() { return this.playing || this.talking }

  toolsFinished() {
    if (!this.talking && !this.playing && this.waitingForTools) {
      this.waitingForTools = false
      this.generating = false
      this.events.phase('Listening')
    }
  }

  private waitingForTools = false

  receive(event: RealtimeEvent, waitingForTools = false) {
    switch (event.type) {
      case 'session.created':
        break
      case 'input_audio_buffer.speech_started':
        this.talking = true
        this.waitingForTools = false
        this.playing = this.generating = false
        if (event.item_id) this.events.transcript({ id: event.item_id, speaker: 'You', text: '' }, false)
        break
      case 'input_audio_buffer.speech_stopped':
        this.talking = false
        this.generating = true
        break
      case 'response.created':
        this.waitingForTools = false
        this.generating = true
        break
      case 'output_audio_buffer.started':
        this.playing = true
        break
      case 'output_audio_buffer.stopped':
      case 'output_audio_buffer.cleared':
        this.playing = false
        break
      case 'response.done':
        this.waitingForTools = waitingForTools
        this.generating = waitingForTools
        if (event.response?.status === 'failed') {
          return this.events.ended('Error', 'Pasto could not respond. Please reconnect.')
        }
        break
      case 'conversation.item.input_audio_transcription.failed':
        if (event.item_id) this.events.transcript({ id: event.item_id, speaker: 'You', text: 'Transcription unavailable' }, false)
        return
      case 'conversation.item.input_audio_transcription.delta':
      case 'conversation.item.input_audio_transcription.completed':
      case 'response.output_audio_transcript.delta':
      case 'response.output_audio_transcript.done': {
        const speaker = event.type.startsWith('response.') ? 'Pasto' : 'You'
        const text = event.transcript ?? event.delta
        if (event.item_id && typeof text === 'string') {
          this.events.transcript({ id: event.item_id, speaker, text }, event.type.endsWith('.delta'))
        }
        return
      }
      case 'error':
        return this.events.ended('Error', 'Voice service error. Please try again.')
      default: return
    }
    this.events.phase(this.talking ? 'Listening' : this.playing ? 'Speaking' : this.generating ? 'Thinking' : 'Listening')
  }
}
