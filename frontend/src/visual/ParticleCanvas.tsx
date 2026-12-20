import { useEffect, useMemo, useRef, useState } from 'react'
import { Canvas, useFrame, useThree } from '@react-three/fiber'
import { AdditiveBlending, MathUtils, type ShaderMaterial } from 'three'
import { fragment, particles, vertex } from './particles'
import type { OrbProps as Props } from './Orb'

function Field({ phase, levels, demo, reduced }: Props) {
  const buffers = useMemo(particles, [])
  const material = useRef<ShaderMaterial>(null)
  const uniforms = useMemo(() => ({
    t: { value: 0 }, pixelScale: { value: 1 }, pulse: { value: 0 },
    focus: { value: 0 }, speed: { value: 0 }, energy: { value: 0 }, still: { value: 0 },
  }), [])
  const invalidate = useThree(state => state.invalidate)
  const gl = useThree(state => state.gl)
  const [lost, setLost] = useState(false)
  useEffect(() => {
    function onLoss() { setLost(true) }
    const canvas = gl.domElement
    canvas.addEventListener('webglcontextlost', onLoss)
    return () => canvas.removeEventListener('webglcontextlost', onLoss)
  }, [gl])
  useEffect(() => {
    invalidate()
    if (reduced) return
    const handle = window.setInterval(() => {
      if (!document.hidden) invalidate()
    }, 1000 / (phase === 'Idle' || phase === 'Disconnected' ? 24 : 36))
    return () => clearInterval(handle)
  }, [invalidate, phase, reduced])

  useFrame(({ size, viewport }, delta) => {
    const dt = Math.min(delta, 0.09)
    if (!material.current) return
    const u = material.current.uniforms
    const approach = (field: { value: number }, target: number, rate = 4) => {
      field.value = reduced ? target : MathUtils.damp(field.value, target, rate, dt)
    }
    const speaking = phase === 'Speaking'
    const reactive = speaking || phase === 'Listening'
    const level = demo ? 0.48 + 0.3 * Math.sin(u.t.value * 5) : speaking ? levels.output : levels.input
    approach(u.pulse, reactive && !reduced ? level * (speaking ? 1 : 0.68) : 0, 14)
    approach(u.focus, phase === 'Connecting' ? 1 : 0)
    approach(u.speed, phase === 'Thinking' ? 1 : 0)
    approach(u.energy, phase === 'Error' ? 1 : 0)
    approach(u.still, phase === 'Disconnected' ? 1 : 0)
    if (!reduced) u.t.value += dt * (0.62 + 1.9*u.speed.value + 0.6*u.pulse.value)
    u.pixelScale.value = Math.max(0.71, size.width / 670) * viewport.dpr
  })
  if (lost) throw new Error('Graphics context lost')
  return <points frustumCulled={false}>
    <bufferGeometry>
      <bufferAttribute attach="attributes-position" args={[buffers.position, 3]} />
      <bufferAttribute attach="attributes-data" args={[buffers.data, 3]} />
    </bufferGeometry>
    <shaderMaterial ref={material} vertexShader={vertex} fragmentShader={fragment} uniforms={uniforms}
      transparent premultipliedAlpha blending={AdditiveBlending} depthWrite={false} depthTest={false} />
  </points>
}

export default function ParticleCanvas(props: Props) {
  return (
      <Canvas frameloop="demand" dpr={[1, 1.5]} gl={{ antialias: false, powerPreference: 'low-power', alpha: true }}>
        <Field {...props} />
      </Canvas>
  )
}
