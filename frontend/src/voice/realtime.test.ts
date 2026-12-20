import { afterEach, expect, it, vi } from 'vitest'
import { RealtimeSession } from './realtime'

const closeAudio = vi.fn()
vi.mock('./audio', () => ({
  AudioGraph: class {
    resume = vi.fn()
    attach = vi.fn()
    close = closeAudio
  },
}))

function setup() {
  vi.useFakeTimers()
  const track = { stop: vi.fn(), enabled: true }
  const stream = { getTracks: () => [track], getAudioTracks: () => [track] }
  const media = vi.fn().mockResolvedValue(stream)
  const channel = { close: vi.fn(), onmessage: vi.fn<(event: { data: string }) => void>() }
  const closePeer = vi.fn()
  vi.stubGlobal('navigator', { mediaDevices: { getUserMedia: media } })
  vi.stubGlobal('isSecureContext', true)
  vi.stubGlobal('window', globalThis)
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue({ ok: true, text: () => 'answer' }))
  vi.stubGlobal('RTCPeerConnection', class {
    createOffer = () => ({ sdp: 'offer' })
    createDataChannel = () => channel
    setLocalDescription = vi.fn()
    setRemoteDescription = vi.fn()
    addTrack = vi.fn()
    getReceivers = () => []
    close = closePeer
  })
  const events = { phase: vi.fn(), ended: vi.fn(), transcript: vi.fn() }
  const session = new RealtimeSession({
    configured: true, csrf: 'test', maxSeconds: 60, idleSeconds: 15, model: '', voice: '',
  }, { input: 0, output: 0 }, events)
  return { session, track, stream, channel, media, closePeer, events }
}

afterEach(() => {
  vi.useRealTimers()
  vi.unstubAllGlobals()
  vi.clearAllMocks()
})

it('only starts on request and closes every resource once', async () => {
  const { session, track, channel, closePeer, media } = setup()
  expect(media).not.toHaveBeenCalled()
  expect(fetch).not.toHaveBeenCalled()
  await session.start('')
  session.mute(true)
  expect(track.enabled).toBe(false)
  session.mute(false)
  expect(track.enabled).toBe(true)
  session.stop()
  session.stop()
  expect(track.stop).toHaveBeenCalledTimes(1)
  expect(closePeer).toHaveBeenCalledTimes(1)
  expect(closeAudio).toHaveBeenCalledTimes(1)
  expect(channel.close).toHaveBeenCalledTimes(1)
  expect(fetch).toHaveBeenCalledTimes(2)
  expect(vi.getTimerCount()).toBe(0)
})

it('stops late permission grants without opening a connection', async () => {
  const { session, track, stream, media } = setup()
  const grant = Promise.withResolvers<typeof stream>()
  media.mockReturnValue(grant.promise)
  const started = session.start('')
  await vi.advanceTimersByTimeAsync(0)
  expect(media).toHaveBeenCalledOnce()
  session.stop()
  grant.resolve(stream)
  await started
  expect(track.stop).toHaveBeenCalledOnce()
  expect(fetch).not.toHaveBeenCalled()
})

it('ends idle sessions without waiting for the peer to disconnect', async () => {
  const { session, track, channel, events } = setup()
  await session.start('')
  channel.onmessage({ data: '{"type":"session.created"}' })
  await vi.advanceTimersByTimeAsync(15000)
  expect(events.ended).toHaveBeenCalledWith('Idle', expect.stringContaining('inactivity'))
  expect(track.stop).toHaveBeenCalledOnce()
})
