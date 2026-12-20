import recorderUrl from './pcm-worklet.js?url'
import { amplitude } from './audio'
import type { Levels } from './types'

export const INPUT_RATE = 16000
export const MAX_RECORD_SECONDS = 20

export function encodePcm(chunks: Float32Array[], rate: number): ArrayBuffer {
  const size = chunks.reduce((total, chunk) => total + chunk.length, 0)
  const samples = new Float32Array(size)
  let position = 0
  for (const chunk of chunks) {
    samples.set(chunk, position)
    position += chunk.length
  }

  const count = Math.min(INPUT_RATE * MAX_RECORD_SECONDS, Math.floor(size * INPUT_RATE / rate))
  const output = new DataView(new ArrayBuffer(count * 2))
  const ratio = rate / INPUT_RATE
  for (let index = 0; index < count; index++) {
    const start = Math.floor(index * ratio)
    const end = Math.max(start + 1, Math.floor((index + 1) * ratio))
    let total = 0
    for (let sample = start; sample < end; sample++) total += samples[sample]
    const value = Math.max(-1, Math.min(1, total / (end - start)))
    output.setInt16(index * 2, Math.round(value * (value < 0 ? 32768 : 32767)), true)
  }
  return output.buffer
}

export class PipelineAudio {
  private context = new AudioContext()
  private input?: MediaStreamAudioSourceNode
  private recorder?: AudioWorkletNode
  private player?: AudioBufferSourceNode
  private analyser?: AnalyserNode
  private meter?: number
  private chunks: Float32Array[] = []
  private samples = 0
  private flush?: () => void
  private closed = false

  constructor(private levels: Levels) {}

  async resume() { await this.context.resume() }

  async attach(stream: MediaStream) {
    await this.context.audioWorklet.addModule(recorderUrl)
    if (this.closed) return
    this.input = this.context.createMediaStreamSource(stream)
    this.recorder = new AudioWorkletNode(this.context, 'pasto-pcm-recorder', {
      channelCount: 1, channelCountMode: 'explicit',
    })
    this.recorder.port.onmessage = ({ data }) => {
      if (this.closed) return
      if (data === 'stopped') this.flush?.()
      else if (data instanceof Float32Array && this.samples < this.context.sampleRate * MAX_RECORD_SECONDS) {
        this.chunks.push(data)
        this.samples += data.length
        this.levels.input = amplitude(data)
      }
    }
    this.input.connect(this.recorder)
    // The recorder's output stays silent. The connection keeps its processor scheduled.
    this.recorder.connect(this.context.destination)
  }

  record() {
    this.chunks = []
    this.samples = 0
    this.recorder?.port.postMessage('start')
  }

  async finish(): Promise<ArrayBuffer> {
    if (!this.recorder || this.closed) return new ArrayBuffer(0)
    const recorder = this.recorder
    await new Promise<void>(resolve => {
      const timer = window.setTimeout(resolve, 1000)
      this.flush = () => { window.clearTimeout(timer); resolve() }
      recorder.port.postMessage('stop')
    })
    this.flush = undefined
    this.levels.input = 0
    const pcm = encodePcm(this.chunks, this.context.sampleRate)
    this.chunks = []
    return pcm
  }

  async play(data: ArrayBuffer, started: () => void) {
    const audio = await this.context.decodeAudioData(data)
    if (this.closed) return
    const source = this.player = this.context.createBufferSource()
    const analyser = this.analyser = this.context.createAnalyser()
    source.buffer = audio
    source.connect(analyser).connect(this.context.destination)
    const samples = new Float32Array(analyser.fftSize)
    this.meter = window.setInterval(() => {
      analyser.getFloatTimeDomainData(samples)
      this.levels.output = amplitude(samples)
    }, 32)
    try {
      await new Promise<void>(resolve => {
        source.onended = () => resolve()
        source.start()
        started()
      })
    } finally {
      this.releasePlayer()
    }
  }

  private releasePlayer() {
    window.clearInterval(this.meter)
    this.player?.disconnect()
    this.player = undefined
    this.analyser?.disconnect()
    this.analyser = undefined
    this.levels.output = 0
  }

  close() {
    if (this.closed) return
    this.closed = true
    this.input?.disconnect()
    this.recorder?.disconnect()
    this.recorder?.port.close()
    this.flush?.()
    this.chunks = []
    this.levels.input = 0
    this.player?.stop()
    this.releasePlayer()
    void this.context.close().catch(() => {})
  }
}
