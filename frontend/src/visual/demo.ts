import type { Visualization } from './data'
import type { Phase } from '../voice/types'

// Each entry gives the syllable's start, duration and peak loudness in a silent sample phrase.
const listening = [
  [0.55, 0.23, 0.47], [0.85, 0.21, 0.30], [1.12, 0.36, 0.62],
  [2.26, 0.22, 0.29], [2.54, 0.31, 0.54], [2.90, 0.24, 0.38],
]
const speaking = [
  [0.18, 0.29, 0.77], [0.49, 0.20, 0.53], [0.71, 0.38, 0.87],
  [1.12, 0.27, 0.67], [1.42, 0.40, 0.79],
  [2.31, 0.28, 0.64], [2.62, 0.28, 0.86], [2.94, 0.26, 0.50], [3.23, 0.45, 0.78],
]

export function demoLevel(phase: Phase, seconds: number): number {
  const isListening = phase === 'Listening'
  if (!isListening && phase !== 'Speaking') return 0
  const time = seconds % (isListening ? 3.9 : 4.45)
  for (const [start, duration, peak] of isListening ? listening : speaking) {
    const progress = (time - start) / duration
    if (progress >= 0 && progress < 1) {
      const attack = Math.min(1, progress * 5)
      const release = (1 - progress) ** 0.68
      const texture = 0.88 + 0.12 * Math.sin(time * 52)
      return peak * attack * release * texture
    }
  }
  return 0
}

export const demoViews = {
  metric: { kind: 'metric', title: 'Living room temperature', value: 21.4, unit: '°C' },
  gauge: { kind: 'gauge', title: 'Indoor humidity', value: 54, unit: '%', min: 0, max: 100 },
  battery: { kind: 'battery', title: 'Home battery', value: 72 },
  line: { kind: 'line', title: 'Solar production', values: [0.1, 0.4, 1.1, 2.5, 2.7, 2.4, 3.2, 2.9, 2.1], unit: 'kW' },
  energyFlow: { kind: 'energyFlow', title: 'Home energy flow', unit: 'kW', flows: [
    { from: 'Solar', to: 'Home', value: 1.8 },
    { from: 'Solar', to: 'Battery', value: 0.9 },
    { from: 'Solar', to: 'Grid', value: 0.5 },
  ] },
} satisfies { [Kind in Visualization['kind']]: Extract<Visualization, { kind: Kind }> }

export const demoViewOptions = [
  { kind: 'metric', label: 'Metric' },
  { kind: 'gauge', label: 'Gauge' },
  { kind: 'battery', label: 'Battery' },
  { kind: 'line', label: 'Line chart' },
  { kind: 'energyFlow', label: 'Energy flow' },
] as const
