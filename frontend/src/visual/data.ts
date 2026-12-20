type Metric = { kind: 'metric'; title: string; value: number; unit: string }
type Gauge = { kind: 'gauge'; title: string; value: number; unit: string; min: number; max: number }
type Battery = { kind: 'battery'; title: string; value: number }
type Line = { kind: 'line'; title: string; values: number[]; unit: string }
type Flow = { from: string; to: string; value: number }
type EnergyFlow = { kind: 'energyFlow'; title: string; flows: Flow[]; unit: string }
export type Visualization = Metric | Gauge | Battery | Line | EnergyFlow

function object(data: unknown): data is Record<string, unknown> {
  return typeof data === 'object' && data !== null && !Array.isArray(data)
}

const text = (value: unknown, length: number): value is string => typeof value === 'string' && value.length <= length
const number = (value: unknown): value is number => typeof value === 'number' && Number.isFinite(value) && Math.abs(value) <= 1e12

export function parseVisualization(data: unknown): Visualization | null {
  if (!object(data) || !text(data.title, 60)) return null
  const { kind, title, value, unit, min, max, values, flows } = data
  if (kind === 'battery' && number(value) && value >= 0 && value <= 100) return { kind, title, value }
  if (!text(unit, 12)) return null
  if (kind === 'metric' && number(value)) return { kind, title, value, unit }
  if (kind === 'gauge' && number(value) && number(min) && number(max) && min < max) {
    return { kind, title, value, unit, min, max }
  }
  if (kind === 'line' && Array.isArray(values) && values.length > 0 && values.length <= 120 && values.every(number)) {
    return { kind, title, values, unit }
  }
  if (kind === 'energyFlow' && Array.isArray(flows) && flows.length > 0 && flows.length <= 6) {
    const edges: Flow[] = []
    for (const flow of flows) {
      if (!object(flow) || !text(flow.from, 32) || !text(flow.to, 32) || !number(flow.value)) return null
      edges.push({ from: flow.from, to: flow.to, value: flow.value })
    }
    return { kind, title, flows: edges, unit }
  }
  return null
}
