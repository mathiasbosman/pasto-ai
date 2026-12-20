import { expect, it } from 'vitest'
import { encodePcm } from './pipelineAudio'

it('downsamples microphone frames to signed little-endian 16 kHz PCM', () => {
  const pcm = encodePcm([Float32Array.of(1, 1), Float32Array.of(1, -1, -1, -1)], 48000)
  expect(pcm.byteLength).toBe(4)
  const view = new DataView(pcm)
  expect(view.getInt16(0, true)).toBe(32767)
  expect(view.getInt16(2, true)).toBe(-32768)
})

it('caps an overlong recording at twenty seconds', () => {
  const pcm = encodePcm([new Float32Array(400000)], 16000)
  expect(pcm.byteLength).toBe(640000)
})
