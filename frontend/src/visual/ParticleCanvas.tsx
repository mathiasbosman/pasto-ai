import { useEffect, useMemo, useRef, useState } from 'react'
import { Canvas, useFrame, useThree } from '@react-three/fiber'
import { AdditiveBlending, Vector2, Vector4, type ShaderMaterial } from 'three'
import { fragment, particles, vertex } from './particles'
import { animateOrb, OrbMotion } from './motion'
import type { OrbProps as Props } from './Orb'

function Field({ phase, levels, demo, reduced }: Props) {
  const buffers = useMemo(particles, [])
  const material = useRef<ShaderMaterial>(null)
  const [motion] = useState(() => new OrbMotion())
  const uniforms = useMemo(() => ({
    t: { value: 0 }, pixelScale: { value: 1 }, disruption: { value: 0 },
    inputLevel: { value: 0 }, outputLevel: { value: 0 },
    shapes: { value: new Vector4() }, resting: { value: new Vector2() },
    inwardRadii: { value: motion.inward.radii }, inwardStrengths: { value: motion.inward.strengths },
    outwardRadii: { value: motion.outward.radii }, outwardStrengths: { value: motion.outward.strengths },
  }), [motion])
  const invalidate = useThree(state => state.invalidate)
  const gl = useThree(state => state.gl)
  const [lost, setLost] = useState(false)
  useEffect(() => {
    function onLoss() { setLost(true) }
    const canvas = gl.domElement
    canvas.addEventListener('webglcontextlost', onLoss)
    return () => canvas.removeEventListener('webglcontextlost', onLoss)
  }, [gl])

  useEffect(() => animateOrb(phase, dt => {
    const u = material.current?.uniforms
    if (!u) return false
    const active = motion.step(phase, levels, dt, reduced, demo)
    const mix = motion.mix
    u.t.value = reduced ? 0 : motion.time
    u.shapes.value.set(mix.Listening, mix.Speaking, mix.Thinking, mix.Connecting)
    u.resting.value.set(mix.Error, mix.Disconnected)
    u.inputLevel.value = motion.input
    u.outputLevel.value = motion.output
    u.disruption.value = motion.disruption
    invalidate()
    return active
  }), [phase, levels, demo, reduced, motion, invalidate])

  useFrame(({ size, viewport }) => {
    if (material.current) {
      material.current.uniforms.pixelScale.value = Math.max(0.71, size.width / 670) * viewport.dpr
    }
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
