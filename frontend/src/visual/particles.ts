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
  uniform float t, pixelScale, disruption, inputLevel, outputLevel;
  uniform vec4 shapes; // Listening, Speaking, Thinking, Connecting
  uniform vec2 resting; // Error, Disconnected
  uniform vec4 inwardRadii, inwardStrengths, outwardRadii, outwardStrengths;
  varying vec3 tint;
  varying float intensity;
  const float TAU = 6.2831853;
  mat2 rotate(float a) { return mat2(cos(a), sin(a), -sin(a), cos(a)); }

  float ripples(float radius, vec4 centers, vec4 strengths, float width) {
    vec4 distance = abs(vec4(radius) - centers);
    return dot(strengths, 1.0 - smoothstep(vec4(0.0), vec4(width), distance));
  }

  void main() {
    float layer = data.x, seed = data.y;
    float a = position.x + t * (0.05 + layer * 0.006);
    float b = position.y;
    float r = position.z;
    bool ribbon = layer > 0.5 && layer < 4.5;
    bool dust = layer > 4.5;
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
    r += 0.038 * wave;
    r *= 1.0 + (0.026 * sin(t * 0.95) + 0.009 * sin(t * 0.61)) * (1.0 - resting.y);
    vec3 point = p * r;
    float visibility = 1.0;
    float light = 1.0;

    // Projected wavefronts cross the sphere in opposite directions and carry their birth amplitude.
    if (shapes.x + shapes.y > 0.001) {
      float radius = length(point.xy);
      vec2 direction = point.xy / max(radius, 0.001);
      float incoming = ripples(radius, inwardRadii, inwardStrengths, 0.072) * shapes.x;
      float outgoing = ripples(radius, outwardRadii, outwardStrengths, 0.115) * shapes.y;
      float well = 1.0 - smoothstep(0.0, 0.64, radius);
      point.xy += direction * (shapes.x * (0.13 * well - 0.04 * inputLevel * radius)
        + shapes.y * 0.035 * radius - 0.16 * incoming + 0.19 * outgoing);
      light *= 1.0 - 0.69 * shapes.x * well + 0.52 * shapes.y * well + 1.8 * incoming + 2.4 * outgoing;

      if (dust) {
        float randomAngle = position.x;
        float scatter = sin(position.y * 45.0);
        int slot = int(seed * 4.0);
        float mixWeight = shapes.x + shapes.y;
        float listening = shapes.x / mixWeight;
        float ringRadius = mix(outwardRadii[slot], inwardRadii[slot], listening);
        float crest = mix(outwardStrengths[slot], inwardStrengths[slot], listening);
        float radiusOffset = scatter * mix(0.088, 0.034, listening)
          + 0.018 * sin(randomAngle * 5.0 + ringRadius * 5.0);
        vec2 ring = vec2(cos(randomAngle), sin(randomAngle)) * (ringRadius + radiusOffset);
        point.xy = mix(point.xy, ring, min(1.0, mixWeight));
        visibility = mix(visibility, crest * (1.8 - abs(scatter)), min(1.0, mixWeight));
      }
    }

    // The ribbons unwind into four arms. Diffuse particles orbit the same inclined plane.
    if (shapes.z > 0.001) {
      float lane = position.y;
      float sweep = position.x / TAU;
      float orbit = 0.18 + 0.94 * sweep;
      float angle = layer * TAU / 4.0 + sweep * 9.0
        + lane * (0.23 + sweep * 0.33) + t * 1.23 + 0.33 * sin(t * 0.91 - sweep * 4.0);
      float height = lane * 0.10;
      if (!ribbon) {
        orbit = dust ? 0.99 + (position.z - 1.0) * 0.87 : 0.10 + 0.77 * seed;
        angle = position.x + t * (1.57 - 0.72 * orbit);
        height = lane * (dust ? 0.056 : 0.16);
      }
      vec3 vortex = vec3(cos(angle) * orbit, sin(angle) * orbit * 0.53 + height, sin(angle) * orbit * 0.65);
      vortex.xy = rotate(-0.49 + 0.16 * sin(t * 0.56)) * vortex.xy;
      point = mix(point, vortex, shapes.z);
      visibility *= mix(1.0, ribbon ? 0.93 : dust ? 0.72 : 0.29, shapes.z);
    }

    // A particle fades out at the destination before recycling at the edge.
    if (shapes.w > 0.001) {
      float lane = ribbon ? clamp(position.y, -0.99, 0.99) : sin(position.y * 19.0);
      float spoke = floor((lane + 1.0) * 1.5);
      float sweep = position.x / TAU;
      float travel = fract(sweep + 0.07 * spoke + 0.13 * layer + t * 0.71);
      float distance = 1.24 * pow(1.0 - travel, 1.27) + 0.05;
      float angle = layer * TAU / 4.0 + spoke * TAU / 12.0 + 0.52 * travel * travel
        + 0.19 * (fract((lane + 1.0) * 1.5) - 0.5) + 0.08 * sin(layer + t);
      float trail = smoothstep(0.0, 0.17, travel) * (1.0 - smoothstep(0.83, 1.0, travel));
      float packet = 0.26 + 0.74 * pow(0.5 + 0.5 * cos(TAU * (2.0 * sweep + 0.17 * lane)), 8.0);
      vec3 stream = vec3(cos(angle), sin(angle), 0.78 * p.z) * distance;
      if (layer < 0.5) {
        stream = mix(stream, p * (0.06 + 0.18 * seed), 0.73);
      }
      point = mix(point, stream, shapes.w);
      visibility *= mix(1.0, trail * (ribbon ? 0.80 * packet : 0.34), shapes.w);
    }

    // One damped sideways interruption, with a quiet afterglow if Error is held.
    point.x += disruption * 0.12 * sin(point.y * 15.0 + t * 23.0);
    point.xy *= 1.0 - 0.09 * disruption;
    float rim = pow(1.0 - abs(p.z), 3.0);
    float gleam = 0.5 + 0.5*sin(5.0*p.x + 2.0*p.y + 3.0*p.z + s + layer);
    float cyan = clamp(0.48 + 0.55*p.y - 0.28*p.x + 0.32*sin(p.x*4.0 + 2.0*p.y + s*0.7)
      + 0.22*gleam, 0.0, 1.0);
    tint = mix(vec3(0.035,0.28,1.0), vec3(0.06,0.94,1.0), cyan);
    tint += vec3(0.65,0.32,0.04) * smoothstep(0.8,1.0,seed);
    tint = mix(tint, vec3(1.0,0.32+0.29*cyan,0.055), 0.24 * resting.x + 0.76 * disruption);
    tint = mix(tint, vec3(0.26,0.42,0.58), resting.y * 0.90);
    intensity = data.z * (0.49 + 0.92*gleam + rim*0.55) * light * visibility;
    intensity *= p.z < 0.0 ? 0.41 : 1.0;
    if (dust) intensity *= 1.6 * mix(1.0 - smoothstep(1.04,1.4,r), 1.0, max(max(shapes.x, shapes.y), shapes.z));
    if (!ribbon) intensity *= 0.65 + 0.35*sin(t*0.7 + seed*56.0);
    intensity *= (1.0 - 0.75 * resting.y) * (1.0 - 0.21 * resting.x);
    gl_Position = vec4(point.xy * 0.70, point.z * 0.3, 1.0);
    float size = ribbon ? 1.36 + seed*1.9 : 1.25 + seed*3.2;
    if (seed < 0.0) {
      size = 29.0;
      intensity *= 0.035;
    }
    gl_PointSize = max(1.5, size * pixelScale * (1.0 + 0.35*p.z + 0.24 * outputLevel));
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
