import { parseVisualization, type Visualization } from '../visual/data'

interface ToolCall { name: string; callId: string; validArguments: boolean }

export function completedCalls(response: { status?: string; output?: unknown }): ToolCall[] {
  if (response.status !== 'completed' || !Array.isArray(response.output)) return []
  const calls = new Map<string, ToolCall>()
  for (const item of response.output) {
    if (item?.type !== 'function_call' || typeof item.call_id !== 'string'
      || !/^[\w-]{1,64}$/.test(item.call_id)) continue
    const name = typeof item.name === 'string' && /^[\w-]{1,64}$/.test(item.name) ? item.name : ''
    const validArguments = typeof item.arguments === 'string' && /^\s*\{\s*\}\s*$/.test(item.arguments)
    calls.set(item.call_id, { name, callId: item.call_id, validArguments })
  }
  return [...calls.values()]
}

export class ToolRelay {
  private handled = new Set<string>()
  private generation = 0
  private stopped = false

  interrupt() {
    this.generation++
  }

  stop() {
    this.stopped = true
    this.interrupt()
  }

  async respond(
    calls: ToolCall[], run: (name: string) => Promise<{ values: unknown; visualization: unknown }>,
    send: (event: object) => boolean, show: (view: Visualization | null) => void,
  ) {
    const generation = this.generation
    let emitted = false
    for (const call of calls) {
      if (this.handled.has(call.callId)) continue
      if (this.handled.size >= 64) break
      this.handled.add(call.callId)
      let values: unknown = { error: 'Data unavailable' }
      let view: Visualization | null = null
      if (this.stopped) return
      if (generation === this.generation && call.name && call.validArguments) {
        try {
          const result = await run(call.name)
          values = result.values
          view = parseVisualization(result.visualization)
        } catch { /* Send a fixed tool failure to the model. */ }
      }
      const sent = send({
        type: 'conversation.item.create',
        item: { type: 'function_call_output', call_id: call.callId, output: JSON.stringify(values) },
      })
      if (!sent) return
      if (view && generation === this.generation) show(view)
      emitted = true
    }
    if (emitted && generation === this.generation) {
      return send({ type: 'response.create', response: { tool_choice: 'none' } })
    }
  }
}
