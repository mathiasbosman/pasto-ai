import { afterEach, describe, expect, it, vi } from 'vitest'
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

describe('Realtime session startup errors', () => {
  async function showError(response: Response) {
    const { session, track, closePeer, events } = setup()
    vi.mocked(fetch).mockResolvedValueOnce(response)
    await session.start('')
    expect(events.ended).toHaveBeenCalledExactlyOnceWith('Error', expect.any(String))
    expect(track.stop).toHaveBeenCalledOnce()
    expect(closePeer).toHaveBeenCalledOnce()
    return events.ended.mock.calls[0][1] as string
  }

  it.each([
    ['provider_credentials', 'OPENAI_API_KEY'],
    ['provider_configuration', 'PASTO_TRANSCRIPTION'],
    ['provider_offer_rejected', 'up-to-date browser'],
    ['provider_rate_limit', 'Wait a moment'],
    ['provider_quota', 'billing'],
    ['provider_network', 'outbound HTTPS'],
  ])('shows a next step for %s', async (code, guidance) => {
    const response = Response.json({ code, message: 'private provider content' }, { status: 502 })
    const message = await showError(response)
    expect(message).toContain(guidance)
    expect(message).not.toContain('private provider content')
  })

  it.each(['unknown', 'toString', 'private content'])('falls back for an unrecognized code (%s)', async code => {
    const response = Response.json({ code }, { status: 502 })
    await expect(showError(response)).resolves.toContain('check the server logs')
  })

  it('handles a non-JSON or malformed gateway response', async () => {
    await expect(showError(new Response('<html>', { status: 502 }))).resolves.toContain('check the server logs')
    const malformed = new Response('{', { status: 502, headers: { 'Content-Type': 'application/json' } })
    await expect(showError(malformed)).resolves.toContain('check the server logs')
  })

  it('distinguishes upstream timeouts from the app’s hourly limit', async () => {
    await expect(showError(new Response(null, { status: 504 }))).resolves.toContain('OpenAI took too long')
    await expect(showError(new Response(null, { status: 429 }))).resolves.toContain('Hourly session limit')
  })
})
