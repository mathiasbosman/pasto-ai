// Fixed seed keeps the silhouette consistent across loads and context restores.
export function particles() {
  let seed = 794
  const random = () => {
    seed = (Math.imul(seed, 1664525) + 1013904223) >>> 0
    return seed / 4294967296
  }
  const points: number[] = []
  const attributes: number[] = []
  function add(a: number, b: number, radius: number, layer: number, light: number) {
    points.push(a, b, radius)
    attributes.push(layer, random(), light)
    // Sparse, wide point sprites add a soft halo in the same draw call.
    if (layer >= 1 && layer <= 4 && points.length % 13 === 0) {
      points.push(a, b, radius)
      attributes.push(layer, -1, light)
    }
  }

  for (let i = 0; i < 24500; i++) {
    const radius = 1 - random() ** 3 * 0.3 + (random() - 0.5) * 0.05
    add(random() * 6.283, Math.asin(random() * 2 - 1), radius, 0, 0.18 + random() ** 4)
  }
  // Neighboring strands share a deformation field, like currents on a fluid surface.
  for (let band = 1; band <= 4; band++) {
    for (let strand = 0; strand < 34; strand++) {
      const offset = (strand - 17) / 17
      const light = (0.25 + 0.65 * random()) * (1.1 - Math.abs(offset) * 0.75)
      const n = Math.round(390 + random() * 230)
      for (let j = 0; j < n; j++) {
        const a = (j + random() * 0.65) * Math.PI * 2 / n
        const jitter = (random() - 0.5) * (strand % 4 === 0 ? 0.065 : 0.006)
        add(a, offset + jitter, 0.94 + jitter + random() * 0.008, band, light * (0.4 + random()))
      }
    }
  }
  for (let i = 0; i < 5600; i++) {
    add(random() * 6.283, Math.asin(random() * 2 - 1), 1.01 + random() ** 3 * 0.39, 5, random() ** 3)
  }
  return { position: new Float32Array(points), data: new Float32Array(attributes) }
}

export const vertex = /* glsl */ `
  attribute vec3 data;
  uniform float t, pixelScale, pulse, focus, speed, energy, still;
  varying vec3 tint;
  varying float intensity;
  mat2 rotate(float a) { return mat2(cos(a), sin(a), -sin(a), cos(a)); }
  void main() {
    float layer = data.x, seed = data.y;
    float a = position.x + t * (0.05 + layer * 0.006);
    float b = position.y;
    float r = position.z;
    bool ribbon = layer > 0.5 && layer < 4.5;
    float s = t * 0.36;
    if (ribbon) {
      float lane = b;
      b = 0.26 * sin(a * 2.0 + layer * 2.3 + s)
        + 0.16 * sin(a * 3.0 - s * 0.8 + layer)
        + (0.22 + 0.16 * sin(a * 3.0 - s + layer)) * lane
        + 0.08 * sin(a * 5.0 + lane * 2.5 + s);
      r += 0.06 * sin(3.0 * a + lane * 2.0 + layer + s) + 0.025 * lane;
    }
    vec3 p = vec3(cos(b)*cos(a), sin(b), cos(b)*sin(a));
    if (ribbon) {
      p.yz = rotate(0.38 * sin(layer * 3.7 + 0.45*s)) * p.yz;
      p.xy = rotate(layer * 1.75 + 0.36 * sin(layer + 0.3*s)) * p.xy;
    }
    p.xz = rotate(s * 0.32) * p.xz;
    float wave = sin(5.0*p.x + 3.0*p.y + s) * cos(4.0*p.y - 3.0*p.z + s)
      + 0.45*sin(8.0*p.z + 4.0*p.y - s);
    r += (0.038 + pulse * 0.09 + speed * 0.04) * wave;
    r *= 1.0 + 0.021*sin(s*1.65) + 0.14*pulse;
    r *= 1.0 - focus * (0.18 + 0.23 * sin(6.28*seed + 2.2*t));
    p.xy = rotate(speed * sin(p.z * 5.0 + s) * 0.27) * p.xy;

    float rim = pow(1.0 - abs(p.z), 3.0);
    float gleam = 0.5 + 0.5*sin(5.0*p.x + 2.0*p.y + 3.0*p.z + s + layer);
    float cyan = clamp(0.48 + 0.55*p.y - 0.28*p.x + 0.32*sin(p.x*4.0 + 2.0*p.y + s*0.7)
      + 0.22*gleam, 0.0, 1.0);
    tint = mix(vec3(0.035,0.28,1.0), vec3(0.06,0.94,1.0), cyan);
    tint += vec3(0.65,0.32,0.04) * smoothstep(0.8,1.0,seed);
    tint = mix(tint, vec3(1.0,0.32+0.29*cyan,0.055), energy);
    tint = mix(tint, vec3(0.36,0.49,0.64), still);
    intensity = data.z * (0.49 + 0.92*gleam + rim*0.55) * (1.0 + pulse + 0.45*speed);
    intensity *= p.z < 0.0 ? 0.41 : 1.0;
    if (layer > 4.5) intensity *= 1.6 * (1.0 - smoothstep(1.04,1.4,r));
    if (!ribbon) intensity *= 0.65 + 0.35*sin(t*0.7 + seed*56.0);
    intensity *= 1.0 - 0.44*still;
    gl_Position = vec4(p.xy*r*0.70, p.z*0.3, 1.0);
    float size = ribbon ? 1.36 + seed*1.9 : 1.25 + seed*3.2;
    if (seed < 0.0) {
      size = 29.0;
      intensity *= 0.035;
    }
    gl_PointSize = max(1.5, size * pixelScale * (1.0 + 0.35*p.z + 0.45*pulse));
  }
`
export const fragment = /* glsl */ `
  varying vec3 tint;
  varying float intensity;
  void main() {
    vec2 d = gl_PointCoord * 2.0 - 1.0;
    float dist = dot(d,d);
    float light = exp(-4.3*dist) + 0.085 * max(0.0,1.0-dist);
    gl_FragColor = vec4(tint * intensity * light * 1.15, min(1.0, intensity * light));
  }
`
