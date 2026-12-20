import type { Levels } from './types'

export function amplitude(samples: Float32Array) {
  let total = 0
  for (const sample of samples) total += sample * sample
  return Math.min(1, Math.sqrt(total / samples.length) * 5)
}

export class AudioGraph {
  private context = new AudioContext()
  private nodes: AudioNode[] = []
  private timers: number[] = []
  // Attaching the remote stream to an element also enables WebRTC decoding on Chromium.
  private remote = new Audio()
  constructor(private levels: Levels) {}

  async resume() {
    await this.context.resume()
  }

  attach(stream: MediaStream, channel: keyof Levels) {
    const source = this.context.createMediaStreamSource(stream)
    const analyser = this.context.createAnalyser()
    analyser.fftSize = 1024
    source.connect(analyser)
    if (channel === 'output') {
      this.remote.muted = true
      this.remote.srcObject = stream
      void this.remote.play().catch(() => {})
      analyser.connect(this.context.destination)
    }
    const samples = new Float32Array(analyser.fftSize)
    this.nodes.push(source, analyser)
    this.timers.push(window.setInterval(() => {
      analyser.getFloatTimeDomainData(samples)
      this.levels[channel] = amplitude(samples)
    }, 32))
  }

  close() {
    this.timers.forEach(timer => window.clearInterval(timer))
    this.nodes.forEach(node => node.disconnect())
    this.remote.pause()
    this.remote.srcObject = null
    this.levels.input = this.levels.output = 0
    void this.context.close()
  }
}
