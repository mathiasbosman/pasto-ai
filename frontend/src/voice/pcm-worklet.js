class PastoPcmRecorder extends AudioWorkletProcessor {
  recording = false
  batch = new Float32Array(2048)
  length = 0

  constructor() {
    super()
    this.port.onmessage = ({ data }) => {
      if (data === 'start') {
        this.length = 0
        this.recording = true
      } else if (data === 'stop') {
        this.recording = false
        this.flush()
        this.port.postMessage('stopped')
      }
    }
  }

  flush() {
    if (!this.length) return
    const frames = this.batch.slice(0, this.length)
    this.port.postMessage(frames, [frames.buffer])
    this.length = 0
  }

  process(inputs) {
    const samples = inputs[0]?.[0]
    if (this.recording && samples) {
      for (const sample of samples) {
        this.batch[this.length++] = sample
        if (this.length === this.batch.length) this.flush()
      }
    }
    return true
  }
}

registerProcessor('pasto-pcm-recorder', PastoPcmRecorder)
