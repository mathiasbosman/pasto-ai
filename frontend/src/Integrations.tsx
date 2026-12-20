import { useEffect, useState } from 'react'

type Integration = { id: string; name: string; enabled: boolean }
type RemoteTool = { name: string; readOnly: boolean; approved: boolean }
type TestResult = { id: string; message: string; tools: RemoteTool[] }

export default function Integrations({ csrf }: { csrf: string }) {
  const [integrations, setIntegrations] = useState<Integration[]>([])
  const [testing, setTesting] = useState('')
  const [result, setResult] = useState<TestResult>()
  const [unavailable, setUnavailable] = useState(false)
  const [lifecycle] = useState(() => ({ active: new AbortController() }))

  useEffect(() => {
    const controller = new AbortController()
    lifecycle.active = controller
    fetch('/api/integrations', { signal: controller.signal }).then(response => {
      if (!response.ok) throw new Error()
      return response.json()
    }).then(setIntegrations).catch(() => {
      if (!controller.signal.aborted) setUnavailable(true)
    })
    return () => controller.abort()
  }, [lifecycle])

  async function test(id: string) {
    const signal = lifecycle.active.signal
    setTesting(id)
    setResult(undefined)
    try {
      const response = await fetch('/api/integrations/' + encodeURIComponent(id) + '/test', {
        method: 'POST', headers: { 'X-CSRF-TOKEN': csrf }, signal,
      })
      if (response.status === 429) {
        setResult({ id, message: 'Please wait before testing again.', tools: [] })
        return
      }
      if (!response.ok) throw new Error()
      setResult({ id, message: 'Connected', tools: await response.json() })
    } catch {
      if (!signal.aborted) setResult({ id, message: 'Could not connect or discover tools.', tools: [] })
    } finally {
      if (!signal.aborted) setTesting('')
    }
  }

  return <section className="integration-settings" aria-label="Integrations">
    <h3>Integrations</h3>
    {unavailable ? <p>Unavailable</p> : integrations.length === 0 && <p>No integrations configured.</p>}
    {integrations.map(item => <div key={item.id}>
      <div className="row">
        <span>{item.name}</span>
        {item.enabled ? <button className="test-integration" disabled={!!testing} onClick={() => void test(item.id)}>
          {testing === item.id ? 'Testing…' : 'Test connection'}
        </button> : <span>Disabled</span>}
      </div>
      {result?.id === item.id && <div role="status">
        <p>{result.message}</p>
        <ul>{result.tools.map((tool, i) => <li key={i}>
          {tool.name} <span>· {tool.approved ? 'Approved' : tool.readOnly ? 'Read-only, unapproved' : 'Blocked'}</span>
        </li>)}</ul>
      </div>}
    </div>)}
  </section>
}
