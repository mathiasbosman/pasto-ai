import { describe, expect, it, vi } from 'vitest'
import { completedCalls, ToolRelay } from './tools'
import { parseVisualization } from '../visual/data'

function call(name: string, args = '{}', id = 'call_1') {
  return { type: 'function_call', call_id: id, name, arguments: args }
}

describe('Realtime tool relay', () => {
  it('only considers completed responses and never relays model arguments', async () => {
    const output = [call('approved'), call('approved', '{"url":"http://example.test"}', 'call_2')]
    expect(completedCalls({ status: 'cancelled', output })).toEqual([])
    const relay = new ToolRelay()
    const run = vi.fn().mockResolvedValue({ values: { degrees: 21.5 }, visualization: null })
    const send = vi.fn().mockReturnValue(true)
    const calls = completedCalls({ status: 'completed', output })
    await relay.respond(calls, run, send, vi.fn())
    await relay.respond(calls, run, send, vi.fn())
    expect(run.mock.calls).toEqual([['approved']])
    expect(send.mock.calls.map(([event]) => event.type)).toEqual([
      'conversation.item.create', 'conversation.item.create', 'response.create',
    ])
    expect(send.mock.calls[0][0].item.output).toBe('{"degrees":21.5}')
    expect(send.mock.calls[1][0].item.output).toBe('{"error":"Data unavailable"}')
  })

  it('avoids follow-up speech and readings on interruption', async () => {
    const relay = new ToolRelay()
    const pending = Promise.withResolvers<{ values: unknown; visualization: unknown }>()
    const run = vi.fn().mockReturnValue(pending.promise)
    const send = vi.fn().mockReturnValue(true)
    const show = vi.fn()
    const response = relay.respond(completedCalls({ status: 'completed',
      output: [call('first'), call('second', '{}', 'call_2')] }), run, send, show)
    relay.interrupt()
    pending.resolve({ values: { degrees: 21.5 }, visualization: { kind: 'metric', title: 'Room', value: 21.5, unit: 'C' } })
    await response
    expect(show).not.toHaveBeenCalled()
    expect(run.mock.calls).toEqual([['first']])
    expect(send.mock.calls.map(([event]) => event.type)).toEqual(['conversation.item.create', 'conversation.item.create'])
  })
})

describe('typed readings', () => {
  it('accepts each display model and rejects arbitrary or out-of-range data', () => {
    for (const data of [
      { kind: 'metric', value: 45, unit: '%' },
      { kind: 'gauge', value: 45, min: 0, max: 100, unit: '%' },
      { kind: 'battery', value: 45 },
      { kind: 'line', values: [44, 45], unit: '%' },
      { kind: 'energyFlow', flows: [{ from: 'Solar', to: 'Home', value: 45 }], unit: 'W' },
    ]) {
      const reading = { title: 'Reading', ...data }
      expect(parseVisualization(reading)).toEqual(reading)
    }
    expect(parseVisualization({ kind: 'html', title: '<script>ignored</script>' })).toBeNull()
    expect(parseVisualization({ kind: 'battery', title: 'Reading', value: 140 })).toBeNull()
    expect(parseVisualization({ kind: 'line', title: 'Reading', values: [Infinity], unit: 'W' })).toBeNull()
  })
})
