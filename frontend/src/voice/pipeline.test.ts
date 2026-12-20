import { afterEach, expect, it, vi } from 'vitest'
import { PipelineSession } from './pipeline'

const audio = vi.hoisted(() => ({
  resume: vi.fn(),
  attach: vi.fn(),
  record: vi.fn(),
  finish: vi.fn(),
  play: vi.fn(),
  close: vi.fn(),
}))
vi.mock('./pipelineAudio', () => ({
  MAX_RECORD_SECONDS: 20,
  PipelineAudio: class {
    resume = audio.resume
    attach = audio.attach
    record = audio.record
    finish = audio.finish
    play = audio.play
    close = audio.close
  },
}))

const sessions: PipelineSession[] = []

function setup(response?: Response) {
  const track = { enabled: true, stop: vi.fn(), onended: null }
  const stream = { getTracks: () => [track], getAudioTracks: () => [track] }
  const media = vi.fn().mockResolvedValue(stream)
  vi.stubGlobal('navigator', { mediaDevices: { getUserMedia: media } })
  vi.stubGlobal('isSecureContext', true)
  vi.stubGlobal('window', globalThis)
  const fetcher = vi.fn(async (path: string) => path.endsWith('/turns') ? response : new Response(null, { status: 204 }))
  vi.stubGlobal('fetch', fetcher)
  audio.finish.mockResolvedValue(new Uint8Array([0, 1]).buffer)
  const events = {
    phase: vi.fn(), transcript: vi.fn(), ended: vi.fn(), pipelineStatus: vi.fn(),
    latency: vi.fn(), visualization: vi.fn(),
  }
  const session = new PipelineSession({ csrf: 'test', configured: true, maxSeconds: 300, idleSeconds: 60, model: '', voice: '' },
    { input: 0, output: 0 }, events)
  sessions.push(session)
  return { session, track, fetcher, media, events }
}

function stream(...events: object[]) {
  return new Response(events.map(event => JSON.stringify(event)).join('\n') + '\n')
}

afterEach(() => {
  sessions.splice(0).forEach(session => session.stop())
  vi.unstubAllGlobals()
  vi.resetAllMocks()
})

it('only enables input during a turn and reaches Speaking when playback starts', async () => {
  let startPlayback: (() => void) | undefined
  const ended = Promise.withResolvers<void>()
  audio.play.mockImplementation((_bytes, started: () => void) => {
    startPlayback = started
    return ended.promise
  })
  const visualization = { kind: 'metric', title: 'Solar', value: 42, unit: 'W' }
  const { session, track, media, fetcher, events } = setup(stream(
    { type: 'stage', stage: 'STT' }, { type: 'timing', stage: 'STT', millis: 14 },
    { type: 'transcript', text: 'Goeiemorgen' },
    { type: 'stage', stage: 'LLM' }, { type: 'timing', stage: 'LLM', millis: 23 },
    { type: 'reply', text: 'Dag!', visualization },
    { type: 'stage', stage: 'TTS' }, { type: 'timing', stage: 'TTS', millis: 38 },
    { type: 'audio', audio: 'AQI=' },
  ))
  expect(media).not.toHaveBeenCalled()
  await session.start('')
  expect(track.enabled).toBe(false)
  expect(events.pipelineStatus).toHaveBeenLastCalledWith('ready')

  session.toggleRecording()
  expect(track.enabled).toBe(true)
  expect(events.phase).toHaveBeenLastCalledWith('Listening')
  session.toggleRecording()
  expect(track.enabled).toBe(false)
  await vi.waitFor(() => expect(audio.play).toHaveBeenCalledOnce())
  expect(events.phase).toHaveBeenLastCalledWith('Thinking')
  expect(events.latency.mock.calls).toEqual([['STT', 14], ['LLM', 23], ['TTS', 38]])
  expect(events.visualization).toHaveBeenCalledWith(visualization)
  expect(events.transcript).toHaveBeenCalledWith(expect.objectContaining({ speaker: 'You', text: 'Goeiemorgen' }), false)
  startPlayback?.()
  expect(events.phase).toHaveBeenLastCalledWith('Speaking')
  ended.resolve()
  await vi.waitFor(() => expect(events.pipelineStatus).toHaveBeenLastCalledWith('ready'))
  session.stop()
  expect(track.stop).toHaveBeenCalledOnce()
  expect(audio.close).toHaveBeenCalledOnce()
  expect(fetcher.mock.calls.map(([url]) => url.split('/').at(-1))).toEqual(['pipeline', 'turns', 'end'])
})

it('cleans up after an LLM failure without trying Realtime', async () => {
  const { session, events, track, fetcher } = setup(stream(
    { type: 'stage', stage: 'LLM' }, { type: 'error', stage: 'LLM', millis: 300, code: 'TIMEOUT' },
  ))
  await session.start('')
  session.toggleRecording()
  session.toggleRecording()
  await vi.waitFor(() => expect(events.ended).toHaveBeenCalledWith('Error', expect.stringContaining('language model')))
  expect(events.latency).toHaveBeenCalledWith('LLM', 300)
  expect(track.stop).toHaveBeenCalledOnce()
  expect(audio.play).not.toHaveBeenCalled()
  expect(fetcher.mock.calls.map(([url]) => url.split('/').at(-1))).toEqual(['pipeline', 'turns', 'end'])
})

it('stops late microphone permission grants without opening a session', async () => {
  const { session, events, track, fetcher, media } = setup()
  const grant = Promise.withResolvers<{ getTracks(): (typeof track)[] }>()
  media.mockReturnValueOnce(grant.promise)
  const start = session.start('')
  await vi.waitFor(() => expect(media).toHaveBeenCalledOnce())
  session.stop()
  grant.resolve({ getTracks: () => [track] })
  await start
  expect(track.stop).toHaveBeenCalledOnce()
  expect(audio.close).toHaveBeenCalledOnce()
  expect(fetcher).not.toHaveBeenCalled()
  expect(events.ended).not.toHaveBeenCalled()
})
