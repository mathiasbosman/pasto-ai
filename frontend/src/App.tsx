import { useEffect, useRef, useState } from 'react'
import {
  AudioLines, Captions, Check, ChevronDown, LogOut, Maximize, Mic, MicOff, Minimize,
  PhoneOff, Play, Settings2, Square, X,
} from 'lucide-react'
import Orb from './visual/Orb'
import VisualizationPanel from './visual/VisualizationPanel'
import { demoViewOptions, demoViews } from './visual/demo'
import Integrations from './Integrations'
import VoiceProviders from './VoiceProviders'
import { phases, type Line, type PipelineStatus } from './voice/types'
import { useVoice } from './voice/useVoice'

const pipelineLabels: Record<PipelineStatus, string> = {
  ready: 'Ready to record', recording: 'Recording', sending: 'Sending audio',
  STT: 'Transcribing', LLM: 'Thinking', TTS: 'Synthesizing speech', playing: 'Speaking',
}

function useReducedMotion() {
  const [media] = useState(() => matchMedia('(prefers-reduced-motion: reduce)'))
  const [system, setSystem] = useState(media.matches)
  const [manual, setManual] = useState(localStorage.getItem('reduceMotion') === 'true')
  useEffect(() => {
    const update = () => setSystem(media.matches)
    media.addEventListener('change', update)
    return () => media.removeEventListener('change', update)
  }, [media])
  return { reduced: system || manual, system, toggle() {
    localStorage.setItem('reduceMotion', String(!manual))
    setManual(!manual)
  } }
}

function Transcript({ lines, demo }: { lines: Line[]; demo: boolean }) {
  const box = useRef<HTMLDivElement>(null)
  useEffect(() => {
    if (box.current) box.current.scrollTop = box.current.scrollHeight
  }, [lines])
  return <div className="lines" ref={box} aria-live="polite">
    {demo && <p>Sample conversation</p>}
    {!lines.length && <p>Words will appear here during a session. The transcript clears when you end it.</p>}
    {lines.map(line => <p key={line.id}><b>{line.speaker}</b>{line.text || '…'}</p>)}
  </div>
}

function App() {
  const voice = useVoice()
  const motion = useReducedMotion()
  const [panel, setPanel] = useState<'Transcript' | 'Settings' | 'Microphone' | null>(null)
  const [full, setFull] = useState(!!document.fullscreenElement)
  const [devices, setDevices] = useState<MediaDeviceInfo[]>([])
  const [device, setDevice] = useState('')
  const [notice, setNotice] = useState('')
  const dialog = useRef<HTMLElement>(null)
  const selected = devices.find(item => item.deviceId === device)
  const busy = voice.live || voice.demo

  useEffect(() => {
    function refresh() {
      void navigator.mediaDevices?.enumerateDevices().then(items => {
        setDevices(items.filter(item => item.kind === 'audioinput' && item.deviceId && item.deviceId !== 'default'))
      }).catch(() => setDevices([]))
    }
    if (panel === 'Microphone' || voice.phase === 'Listening') refresh()
    navigator.mediaDevices?.addEventListener('devicechange', refresh)
    return () => navigator.mediaDevices?.removeEventListener('devicechange', refresh)
  }, [panel, voice.phase])

  useEffect(() => {
    const sync = () => setFull(!!document.fullscreenElement)
    const close = (e: KeyboardEvent) => { if (e.key === 'Escape') setPanel(null) }
    const outside = (e: PointerEvent) => {
      if (e.target instanceof Element && !dialog.current?.contains(e.target) && !e.target.closest('[aria-expanded]')) setPanel(null)
    }
    document.addEventListener('fullscreenchange', sync)
    document.addEventListener('keydown', close)
    document.addEventListener('pointerdown', outside)
    return () => {
      document.removeEventListener('fullscreenchange', sync)
      document.removeEventListener('keydown', close)
      document.removeEventListener('pointerdown', outside)
    }
  }, [])

  async function fullscreen() {
    setNotice('')
    try {
      if (full) await document.exitFullscreen()
      else await document.documentElement.requestFullscreen()
    } catch { setNotice('Fullscreen is unavailable in this browser.') }
  }

  function toggle(name: NonNullable<typeof panel>) {
    setPanel(panel === name ? null : name)
  }
  const state = voice.muted && voice.phase === 'Listening' ? 'Muted'
    : voice.live && voice.pipelineStatus ? pipelineLabels[voice.pipelineStatus] : voice.phase
  const label = full ? 'Exit fullscreen' : 'Enter fullscreen'

  return <main className="relative isolate flex min-h-dvh flex-col items-center overflow-hidden"
    data-phase={voice.phase} data-reduced={motion.reduced}>
    <div className="stars" aria-hidden="true" />
    <header className="absolute inset-x-0 top-0 z-10 flex items-center justify-between">
      <div className="brand flex items-center"><img src="/pasto.svg" alt="" />PASTO</div>
      <nav className="flex items-center gap-2 sm:gap-3" aria-label="View controls">
        <button className="icon" title="Transcript" aria-label="Transcript" aria-expanded={panel === 'Transcript'}
          onClick={() => toggle('Transcript')}><Captions /></button>
        <button className="icon" title="Settings" aria-label="Settings" aria-expanded={panel === 'Settings'}
          onClick={() => toggle('Settings')}><Settings2 /></button>
        {document.fullscreenEnabled && <button className="icon" title={label} aria-label={label} onClick={fullscreen}>
          {full ? <Minimize /> : <Maximize />}</button>}
      </nav>
    </header>

    <div className="stage">
      <Orb phase={voice.phase} levels={voice.levels} demo={voice.demo} reduced={motion.reduced} />
    </div>

    <section className="controls flex flex-col items-center" aria-label="Voice controls">
      <div className="status flex items-center" role="status">
        <span className="dot" />{voice.demo && 'Demo · '}{state}
      </div>
      <div className="actions flex items-center justify-center">
        {voice.demo ? <>
          <label className="pill secondary relative"><AudioLines />{voice.auto ? 'Auto cycle' : voice.phase}<ChevronDown size={15}/>
            <select className="absolute inset-0 w-full cursor-pointer opacity-0" aria-label="Preview state"
              value={voice.auto ? 'Auto' : voice.phase} onChange={event => voice.preview(event.target.value)}>
              <option value="Auto">Auto cycle</option>
              {phases.map(name => <option key={name}>{name}</option>)}
            </select>
          </label>
          <button className="pill primary" onClick={() => voice.end()}><Square size={16}/>Exit demo</button>
        </> : voice.live ? <>
          {voice.mode === 'pipeline' && voice.pipelineStatus && <button className="pill primary"
            disabled={voice.pipelineStatus !== 'ready' && voice.pipelineStatus !== 'recording'} onClick={voice.toggleRecording}>
            {voice.pipelineStatus === 'recording' ? <><Square size={16}/>Send turn</> : <><Mic/>Record turn</>}
          </button>}
          {voice.mode === 'realtime' && voice.phase !== 'Connecting' && <button className="pill secondary" aria-pressed={voice.muted} onClick={voice.toggleMute}>
            {voice.muted ? <MicOff/> : <Mic/>}{voice.muted ? 'Unmute' : 'Mute'}
          </button>}
          <button className="pill stop" onClick={() => voice.end()}><PhoneOff/>
            {voice.phase === 'Connecting' ? 'Cancel' : 'End session'}</button>
        </> : <>
          <button className="pill primary" onClick={() => { setNotice(''); voice.start(device) }}><Mic/>
            {voice.mode === 'pipeline' ? 'Start pipeline' : 'Start Realtime'}</button>
          <button className="pill secondary" onClick={() => { setNotice(''); voice.startDemo() }}><Play/>Demo mode</button>
        </>}
      </div>
      {voice.demo ? <div className="sub demo-extras">
        <select aria-label="Preview visualization" value={voice.visualization?.kind ?? ''}
          onChange={event => {
            const option = demoViewOptions.find(({ kind }) => kind === event.target.value)
            voice.previewVisualization(option ? demoViews[option.kind] : null)
          }}>
          <option value="">Visualization preview</option>
          {demoViewOptions.map(({ kind, label }) => <option key={kind} value={kind}>{label}</option>)}
        </select>
        <span>Microphone off</span>
      </div> :
        <button className="sub flex items-center justify-center gap-2" disabled={busy} aria-expanded={panel === 'Microphone'}
          onClick={() => toggle('Microphone')}><Mic size={15}/>
          <span className="max-w-56 truncate">{device ? selected?.label || 'Selected microphone' : 'Default microphone'}</span>
          {!busy && <ChevronDown size={14}/>}
        </button>}
      {(notice || voice.message) && <p role="alert" className="message">{notice || voice.message}</p>}
    </section>

    {voice.visualization && <VisualizationPanel view={voice.visualization} dismiss={voice.dismissVisualization} demo={voice.demo} />}
    {panel && <aside ref={dialog} className={'panel ' + (panel === 'Microphone' ? 'devices' : '')} aria-label={panel}>
      <div className="flex items-center justify-between">
        <h2>{panel}</h2><button className="close" aria-label="Close" onClick={() => setPanel(null)}><X size={18}/></button>
      </div>
      {panel === 'Transcript' ? <Transcript lines={voice.lines} demo={voice.demo}/> :
        panel === 'Microphone' ? <>
          {[{ deviceId: '', label: 'Default microphone' }, ...devices].map((item, index) =>
            <button key={item.deviceId} className="row w-full text-left" onClick={() => { setDevice(item.deviceId); setPanel(null) }}>
              {item.label || 'Microphone ' + index}{device === item.deviceId && <Check size={17}/>}
            </button>)}
          {!devices.length && <p>More devices may appear after you allow microphone access during a session.</p>}
        </> : <>
          <label className="row">Reduce motion<input type="checkbox" checked={motion.reduced} disabled={motion.system} onChange={motion.toggle}/></label>
          {voice.config && <VoiceProviders config={voice.config} mode={voice.mode} onMode={voice.setMode}
            busy={busy} latency={voice.latency}/>}
          {voice.config && <Integrations csrf={voice.config.csrf}/>}
          {voice.config && <form method="post" action="/logout" onSubmit={() => voice.end()}>
            <input type="hidden" name="_csrf" value={voice.config.csrf}/>
            <button className="row w-full">Sign out<LogOut size={17}/></button>
          </form>}
        </>}
    </aside>}
  </main>
}

export default App
