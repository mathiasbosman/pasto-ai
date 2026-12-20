import { useEffect, useRef, useState } from 'react'
import type { Config, PipelineStage, VoiceMode } from './voice/types'

type Component = PipelineStage | 'REALTIME'

interface Props {
  config: Config
  mode: VoiceMode
  onMode(mode: VoiceMode): void
  busy: boolean
  latency: Partial<Record<PipelineStage, number>>
}

interface ConnectionTest {
  connected: boolean
  millis: number
  code?: string
}

export default function VoiceProviders({ config, mode, onMode, busy, latency }: Props) {
  const request = useRef<AbortController | null>(null)
  const [testing, setTesting] = useState<Component>()
  const [results, setResults] = useState<Partial<Record<Component, string>>>({})
  useEffect(() => () => request.current?.abort(), [])

  async function test(component: Component) {
    request.current?.abort()
    const controller = new AbortController()
    request.current = controller
    setTesting(component)
    setResults(previous => ({ ...previous, [component]: undefined }))
    try {
      const response = await fetch('/api/providers/' + component + '/test', {
        method: 'POST', headers: { 'X-CSRF-TOKEN': config.csrf }, signal: controller.signal,
      })
      let message: string
      if (response.status === 429) message = 'Please wait before testing again.'
      else if (!response.ok) message = 'Could not test the provider. Check the server connection.'
      else {
        const result: ConnectionTest = await response.json()
        message = result.connected ? 'Connected · ' + result.millis + ' ms'
          : result.code === 'TIMEOUT' ? 'Timed out. Check the endpoint and timeout.'
            : result.code === 'REJECTED' ? 'Provider rejected the test. Check model, voice or access settings.'
              : 'Connection failed. Check the server configuration and network.'
      }
      if (!controller.signal.aborted) setResults(previous => ({ ...previous, [component]: message }))
    } catch {
      if (!controller.signal.aborted) {
        setResults(previous => ({ ...previous, [component]: 'Connection test interrupted.' }))
      }
    } finally {
      if (!controller.signal.aborted) setTesting(undefined)
    }
  }

  const pipeline = config.pipeline
  const rows: { id: Component; label: string; detail: string; configured: boolean }[] = mode === 'realtime'
    ? [{ id: 'REALTIME', label: 'OpenAI Realtime', detail: config.model + ' · ' + config.voice, configured: config.configured }]
    : [
      { id: 'STT', label: 'Whisper · Speech to text', detail: (pipeline?.sttModel || 'Server model') + ' · ' + (pipeline?.sttLanguage || 'Auto language'), configured: !!pipeline?.sttConfigured },
      { id: 'LLM', label: pipeline?.llmProvider === 'OPENAI_COMPATIBLE' ? 'OpenAI-compatible LLM' : 'Ollama',
        detail: pipeline?.llmModel || 'Language model', configured: !!pipeline?.llmConfigured },
      { id: 'TTS', label: 'Piper · Text to speech', detail: pipeline?.ttsVoice || 'Server voice', configured: !!pipeline?.ttsConfigured },
    ]

  return <section className="provider-settings" aria-label="Voice providers">
    <label className="row">Voice provider
      <select value={mode} disabled={busy} onChange={event => onMode(event.target.value as VoiceMode)}>
        <option value="realtime">OpenAI Realtime</option>
        <option value="pipeline">Modular pipeline</option>
      </select>
    </label>
    {mode === 'pipeline' && <p>Record and send one turn at a time.</p>}
    {rows.map(({ id, label, detail, configured }) => <div key={id} className="provider-row">
      <div className="row">
        <div>
          {label}
          <span className="provider-detail">{configured ? detail : 'Requires server configuration'}</span>
        </div>
        {configured && <button className="test-integration" aria-label={'Test ' + label + ' connection'}
          disabled={!!testing} onClick={() => void test(id)}>
          {testing === id ? 'Testing…' : 'Test'}
        </button>}
      </div>
      {(results[id] || (id !== 'REALTIME' && latency[id] !== undefined)) && <p role="status">
        {id !== 'REALTIME' && latency[id] !== undefined && 'Last turn · ' + latency[id] + ' ms. '}
        {results[id]}
      </p>}
    </div>)}
  </section>
}
