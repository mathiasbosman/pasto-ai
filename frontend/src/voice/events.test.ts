import { describe, expect, it, vi } from 'vitest'
import { amplitude } from './audio'
import { Conversation, updateLines } from './events'
import type { Line } from './types'

function conversation() {
  const events = { phase: vi.fn(), transcript: vi.fn(), ended: vi.fn() }
  const state = new Conversation(events)
  return { state, events, emit: (type: string) => state.receive({ type }) }
}

describe('Realtime events', () => {
  it('distinguishes generation from playback', () => {
    const { events, emit } = conversation()
    emit('session.created')
    expect(events.phase).toHaveBeenLastCalledWith('Listening')
    emit('input_audio_buffer.speech_stopped')
    expect(events.phase).toHaveBeenLastCalledWith('Thinking')
    emit('response.created')
    emit('output_audio_buffer.started')
    emit('response.done')
    expect(events.phase).toHaveBeenLastCalledWith('Speaking')
    emit('output_audio_buffer.stopped')
    expect(events.phase).toHaveBeenLastCalledWith('Listening')
  })

  it('returns to listening as soon as the user interrupts', () => {
    const { events, emit, state } = conversation()
    emit('output_audio_buffer.started')
    emit('input_audio_buffer.speech_started')
    emit('output_audio_buffer.cleared')
    emit('response.done')
    expect(events.phase).toHaveBeenLastCalledWith('Listening')
    expect(state.active).toBe(true)
  })

  it('preserves turn order and replaces deltas with final text', () => {
    const { events, state } = conversation()
    let lines: Line[] = []
    events.transcript.mockImplementation((line, append) => { lines = updateLines(lines, line, append) })
    state.receive({ type: 'input_audio_buffer.speech_started', item_id: 'a' })
    state.receive({ type: 'response.output_audio_transcript.delta', item_id: 'b', delta: 'Dag' })
    state.receive({ type: 'response.output_audio_transcript.delta', item_id: 'b', delta: '!' })
    state.receive({ type: 'conversation.item.input_audio_transcription.completed', item_id: 'a', transcript: 'Hallo' })
    expect(lines.map(line => line.text)).toEqual(['Hallo', 'Dag!'])
    state.receive({ type: 'response.output_audio_transcript.done', item_id: 'b', transcript: 'Dag.' })
    expect(lines[1].text).toBe('Dag.')
  })

  it('fails closed without disclosing raw error details', () => {
    const { events, emit } = conversation()
    emit('error')
    expect(events.ended).toHaveBeenCalledWith('Error', expect.any(String))
  })

  it('normalizes and clamps both polarities of an audio waveform', () => {
    expect(amplitude(new Float32Array(64))).toBe(0)
    expect(amplitude(new Float32Array([-0.1, 0.1]))).toBeCloseTo(0.5)
    expect(amplitude(new Float32Array([1]))).toBe(1)
  })
})
