import { useEffect, useRef, useState } from 'react'
import { updateLines } from './events'
import type { Visualization } from '../visual/data'
import { RealtimeSession } from './realtime'
import { PipelineSession } from './pipeline'
import { phases, type Config, type Levels, type Line, type Phase, type PipelineStage, type PipelineStatus,
  type Session, type SessionEvents, type VoiceMode } from './types'

const demoSequence: [Phase, number][] = [['Connecting', 1500], ['Listening', 4000], ['Thinking', 2800], ['Speaking', 5500]]

export function useVoice() {
  const [config, setConfig] = useState<Config>()
  const [selectedMode, setMode] = useState<VoiceMode>()
  const mode = selectedMode ?? config?.defaultProvider ?? 'realtime'
  const [pipelineStatus, setPipelineStatus] = useState<PipelineStatus>()
  const [latency, setLatency] = useState<Partial<Record<PipelineStage, number>>>({})
  const [phase, setPhase] = useState<Phase>('Idle')
  const [demo, setDemo] = useState(false)
  const [auto, setAuto] = useState(false)
  const [live, setLive] = useState(false)
  const [muted, setMuted] = useState(false)
  const [message, setMessage] = useState('')
  const [visualization, setVisualization] = useState<Visualization | null>(null)
  const [lines, setLines] = useState<Line[]>([])
  const [levels] = useState<Levels>({ input: 0, output: 0 })
  const current = useRef<Session | null>(null)

  useEffect(() => {
    const controller = new AbortController()
    fetch('/api/config', { signal: controller.signal }).then(async response => {
      if (response.status === 401 || response.redirected) {
        window.location.assign('/login')
        return
      }
      if (!response.ok) throw new Error()
      setConfig(await response.json())
    }).catch(() => {
      if (!controller.signal.aborted) setMessage('Server unavailable. Demo mode is still available.')
    })
    function close() {
      current.current?.stop()
      current.current = null
    }
    function onPageHide() {
      close()
      setDemo(false)
      setAuto(false)
      setLive(false)
      setMuted(false)
      setPhase('Idle')
      setLines([])
      setVisualization(null)
      setPipelineStatus(undefined)
    }
    window.addEventListener('pagehide', onPageHide)
    return () => {
      controller.abort()
      close()
      window.removeEventListener('pagehide', onPageHide)
    }
  }, [])

  useEffect(() => {
    if (!auto) return
    let i = 0
    let timer: number
    function step() {
      const [next, duration] = demoSequence[i]
      setPhase(next)
      i = (i + 1) % demoSequence.length || 1
      timer = window.setTimeout(step, duration)
    }
    step()
    return () => clearTimeout(timer)
  }, [auto])

  useEffect(() => {
    if (!visualization || demo) return
    const timer = window.setTimeout(() => setVisualization(null), 30000)
    return () => clearTimeout(timer)
  }, [demo, visualization])

  function end(state: Phase = 'Idle', reason = '') {
    current.current?.stop()
    current.current = null
    setDemo(false)
    setAuto(false)
    setLive(false)
    setMuted(false)
    setPhase(state)
    setMessage(reason)
    setLines([])
    setVisualization(null)
    setPipelineStatus(undefined)
  }

  function start(device: string) {
    if (current.current || demo) return
    if (!config) {
      end('Error', 'Server unavailable. Try demo mode.')
      return
    }
    if (mode === 'pipeline' ? !config.pipeline?.configured : !config.configured) {
      end('Error', mode === 'pipeline' ? 'Configure Whisper, the language model and Piper on the server.'
        : 'Set OPENAI_API_KEY on the server to enable Realtime, or try demo mode.')
      return
    }
    setMessage('')
    setLive(true)
    setPhase('Connecting')
    setLatency({})
    const events: SessionEvents = {
      phase: setPhase,
      transcript: (line, append) => setLines(previous => updateLines(previous, line, append)),
      ended: end,
      visualization: setVisualization,
      pipelineStatus: setPipelineStatus,
      notice: setMessage,
      latency: (stage, millis) => setLatency(previous => ({ ...previous, [stage]: millis })),
    }
    const session = mode === 'pipeline' ? new PipelineSession(config, levels, events) : new RealtimeSession(config, levels, events)
    current.current = session
    void session.start(device)
  }

  function toggleMute() {
    current.current?.mute(!muted)
    setMuted(!muted)
  }

  function toggleRecording() {
    if (pipelineStatus === 'ready' && !muted) setLatency({})
    current.current?.toggleRecording?.()
  }

  function startDemo() {
    setMessage('')
    setDemo(true)
    setAuto(true)
    setLines([
      { id: '1', speaker: 'You', text: 'Dag Pasto, ben je er?' },
      { id: '2', speaker: 'Pasto', text: 'Zeker. Waarmee kan ik je helpen?' },
    ])
  }
  function preview(value: string) {
    setAuto(value === 'Auto')
    const selected = phases.find(name => name === value)
    if (selected) setPhase(selected)
  }

  function previewVisualization(view: Visualization | null) {
    if (demo) setVisualization(view)
  }

  return {
    config, mode, setMode, pipelineStatus, latency, phase, lines, visualization, dismissVisualization: () => setVisualization(null),
    message, live, muted, demo, auto, levels, end, start, toggleMute, toggleRecording, startDemo, preview, previewVisualization,
  }
}
