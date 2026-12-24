package com.audiorouter.world

/**
 * The small programs that run on the graphics chip. All share the [SCENE] block; the world is
 * in metres around the camera's target: x east, y north, z up.
 */
internal object Shaders {
    const val SCENE_BYTES = 3 * 64 + 13 * 16

    private const val SCENE = """
layout(std140) uniform Scene {
  mat4 uView;       // to the screen
  mat4 uNearShade;  // to the shadow picture of the bikes, 0..1
  mat4 uFarShade;   // to the shadow picture of houses and trees, 0..1
  vec4 uEye;        // camera; w: metres a pixel covers at 1 m
  vec4 uToSun;      // w: night 0..1
  vec4 uSun;        // colour; w: how dark shadows are
  vec4 uSkyUp;      // light from above; w: seconds
  vec4 uSkyDown;    // light from the ground; w: haze per metre
  vec4 uZenith;     // w: 1 if there are bike shadows
  vec4 uHorizon;    // w: 1 if there are house shadows
  vec4 uGlow;       // around the sun; w: exposure
  vec4 uBeamAt;     // headlight; w: on 0..1
  vec4 uBeamTo;     // its direction
  vec4 uPlace;      // xy: where the pattern of the land starts; z: its scale; w: dryness
  vec4 uFocus;      // what must stay visible (the bike); w: how wide, 0: nothing
  vec4 uMisc;       // x: how much it's a map from above 0..1, y: picture height in pixels, z: height by width, w: 1 with smoothed edges
};
"""

    private const val TOP = "#version 300 es\nprecision highp float;\nprecision highp int;\nprecision highp sampler2DShadow;\n$SCENE"

    /** Sky, haze, sunlight with shadows, headlight, and the way to the screen's colours. */
    private const val LIGHT = """
uniform highp sampler2DShadow uNearMap;
uniform highp sampler2DShadow uFarMap;
uniform sampler2D uNoise;

vec3 sky(vec3 d) {
  float h = max(d.z, 0.0);
  vec3 c = mix(uHorizon.rgb, uZenith.rgb, 1.0 - pow(1.0 - min(h * 1.05, 1.0), 3.2));
  float s = max(dot(d, uToSun.xyz), 0.0);
  float low = 1.0 - uToSun.z;
  c += uGlow.rgb * (pow(s, 5.0) * 0.30 * low + pow(s, 40.0) * 0.35);
  return c;
}

vec3 haze(vec3 c, vec3 p) {
  vec3 d = p - uEye.xyz;
  float l = length(d);
  float f = 1.0 - exp(-pow(l * uSkyDown.w, 1.35));
  d /= max(l, 0.001);
  return mix(c, sky(normalize(vec3(d.xy, max(d.z, 0.0) + 0.015))), f);
}

float shade(vec3 p, vec3 n) {
  float lit = 1.0;
  if (uZenith.w > 0.5) {
    vec3 q = (uNearShade * vec4(p + n * 0.012, 1.0)).xyz;
    if (all(lessThan(abs(q - 0.5), vec3(0.495)))) {
      float a = texture(uNearMap, vec3(q.xy, q.z - 0.0008));
      a += texture(uNearMap, vec3(q.xy + vec2(0.0011, 0.0004), q.z - 0.0008));
      a += texture(uNearMap, vec3(q.xy + vec2(-0.0005, 0.0011), q.z - 0.0008));
      lit = a / 3.0;
    }
  }
  if (uHorizon.w > 0.5) {
    vec3 q = (uFarShade * vec4(p + n * 0.25, 1.0)).xyz;
    vec3 e = abs(q - 0.5);
    float edge = max(e.x, max(e.y, e.z));
    if (edge < 0.495) {
      float t = 0.7 / 2048.0;
      float a = texture(uFarMap, vec3(q.xy + vec2(-t, -t * 0.4), q.z - 0.0012));
      a += texture(uFarMap, vec3(q.xy + vec2(t * 0.4, -t), q.z - 0.0012));
      a += texture(uFarMap, vec3(q.xy + vec2(t, t * 0.4), q.z - 0.0012));
      a += texture(uFarMap, vec3(q.xy + vec2(-t * 0.4, t), q.z - 0.0012));
      lit *= mix(a * 0.25, 1.0, smoothstep(0.42, 0.495, edge));
    }
  }
  return mix(1.0, lit, uSun.w);
}

// The bike's headlight on what's in front of it.
vec3 beam(vec3 p, vec3 n) {
  if (uBeamAt.w < 0.01) return vec3(0.0);
  vec3 d = p - uBeamAt.xyz;
  float l = length(d);
  d /= max(l, 0.01);
  float side = dot(d, uBeamTo.xyz);
  float cone = smoothstep(0.76, 0.99, side);
  cone *= cone * (1.0 - 0.93 * smoothstep(-0.03, 0.07, d.z)); // dipped: little goes up
  float facing = max(dot(n, -d), 0.0) * 0.6 + 0.4;
  return vec3(1.0, 0.94, 0.82) * uBeamAt.w * cone * facing * 16.0 / (7.0 + l * l * 0.05) * smoothstep(0.3, 2.0, l);
}

vec3 lit(vec3 albedo, vec3 n, vec3 p, float open) {
  float s = max(dot(n, uToSun.xyz), 0.0);
  if (s > 0.0) s *= shade(p, n);
  return albedo * (uSun.rgb * s + mix(uSkyDown.rgb, uSkyUp.rgb, n.z * 0.5 + 0.5) * open + beam(p, n));
}

vec4 screen(vec3 c) {
  c *= uGlow.w;
  c = c * (2.51 * c + 0.03) / (c * (2.43 * c + 0.59) + 0.14);
  c = pow(clamp(c, 0.0, 1.0), vec3(1.0 / 2.2));
  c += (fract(52.9829 * fract(dot(gl_FragCoord.xy, vec2(0.06711, 0.00584)))) - 0.5) / 255.0;
  return vec4(c, 1.0);
}

float hash(vec2 p) {
  vec3 q = fract(vec3(p.xyx) * 0.1031);
  q += dot(q, q.yzx + 33.33);
  return fract((q.x + q.y) * q.z);
}
"""

    /** Lets the bike shine through whatever stands between it and the camera. */
    private const val SEE_THROUGH = """
void seeThrough(vec3 p) {
  if (uFocus.w <= 0.0) return;
  vec3 a = uFocus.xyz - uEye.xyz;
  float l = length(a);
  a /= l;
  float t = dot(p - uEye.xyz, a);
  if (t > l - uFocus.w * 0.8) return;
  float r = length(p - uEye.xyz - a * t);
  float hide = 1.0 - smoothstep(uFocus.w * 0.55, uFocus.w, r / (0.35 + 0.65 * t / l));
  float dither = fract(52.9829189 * fract(dot(floor(gl_FragCoord.xy), vec2(0.06711056, 0.00583715))));
  if (hide > dither) discard;
}
"""

    // ---------------------------------------------------------------- sky

    const val SKY_V = """${TOP}
out vec3 vDir;
uniform mat4 uBack; // from the screen to directions
void main() {
  vec2 p = vec2(gl_VertexID == 1 ? 3.0 : -1.0, gl_VertexID == 2 ? 3.0 : -1.0);
  vec4 d = uBack * vec4(p, 1.0, 1.0);
  vDir = d.xyz / d.w;
  gl_Position = vec4(p, 1.0, 1.0);
}
"""

    const val SKY_F = """${TOP}${LIGHT}
in vec3 vDir;
out vec4 o;
void main() {
  vec3 d = normalize(vDir);
  vec3 c = sky(d);
  float night = uToSun.w;
  float s = dot(d, uToSun.xyz);
  if (night < 0.9) {
    c += uSun.rgb * smoothstep(0.99985, 0.99996, s) * 14.0 * (1.0 - night);
    c += uSun.rgb * pow(max(s, 0.0), 900.0) * 0.6;
  } else {
    c += vec3(0.75, 0.8, 0.9) * smoothstep(0.99990, 0.99996, s) * 0.9;
  }
  if (d.z > 0.0) {
    // Clouds on a flat layer high up, thinner towards the horizon.
    vec2 q = d.xy / (d.z + 0.12) * 0.11 + uPlace.xy / 65536.0;
    vec4 a = texture(uNoise, q + uSkyUp.w * 0.00022);
    vec4 b = texture(uNoise, q * 3.7 - uSkyUp.w * 0.0005);
    float v = a.r * 0.68 + b.g * 0.32;
    float cover = smoothstep(0.52, 0.78, v) * smoothstep(0.015, 0.22, d.z);
    float thick = smoothstep(0.55, 0.95, v);
    vec3 cloud = (uSkyUp.rgb * 0.9 + uSun.rgb * (0.30 - 0.16 * thick)) * 0.85 + uGlow.rgb * pow(max(s, 0.0), 6.0) * 0.5;
    c = mix(c, cloud, cover * 0.75);
    if (night > 0.3) {
      vec2 g = d.xy / (1.0 + d.z) * 160.0;
      vec2 cell = floor(g);
      float h = hash(cell);
      vec2 at = vec2(hash(cell + 3.1), hash(cell + 7.7)) * 0.6 + 0.2;
      float star = step(0.93, h) * (1.0 - smoothstep(0.0, 0.10, length(fract(g) - at))) * (h - 0.92) * 14.0;
      c += vec3(0.8, 0.86, 1.0) * star * smoothstep(0.5, 1.0, night) * (1.0 - cover) * smoothstep(0.03, 0.25, d.z);
    }
  }
  o = screen(c);
}
"""

    // ---------------------------------------------------------------- land

    const val LAND_V = """${TOP}
layout(location = 0) in vec2 aAt;
layout(location = 1) in uint aCover;
uniform vec4 uTile; // where its corner is, metres per unit, zoom
out vec3 vPos;
out vec2 vIn;
flat out int vCover;
void main() {
  vPos = vec3(uTile.x + aAt.x * uTile.z, uTile.y - aAt.y * uTile.z, 0.0);
  vIn = aAt / 4096.0;
  vCover = int(aCover);
  gl_Position = uView * vec4(vPos, 1.0);
}
"""

    const val LAND_F = """${TOP}${LIGHT}
in vec3 vPos;
in vec2 vIn;
flat in int vCover;
uniform vec4 uTile;
uniform sampler2D uUrban;
uniform vec4 uCovers[16];
uniform vec3 uDry;
out vec4 o;

void main() {
  float away = length(vPos - uEye.xyz);
  vec2 w = vPos.xy * uPlace.z + uPlace.xy;
  vec4 broad = texture(uNoise, w / 1024.0);
  vec4 mid = texture(uNoise, w / 64.0);
  vec4 fine = texture(uNoise, w / 4.0);
  float close = 1.0 - smoothstep(12.0, 90.0, away);
  float patchy = 1.0 - smoothstep(2500.0, 9000.0, away);
  vec3 n = vec3(0.0, 0.0, 1.0);

  if (vCover == 9) { // water
    float t = uSkyUp.w;
    vec2 a = texture(uNoise, w / 32.0 + t * vec2(0.012, 0.007)).rg - 0.5;
    vec2 b = texture(uNoise, w / 8.0 - t * vec2(0.021, 0.013)).ba - 0.5;
    float calm = 1.0 / (1.0 + away * 0.008);
    n = normalize(vec3((a * 0.16 + b * 0.10) * calm, 1.0));
    vec3 d = normalize(vPos - uEye.xyz);
    vec3 r = reflect(d, n);
    r.z = abs(r.z);
    float f = 0.03 + 0.97 * pow(1.0 - clamp(dot(-d, n), 0.0, 1.0), 5.0);
    vec3 deep = uCovers[9].rgb * (uSkyUp.rgb * 0.75 + uSun.rgb * max(uToSun.z, 0.0) * 0.30) * (0.85 + 0.3 * broad.r);
    vec3 c = mix(deep, sky(r), clamp(f, 0.0, 0.9));
    c += uSun.rgb * pow(max(dot(r, uToSun.xyz), 0.0), 320.0) * 3.0 * uSun.w;
    o = screen(haze(c, vPos));
    return;
  }

  vec4 cover = uCovers[vCover];
  vec3 c = cover.rgb;
  float town = uTile.w > 13.5 ? texture(uUrban, vIn).r : 0.0;
  if (vCover == 0 || vCover == 3) {
    if (vCover == 0) c = mix(c, uDry, clamp(uPlace.w + (broad.g - 0.5) * 0.7, 0.0, 1.0));
    // Fields: crops, dry grass and ploughed earth.
    vec2 q = mat2(0.94, 0.34, -0.34, 0.94) * w + (mid.rg - 0.5) * 6.0;
    vec2 cell = floor(q / vec2(173.0, 118.0) + vec2(floor(q.y / 118.0) * 0.37, 0.0));
    float h = hash(cell);
    float k = hash(cell + 17.0);
    vec3 crop = h < 0.42 ? vec3(0.095, 0.150, 0.038) : h < 0.74 ? vec3(0.320, 0.260, 0.110) : vec3(0.185, 0.125, 0.075);
    float field = (vCover == 3 ? 0.62 : 0.34) * (1.0 - town) * patchy * (0.5 + 0.5 * k);
    c = mix(c, crop, field);
    float rows = sin((k > 0.5 ? q.x : q.y) * 2.4) * close * field;
    c *= 1.0 + rows * 0.16;
  }
  // Towns: concrete, dust and here and there a bit of green.
  float calm = 1.0;
  float built = vCover == 8 ? 1.0 : vCover == 0 ? smoothstep(0.15, 0.8, town) : 0.0;
  if (built > 0.0) {
    vec3 ground = mix(uCovers[8].rgb, vec3(0.355, 0.270, 0.180), uPlace.w * 0.75) * (0.80 + 0.40 * mid.g);
    ground = mix(ground, vec3(0.135, 0.132, 0.130), smoothstep(0.58, 0.66, mid.a) * 0.65);
    ground = mix(ground, uCovers[1].rgb, smoothstep(0.60, 0.72, broad.r + (mid.b - 0.5) * 0.25) * (1.0 - 0.6 * uPlace.w));
    float slab = max(abs(fract(w.x / 1.2) - 0.5), abs(fract(w.y / 1.2) - 0.5));
    ground *= 1.0 - 0.25 * smoothstep(0.485, 0.497, slab) * close;
    c = mix(c, ground, built);
    calm = 1.0 - 0.65 * built;
  }
  // Unevenness: big patches always, small ones close by.
  float rough = cover.w;
  float v = (broad.r - 0.5) * 0.9 * patchy + (mid.r - 0.5) * 1.3 * (1.0 - smoothstep(300.0, 1500.0, away)) + (fine.r - 0.5) * 1.5 * close;
  c *= clamp(1.0 + v * (0.25 + rough * 0.75) * calm, 0.45, 1.6);
  c *= 1.0 + (texture(uNoise, w / 1.5).b - 0.5) * 0.5 * close;
  n = normalize(vec3((fine.gb - 0.5) * 0.5 * close * (0.3 + rough), 1.0));
  vec3 col = lit(c, n, vPos, 1.0);
  // Towns glow at night.
  col += c * vec3(1.0, 0.76, 0.52) * town * uToSun.w * 0.18;
  o = screen(haze(col, vPos));
}
"""

    // ---------------------------------------------------------------- roads

    const val ROAD_V = """${TOP}
layout(location = 0) in vec2 aAt;
layout(location = 1) in vec3 aSide;  // normal and which side
layout(location = 2) in uint aStyle;
layout(location = 3) in float aAlong;
layout(location = 4) in vec4 aSize;  // half width, clear of junctions, least pixels, flags
uniform vec4 uTile;
uniform float uCasing;
out vec3 vPos;
out vec2 vIn;
out float vAcross;
out float vAlong;
out float vClear;
flat out float vHalf;
flat out float vDrawn;
flat out int vStyle;
flat out int vFlags;
void main() {
  vec3 p = vec3(uTile.x + aAt.x * uTile.z, uTile.y - aAt.y * uTile.z, 0.0);
  float half_ = aSize.x * 0.25;
  float px = (uView * vec4(p, 1.0)).w * uEye.w; // metres a pixel covers here
  vStyle = int(aStyle);
  vFlags = int(aSize.w + 0.5);
  float drawn = max(half_, aSize.z * 0.05 * px * 0.5 * (uMisc.y / 1100.0));
  if (uCasing > 0.5) {
    bool street = vStyle <= 2;
    drawn += street ? max(1.7, px * 0.9) : vStyle == 5 ? 1.1 : 0.0;
  }
  float side = aSide.z / 127.0;
  p.xy += vec2(aSide.x, -aSide.y) / 63.0 * drawn; // the middle has no direction
  vPos = p;
  vIn = aAt / (4096.0 * 7.0);
  vAcross = side * drawn;
  vAlong = aAlong;
  vClear = aSize.y / 8.0;
  vHalf = half_;
  vDrawn = drawn;
  gl_Position = uView * vec4(p, 1.0);
}
"""

    const val ROAD_F = """${TOP}${LIGHT}
in vec3 vPos;
in vec2 vIn;
in float vAcross;
in float vAlong;
in float vClear;
flat in float vHalf;
flat in float vDrawn;
flat in int vStyle;
flat in int vFlags;
uniform vec4 uTile;
uniform float uCasing;
uniform sampler2D uUrban;
out vec4 o;

// A painted line [half_] metres wide each way around zero, fading out when it's thinner than a pixel.
float line(float d, float half_, float px) {
  return clamp((half_ - abs(d)) / px + 0.5, 0.0, 1.0) * clamp(half_ * 2.2 / px, 0.0, 1.0);
}

float dash(float at, float on, float every, float px) {
  float m = abs(fract(at / every) * every - every * 0.5);
  return clamp((on * 0.5 - m) / px + 0.5, 0.0, 1.0);
}

// Light under the street lamps; they stand every 32 m on one side. Small ways only get what the streets nearby spill.
vec3 lamps(float town) {
  if (uToSun.w < 0.01) return vec3(0.0);
  if (vStyle > 2 || vHalf <= 3.0) return vec3(1.0, 0.79, 0.56) * 0.27 * uToSun.w * smoothstep(0.25, 0.4, town);
  vec2 q = vec2(fract(vAlong / 32.0) * 32.0 - 16.0, vAcross - vHalf + 1.0);
  return vec3(1.0, 0.79, 0.56) * (exp(-dot(q, q) / 60.0) * 0.82 + 0.22) * uToSun.w * smoothstep(0.25, 0.4, town);
}

void main() {
  float away = length(vPos - uEye.xyz);
  vec2 w = vPos.xy * uPlace.z + uPlace.xy;
  float town = uTile.w > 13.5 ? texture(uUrban, vIn).r : 0.35;
  vec4 fine = texture(uNoise, w / 4.0);
  vec4 mid = texture(uNoise, w / 64.0);
  float close = 1.0 - smoothstep(10.0, 70.0, away);
  float px = max(fwidth(vAcross), 0.0001);
  float pa = max(fwidth(vAlong), 0.0001);
  float x = abs(vAcross);
  int lanes = vFlags & 7;
  bool unpaved = (vFlags & 8) != 0;
  bool bridge = (vFlags & 16) != 0;
  bool tunnel = (vFlags & 32) != 0;
  float far = clamp(vDrawn / max(vHalf, 0.1) - 1.0, 0.0, 1.5) / 1.5; // drawn wider than it is
  vec3 n = vec3(0.0, 0.0, 1.0);
  vec3 c;
  float gloss = 0.0;

  if (uCasing > 0.5) {
    if (vStyle > 2 && vStyle != 5) discard;
    vec3 path = mix(vec3(0.275, 0.262, 0.245), vec3(0.330, 0.275, 0.210), uPlace.w * 0.7) * (0.80 + 0.36 * mid.g) * (1.0 + (fine.b - 0.5) * 0.35 * close);
    // Paving stones and the kerb.
    float slabs = max(line(fract(vAlong / 0.9) - 0.5, 0.02, pa / 0.9), line(fract(vAcross / 0.9) - 0.5, 0.02, px / 0.9)) * close;
    path *= 1.0 - 0.30 * slabs;
    float kerb = line(x - vHalf - 0.12, 0.13, px);
    path = mix(path, vec3(0.40, 0.39, 0.375), kerb * 0.8);
    vec3 dust = mix(vec3(0.200, 0.172, 0.120), vec3(0.350, 0.270, 0.180), uPlace.w) * (0.75 + 0.5 * mid.r) * (1.0 + (fine.r - 0.5) * 0.5 * close);
    c = mix(dust, path, bridge ? 1.0 : smoothstep(0.25, 0.6, town));
    if (vStyle == 5) c = vec3(0.23, 0.21, 0.19) * (0.7 + 0.6 * fine.r);
    c = mix(c, vec3(0.17, 0.175, 0.18), far * 0.75);
    float edge = clamp((vDrawn - x) / px, 0.0, 1.0);
    // The edge of a country road crumbles into the grass.
    if (!bridge && vStyle != 5) edge *= mix(smoothstep(0.0, 0.9, (vDrawn - x) / 1.7 + (mid.b - 0.5) * 0.9 + (fine.g - 0.5) * 0.7), 1.0, max(smoothstep(0.3, 0.6, town), far));
    if (tunnel) edge *= 0.0;
    if (edge < 0.02) discard;
    vec3 col = lit(c, n, vPos, 1.0);
    col += c * lamps(town) * (1.0 - far);
    o = vec4(screen(haze(col, vPos)).rgb, edge);
    return;
  }

  float alpha = clamp((vDrawn - x) / px + 0.5, 0.0, 1.0);
  if (vStyle <= 2) {
    vec4 streak = texture(uNoise, vec2(vAlong / 120.0, vAcross / 9.0));
    vec4 grain = texture(uNoise, w / 1.5);
    c = mix(vec3(0.088, 0.089, 0.094), vec3(0.125, 0.118, 0.108), uPlace.w * 0.6);
    c *= (0.86 + 0.28 * streak.g) * (0.93 + 0.14 * mid.g) * (1.0 + (grain.b - 0.5) * 0.55 * close + (fine.b - 0.5) * 0.22 * close);
    // Worn by wheels, dark in between, mended here and there.
    float lane = vStyle == 0 ? vHalf * 0.5 : vHalf / max(float(vStyle == 1 ? 1 : lanes), 1.0) * (vStyle == 1 ? 0.5 : 1.0);
    float middle = abs(mod(vAcross + vHalf, lane * 2.0) - lane);
    float near = 1.0 - smoothstep(25.0, 140.0, away);
    c *= 1.0 + (0.10 * (1.0 - smoothstep(0.05, 0.45, abs(middle - 0.75))) - 0.10 * (1.0 - smoothstep(0.0, 0.4, middle))) * near;
    float piece = floor(vAlong / 14.0);
    float mend = hash(vec2(piece, floor(vHalf * 7.0)));
    if (mend < 0.30) {
      vec2 at = vec2(fract(vAlong / 14.0) * 14.0 - 7.0, vAcross - (mend / 0.30 - 0.5) * vHalf * 1.2);
      vec2 size = vec2(0.8 + 3.4 * fract(mend * 71.0), 0.35 + 0.5 * fract(mend * 37.0));
      vec2 e = abs(at) - size;
      float inside = 1.0 - smoothstep(0.0, 0.03 + px, max(e.x, e.y));
      float seam = 1.0 - smoothstep(0.01, 0.03 + px, abs(max(e.x, e.y)));
      c *= 1.0 - (0.16 * inside + 0.14 * seam * clamp(0.05 / px, 0.0, 1.0)) * near;
    }
    c = mix(c, mix(vec3(0.13, 0.125, 0.115), vec3(0.27, 0.21, 0.14), uPlace.w), smoothstep(vHalf - 0.8, vHalf, x + (mid.b - 0.5) * 0.5) * 0.55);
    gloss = 0.05;
    float free = smoothstep(9.5, 11.0, vClear);
    float paint = 0.0;
    float worn = 0.72 + 0.35 * (fine.b - 0.3);
    if (vStyle == 1) {
      paint = line(vAcross, 0.065, px) * dash(vAlong, 3.0, 9.0, pa) * free;
      if (vHalf > 3.9) paint = max(paint, line(x - vHalf + 0.38, 0.06, px) * free);
    } else if (vStyle == 2) {
      paint = line(x - vHalf + 0.38, 0.06, px) * free;
      for (int i = 1; i < lanes; i++) {
        float at = -vHalf + 2.0 * vHalf * float(i) / float(lanes);
        paint = max(paint, line(vAcross - at, 0.06, px) * dash(vAlong, 3.0, 9.0, pa) * free);
      }
    }
    // Zebra crossings and stop lines at the junctions of towns.
    if (vStyle > 0 && town > 0.45 && !bridge) {
      float zebra = step(5.2, vClear) * step(vClear, 8.2) * line(mod(vAcross + 0.5, 1.0) - 0.5, 0.25, px) * step(x, vHalf - 0.3);
      paint = max(paint, zebra * clamp(1.0 - pa * 0.35, 0.0, 1.0));
    }
    c = mix(c, vec3(0.52, 0.52, 0.50), clamp(paint, 0.0, 1.0) * clamp(worn, 0.0, 1.0) * (1.0 - far));
    // From high above: lighter, so the net of roads can be read.
    vec3 map = vHalf > 4.0 ? vec3(0.66, 0.50, 0.22) : vHalf > 3.3 ? vec3(0.60, 0.56, 0.46) : vec3(0.46, 0.46, 0.45);
    c = mix(c, map, max(far, uMisc.x) * 0.85);
  } else if (vStyle == 4 || vStyle == 3) { // dirt
    c = mix(vec3(0.225, 0.175, 0.115), vec3(0.375, 0.275, 0.175), uPlace.w) * (0.75 + 0.5 * mid.g) * (1.0 + (fine.r - 0.5) * 0.9 * close);
    if (vStyle == 4) c = mix(c, vec3(0.15, 0.19, 0.075), (1.0 - smoothstep(0.1, 0.35, x)) * 0.6 * (1.0 - far));
    float soft = max(vDrawn * 0.35, px);
    alpha = smoothstep(0.0, soft, vDrawn - x + (fine.g - 0.5) * 0.5 * close);
  } else if (vStyle == 5) { // rails
    float sleepers = line(fract(vAlong / 0.65) * 0.65 - 0.32, 0.12, pa) * step(x, 1.25);
    c = vec3(0.21, 0.195, 0.18) * (0.6 + 0.8 * fine.r);
    c = mix(c, vec3(0.17, 0.13, 0.10), sleepers * 0.8);
    float rail = line(x - 0.72, 0.045, px);
    c = mix(c, vec3(0.42, 0.41, 0.40), rail);
    gloss = rail * 0.8;
    c = mix(c, vec3(0.20, 0.20, 0.21), far);
  } else if (vStyle == 6) {
    c = vec3(0.215, 0.085, 0.058) * (0.80 + 0.4 * mid.r) * (1.0 + (fine.b - 0.5) * 0.3 * close);
  } else if (vStyle == 8) { // runway
    c = vec3(0.115) * (0.85 + 0.3 * mid.r);
    float paint = line(vAcross, 0.45, px) * dash(vAlong, 30.0, 50.0, pa);
    paint = max(paint, line(x - vHalf + 1.0, 0.45, px));
    c = mix(c, vec3(0.7), paint);
  } else if (vStyle == 10) { // streams
    vec3 d = normalize(vPos - uEye.xyz);
    float f = 0.05 + 0.9 * pow(1.0 - clamp(-d.z, 0.0, 1.0), 5.0);
    c = uSkyUp.rgb * vec3(0.05, 0.13, 0.17);
    c = mix(c, sky(vec3(d.xy, -d.z)), f);
    alpha = smoothstep(0.0, max(vDrawn * 0.3, px), vDrawn - x);
    o = vec4(screen(haze(c, vPos)).rgb, alpha);
    return;
  } else if (vStyle == 11) { // ferries
    float on = dash(vAlong, 40.0, 90.0, pa);
    o = vec4(screen(haze(uSkyUp.rgb * 0.8, vPos)).rgb, alpha * on * 0.5);
    return;
  } else { // paving, steps
    c = vec3(0.290, 0.265, 0.235) * (0.80 + 0.4 * mid.g);
    float every = vStyle == 9 ? 0.4 : 0.6;
    c *= 1.0 - 0.35 * line(fract(vAlong / every) - 0.5, vStyle == 9 ? 0.12 : 0.03, pa / every) * close;
  }
  if (tunnel) alpha *= 0.30;
  vec3 col = lit(c, n, vPos, 1.0);
  vec3 r = reflect(normalize(vPos - uEye.xyz), n);
  col += sky(r) * gloss * pow(1.0 - clamp(r.z, 0.0, 1.0), 4.0) * 3.0;
  col += c * lamps(town) * (1.0 - far);
  o = vec4(screen(haze(col, vPos)).rgb, alpha);
}
"""

    // ---------------------------------------------------------------- houses

    const val HOUSE_V = """${TOP}
layout(location = 0) in vec2 aAt;
layout(location = 1) in vec2 aTall;   // height here, height of the house (dm)
layout(location = 2) in vec4 aNormal; // w: seed
layout(location = 3) in vec2 aWall;   // along the wall, its length (dm)
layout(location = 4) in vec4 aColor;
uniform vec4 uTile;
uniform mat4 uTo;
uniform float uGrow;
out vec3 vPos;
flat out vec3 vNormal;
flat out float vSeed;
flat out float vHigh;
flat out float vLong;
flat out vec4 vColor;
out vec2 vWall;
void main() {
  vec3 p = vec3(uTile.x + aAt.x * uTile.z, uTile.y - aAt.y * uTile.z, aTall.x * 0.1 * uGrow);
  vPos = p;
  vNormal = vec3(aNormal.x, -aNormal.y, aNormal.z) / 127.0;
  vSeed = fract(aNormal.w / 256.0 + 1.0);
  vHigh = aTall.y * 0.1;
  vLong = aWall.y * 0.1;
  vWall = vec2(aWall.x * 0.1, aTall.x * 0.1);
  vColor = aColor / 255.0;
  gl_Position = uTo * vec4(p, 1.0);
}
"""

    const val HOUSE_F = """${TOP}${LIGHT}${SEE_THROUGH}
in vec3 vPos;
flat in vec3 vNormal;
flat in float vSeed;
flat in float vHigh;
flat in float vLong;
flat in vec4 vColor;
in vec2 vWall;
out vec4 o;

vec3 facade(float s) {
  float k = floor(s * 9.0);
  // Stone and plaster; where it's dry and warm, painted in all colours.
  vec3 a = k < 1.0 ? vec3(0.50, 0.44, 0.35) : k < 2.0 ? vec3(0.56, 0.52, 0.46) : k < 3.0 ? vec3(0.42, 0.37, 0.31) : k < 4.0 ? vec3(0.49, 0.36, 0.25)
    : k < 5.0 ? vec3(0.60, 0.58, 0.54) : k < 6.0 ? vec3(0.33, 0.185, 0.135) : k < 7.0 ? vec3(0.44, 0.44, 0.43) : k < 8.0 ? vec3(0.54, 0.45, 0.31) : vec3(0.40, 0.42, 0.44);
  vec3 b = k < 1.0 ? vec3(0.60, 0.43, 0.30) : k < 2.0 ? vec3(0.66, 0.60, 0.48) : k < 3.0 ? vec3(0.62, 0.50, 0.26) : k < 4.0 ? vec3(0.56, 0.32, 0.24)
    : k < 5.0 ? vec3(0.66, 0.64, 0.60) : k < 6.0 ? vec3(0.36, 0.46, 0.50) : k < 7.0 ? vec3(0.50, 0.47, 0.42) : k < 8.0 ? vec3(0.44, 0.50, 0.36) : vec3(0.60, 0.40, 0.38);
  return mix(a, b, step(0.25, uPlace.w));
}

void main() {
  vec3 n = normalize(vNormal);
  if (dot(n, uEye.xyz - vPos) < 0.0) discard; // walls seen from inside
  seeThrough(vPos);
  float away = length(vPos - uEye.xyz);
  float other = fract(vSeed * 57.31);
  vec3 wall = vColor.a > 0.5 ? min(pow(vColor.rgb, vec3(2.2)), vec3(0.62)) : facade(vSeed) * (0.85 + 0.3 * other);
  vec4 grain = texture(uNoise, (abs(n.z) > 0.5 ? vPos.xy : vec2(vWall.x, vWall.y)) / 9.0);
  vec3 c;
  vec3 glow = vec3(0.0);
  float open = 1.0;
  if (n.z > 0.95) { // flat roof
    c = mix(vec3(0.235, 0.230, 0.225), vec3(0.330, 0.285, 0.240), other) * (0.72 + 0.56 * grain.r);
    c = mix(c, vec3(0.42, 0.41, 0.39), step(0.72, fract(vSeed * 13.7)) * 0.6);
  } else if (n.z > 0.05) { // tiles
    c = other < 0.65 ? vec3(0.270, 0.100, 0.058) : other < 0.85 ? vec3(0.110, 0.108, 0.112) : vec3(0.190, 0.122, 0.085);
    float rows = fract(vPos.z * 4.0);
    c *= (0.75 + 0.50 * grain.r) * (1.0 - 0.25 * smoothstep(0.75, 1.0, rows) * (1.0 - smoothstep(20.0, 70.0, away)));
  } else {
    c = wall * (0.80 + 0.40 * grain.r) * (1.0 - 0.18 * smoothstep(0.55, 0.9, texture(uNoise, vec2(vWall.x / 6.0, vWall.y / 40.0)).g)); // rain has run down
    float z = vWall.y;
    // Darker towards the ground, where less sky is seen.
    open = 0.50 + 0.50 * smoothstep(0.0, 8.0, z);
    c *= 0.72 + 0.28 * smoothstep(0.0, 1.2, z);
    float columns = floor(vLong / 2.9);
    if (columns >= 1.0 && vHigh > 2.5) {
      float floors = max(floor((vHigh + 0.4) / 3.1), 1.0);
      vec2 g = vec2(vWall.x / vLong * columns, z / vHigh * floors);
      vec2 cell = floor(g);
      vec2 q = fract(g);
      float style = fract(vSeed * 91.7);
      bool shop = cell.y < 0.5 && floors > 1.5 && other > 0.30;
      bool band = !shop && style > 0.80 && floors > 3.5; // offices: one long window
      vec2 half_ = shop ? vec2(0.44, 0.34) : band ? vec2(0.485, 0.26) : vec2(0.18 + 0.13 * fract(vSeed * 31.7), 0.26 + 0.09 * other);
      vec2 mid_ = shop ? vec2(0.5, 0.38) : vec2(0.5, 0.53);
      vec2 d = abs(q - mid_) - half_;
      vec2 f = max(fwidth(g), vec2(0.0001));
      float blur = clamp(1.4 - max(f.x, f.y) * 2.2, 0.0, 1.0); // too small to see: an even grey
      float pane = clamp(-d.x / f.x + 0.5, 0.0, 1.0) * clamp(-d.y / f.y + 0.5, 0.0, 1.0);
      float frame = clamp(-(d.x - 0.03) / f.x + 0.5, 0.0, 1.0) * clamp(-(d.y - 0.028) / f.y + 0.5, 0.0, 1.0);
      // The bar in the middle of the window.
      float bar = band || shop ? 0.0 : 1.0 - smoothstep(0.012, 0.016 + f.x, abs(q.x - 0.5));
      float share = half_.x * half_.y * 4.0;
      frame = mix(share, frame, blur);
      pane = mix(share, pane * (1.0 - bar), blur);
      c = mix(c, style < 0.5 ? wall * 1.25 + 0.05 : wall * 0.55, frame * 0.75);
      float h = hash(cell + vSeed * 311.0 + floor(vNormal.xy * 9.0));
      vec3 v = normalize(vPos - uEye.xyz);
      vec3 r = reflect(v, n);
      float fres = 0.10 + 0.60 * pow(1.0 - clamp(dot(-v, n), 0.0, 1.0), 3.0);
      // Dark inside; the upper edge lies in the shadow of the wall.
      vec3 inside = (vec3(0.022, 0.027, 0.034) + (h > 0.55 ? vec3(0.10, 0.09, 0.075) : vec3(0.0))) * (1.0 - 0.6 * smoothstep(0.0, 0.10, d.y + 0.10) * step(mid_.y, q.y));
      c = mix(c, inside, pane);
      glow += sky(vec3(r.xy, abs(r.z) * 0.7 + 0.05)) * fres * pane * (0.30 + 0.70 * (1.0 - uToSun.w));
      float on = step(1.0 - (shop ? 0.75 : 0.34), fract(h * 7.3)) * uToSun.w;
      vec3 lamp = mix(vec3(1.0, 0.62, 0.28), vec3(0.85, 0.88, 0.80), step(0.8, fract(h * 13.7)));
      glow += lamp * pane * mix(0.34 * uToSun.w, on, blur) * (0.5 + 0.7 * fract(h * 3.1)) * 0.9;
      if (shop) { // the board over the shop
        float board = clamp(-(abs(q.y - 0.84) - 0.10) / f.y + 0.5, 0.0, 1.0);
        float b = fract(h * 5.7 + floor(cell.x * 0.5) * 0.37);
        vec3 ink = b < 0.2 ? vec3(0.42, 0.05, 0.04) : b < 0.4 ? vec3(0.05, 0.16, 0.36) : b < 0.55 ? vec3(0.05, 0.24, 0.12) : b < 0.7 ? vec3(0.50, 0.34, 0.05) : vec3(0.36, 0.35, 0.33);
        c = mix(c, ink, board * 0.85 * blur);
        glow += ink * board * uToSun.w * 0.8 * blur;
      } else if (style < 0.35 && floors > 2.5) { // balconies
        float rail = clamp(-(abs(q.y - 0.20) - 0.13) / f.y + 0.5, 0.0, 1.0) * clamp(-(abs(q.x - 0.5) - 0.40) / f.x + 0.5, 0.0, 1.0);
        float bars = 0.55 + 0.45 * step(0.5, fract(vWall.x * 7.0));
        c = mix(c, vec3(0.045, 0.045, 0.05), rail * mix(0.7, bars, blur * (1.0 - smoothstep(20.0, 45.0, away))) * 0.75);
      }
      // A line between the floors.
      c *= 1.0 - 0.16 * (1.0 - smoothstep(0.0, f.y * 1.5 + 0.03, q.y)) * blur;
    }
    // The edge of the roof.
    float top = vHigh - z;
    c = mix(c, wall * 1.12, (1.0 - smoothstep(0.28, 0.34, top)) * 0.7);
    c *= 1.0 - 0.35 * smoothstep(0.30, 0.36, top) * (1.0 - smoothstep(0.36, 0.75, top));
    // Street light on the lower walls at night.
    glow += c * vec3(1.0, 0.66, 0.34) * uToSun.w * 0.30 * (1.0 - smoothstep(1.0, 9.0, z));
  }
  vec3 col = lit(c, n, vPos, open) + glow;
  o = screen(haze(col, vPos));
}
"""

    /** Where a wall meets the ground less light arrives: every wall is laid down as a dark strip in front of the house. */
    const val EDGE_V = """${TOP}
layout(location = 0) in vec2 aAt;
layout(location = 1) in vec2 aTall;
layout(location = 2) in vec4 aNormal;
uniform vec4 uTile;
uniform float uGrow;
out float vDark;
void main() {
  bool foot = aTall.x < 0.5;
  bool head = abs(aTall.x - aTall.y) < 0.6;
  vec2 p = vec2(uTile.x + aAt.x * uTile.z, uTile.y - aAt.y * uTile.z);
  float reach = 0.8 + min(aTall.y * 0.1, 12.0) * 0.20;
  if (head) p += vec2(aNormal.x, -aNormal.y) / 127.0 * reach;
  vDark = foot ? 0.62 * uGrow : 0.0;
  gl_Position = abs(aNormal.z) > 8.0 || !(foot || head) ? vec4(2.0, 2.0, 2.0, 1.0) : uView * vec4(p, 0.0, 1.0);
}
"""

    const val EDGE_F = """#version 300 es
precision mediump float;
in float vDark;
out vec4 o;
void main() {
  o = vec4(0.0, 0.0, 0.0, vDark * vDark);
}
"""

    // ---------------------------------------------------------------- trees

    const val TREE_V = """${TOP}
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec4 aColor; // w: finish
layout(location = 3) in vec2 iAt;
layout(location = 4) in vec4 iLook;  // kind, size, turn, tint
uniform vec4 uTile;
uniform mat4 uTo;
uniform float uSize;  // metres a tree of middle size is tall
uniform vec4 uReach;  // the simple ones begin at x..y and are gone at z; w: 1 for the detailed ones, which end there
out vec3 vPos;
out vec3 vNormal;
out vec4 vColor;
flat out float vTint;
flat out float vFade;
void main() {
  vec3 root = vec3(uTile.x + iAt.x * uTile.z, uTile.y - iAt.y * uTile.z, 0.0);
  float a = iLook.z / 255.0 * 6.2832;
  float s = sin(a);
  float c = cos(a);
  float size = uSize * iLook.y / 175.0;
  float away = length(root - uEye.xyz);
  vFade = smoothstep(uReach.x, uReach.y, away);
  if (uReach.w > 0.5) vFade = 1.0 - vFade;
  // Far away they shrink into the ground, so none pops up.
  size *= 1.0 - smoothstep(uReach.z * 0.72, uReach.z, away);
  vec3 p = aPos * size;
  p.xy = mat2(c, s, -s, c) * p.xy;
  vec3 n = vec3(mat2(c, s, -s, c) * aNormal.xy, aNormal.z);
  // Wind in the crown.
  float sway = aPos.z * aPos.z * size * 0.012;
  p.xy += sway * vec2(sin(uSkyUp.w * 1.3 + root.x * 0.13 + aPos.y * 4.0), cos(uSkyUp.w * 1.1 + root.y * 0.11 + aPos.x * 4.0));
  vPos = root + p;
  vNormal = n / 127.0;
  vColor = vec4(aColor.rgb / 255.0, aColor.a);
  vTint = iLook.w / 255.0;
  gl_Position = vFade <= 0.0 ? vec4(2.0, 2.0, 2.0, 1.0) : uTo * vec4(vPos, 1.0);
}
"""

    const val TREE_F = """${TOP}${LIGHT}${SEE_THROUGH}
in vec3 vPos;
in vec3 vNormal;
in vec4 vColor;
flat in float vTint;
flat in float vFade;
uniform sampler2D uLeaves;
out vec4 o;
void main() {
  float dither = fract(52.9829189 * fract(dot(floor(gl_FragCoord.xy), vec2(0.06711056, 0.00583715))));
  if (vFade < 0.99 && uMisc.w < 0.5 && vFade < dither) discard;
  seeThrough(vPos);
  vec3 n = normalize(vNormal);
  if (vColor.a < 9.5) {
    if (dot(n, uEye.xyz - vPos) < 0.0) n = -n;
    o = screen(haze(lit(pow(max(vColor.rgb, 0.0), vec3(2.2)) * 1.3, n, vPos, 0.7), vPos));
    return;
  }
  vec4 leaf = texture(uLeaves, vColor.rg);
  float edge = clamp((leaf.a - 0.42) / max(fwidth(leaf.a), 0.02) + 0.5, 0.0, 1.0);
  if (edge < (uMisc.w > 0.5 ? 0.08 : 0.5)) discard;
  if (uMisc.w > 0.5) edge *= clamp(vFade * 1.25 + (dither - 0.5) * 0.25 * step(vFade, 0.99), 0.0, 1.0);
  vec3 green = mix(vec3(0.074, 0.124, 0.030), vec3(0.150, 0.160, 0.040), vTint * vTint);
  green = mix(green, vec3(0.045, 0.092, 0.036), step(0.75, fract(vTint * 5.3)) * 0.7);
  green = mix(green, vec3(0.165, 0.140, 0.060), uPlace.w * 0.35);
  vec3 c = green * (0.40 + 1.20 * leaf.g);
  float open = vColor.b;
  float s = dot(n, uToSun.xyz);
  // Leaves let some light through from behind.
  vec3 v = normalize(vPos - uEye.xyz);
  float through = pow(max(dot(v, uToSun.xyz), 0.0), 3.0) * 1.1;
  float direct = (max(s * 0.7 + 0.3, 0.0) + through) * mix(0.45, 1.0, open);
  direct *= mix(1.0, shade(vPos + uToSun.xyz * 1.2, n), 0.75);
  vec3 col = c * (uSun.rgb * direct * 0.85 + mix(uSkyDown.rgb, uSkyUp.rgb, n.z * 0.5 + 0.5) * (0.35 + 0.65 * open) + beam(vPos, n));
  o = vec4(screen(haze(col, vPos)).rgb, edge);
}
"""

    /** Shadows of trees: only where there are leaves. */
    const val TREE_SHADOW_F = """${TOP}
in vec4 vColor;
uniform sampler2D uLeaves;
void main() {
  if (vColor.a > 9.5 && texture(uLeaves, vColor.rg).a < 0.42) discard;
}
"""

    const val SHADOW_F = "#version 300 es\nprecision mediump float;\nvoid main() {}\n"

    // ---------------------------------------------------------------- bikes, lamps, flags

    const val MODEL_V = """${TOP}
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec4 aNormal; // w: part
layout(location = 2) in vec4 aColor;  // w: finish
uniform mat4 uTo;
uniform mat4 uParts[7];
out vec3 vPos;
out vec3 vNormal;
out vec3 vOwn; // where it is on the model
flat out int vFinish;
out vec3 vColor;
void main() {
  mat4 m = uParts[int(aNormal.w + 0.5)];
  vec4 p = m * vec4(aPos, 1.0);
  vPos = p.xyz;
  vNormal = mat3(m) * aNormal.xyz;
  vOwn = aPos;
  vColor = pow(aColor.rgb / 255.0, vec3(2.2));
  vFinish = int(aColor.a + 0.5);
  gl_Position = uTo * p;
}
"""

    const val MODEL_F = """${TOP}${LIGHT}
in vec3 vPos;
in vec3 vNormal;
in vec3 vOwn;
flat in int vFinish;
in vec3 vColor;
uniform vec3 uPaint;
uniform vec4 uLights; // headlight, tail light, street lamp, how much it's lit by itself
out vec4 o;
void main() {
  vec3 n = normalize(vNormal);
  vec3 v = normalize(uEye.xyz - vPos);
  if (dot(n, v) < 0.0) n = -n;
  vec3 c = vColor;
  float metal = 0.0;
  float gloss = 0.03;  // how much is mirrored straight on
  float sharp = 24.0;
  float coat = 0.0;
  vec3 glow = vec3(0.0);
  if (vFinish == 1) { c *= uPaint; gloss = 0.045; sharp = 220.0; coat = 1.0; }
  else if (vFinish == 2) { gloss = 0.035; sharp = 50.0; coat = 0.35; }
  else if (vFinish == 3) { metal = 0.75; gloss = 0.30; sharp = 60.0; coat = 0.6; }
  else if (vFinish == 4) { metal = 0.95; gloss = 0.60; sharp = 160.0; coat = 1.0; }
  else if (vFinish == 5) { gloss = 0.08; sharp = 400.0; coat = 1.0; }
  else if (vFinish == 6) { glow = vec3(1.0, 0.96, 0.88) * (0.35 + 7.0 * uLights.x); gloss = 0.05; coat = 0.6; }
  else if (vFinish == 7) { glow = vec3(1.0, 0.045, 0.02) * (0.10 + 5.0 * uLights.y); gloss = 0.05; coat = 0.6; }
  else if (vFinish == 8) { glow = vec3(1.0, 0.72, 0.40) * uLights.z * 7.0; }
  else if (vFinish == 9) { c = mix(c * uPaint, vec3(dot(uPaint, vec3(0.33))), 0.06); }
  if (vFinish == 0 || vFinish == 9) c *= 0.85 + 0.3 * texture(uNoise, vOwn.xz * 6.0 + vOwn.y * 3.0).r;
  float s = max(dot(n, uToSun.xyz), 0.0);
  float sh = s > 0.0 ? shade(vPos, n) : 0.0;
  vec3 up = mix(uSkyDown.rgb * 1.15, uSkyUp.rgb, n.z * 0.5 + 0.5);
  float close = mix(0.55, 1.0, smoothstep(0.0, 0.7, vOwn.z)); // less light close to the ground
  vec3 col = c * (1.0 - metal * 0.75) * (uSun.rgb * s * sh + up * close);
  vec3 h = normalize(v + uToSun.xyz);
  float f = gloss + (1.0 - gloss) * pow(1.0 - clamp(dot(n, v), 0.0, 1.0), 5.0) * coat;
  vec3 r = reflect(-v, n);
  vec3 tint = mix(vec3(1.0), c * 1.4, metal);
  // The world in the paint: sky above, dark ground below a soft horizon.
  vec3 around = mix(uSkyDown.rgb * 0.35, sky(vec3(r.xy, abs(r.z))), smoothstep(-0.10, 0.12, r.z));
  col += around * f * tint * (0.35 + 0.65 * coat);
  col += uSun.rgb * pow(max(dot(n, h), 0.0), sharp) * (sharp + 8.0) * 0.030 * (gloss + 0.02) * tint * sh * (0.3 + coat);
  col += c * uToSun.w * vec3(1.0, 0.72, 0.44) * 0.16 * (0.4 + 0.6 * max(n.z, 0.0)); // street light
  col += c * uLights.w;
  col += glow;
  if (vFinish == 11) col += c * uSun.rgb * 0.25 * max(dot(-n, uToSun.xyz), 0.0);
  o = screen(haze(col, vPos));
}
"""

    /** The same shape many times over (street lamps). */
    const val LAMP_V = """${TOP}
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec4 aNormal;
layout(location = 2) in vec4 aColor;
layout(location = 3) in vec2 iAt;
layout(location = 4) in vec4 iLook;
uniform mat4 uTo;
uniform vec4 uTile;
out vec3 vPos;
out vec3 vNormal;
out vec3 vOwn;
flat out int vFinish;
out vec3 vColor;
void main() {
  vec3 root = vec3(uTile.x + iAt.x * uTile.z, uTile.y - iAt.y * uTile.z, 0.0);
  float a = -iLook.z / 256.0 * 6.2832; // measured on the map, where y points south
  mat2 t = mat2(cos(a), sin(a), -sin(a), cos(a));
  vPos = root + vec3(t * aPos.xy, aPos.z);
  vNormal = vec3(t * aNormal.xy, aNormal.z);
  vOwn = aPos;
  vColor = pow(aColor.rgb / 255.0, vec3(2.2));
  vFinish = int(aColor.a + 0.5);
  gl_Position = uTo * vec4(vPos, 1.0);
}
"""

    // ---------------------------------------------------------------- the way ridden

    const val TRAIL_V = """${TOP}
layout(location = 0) in vec2 aAt;
layout(location = 1) in vec3 aSide;
layout(location = 2) in float aSpeed;
layout(location = 3) in float aAlong;
uniform vec4 uFrom;   // where the piece starts; z: metres per unit; w: height
uniform vec3 uWidth;  // half width in metres, at least so many pixels, what speed gets the last colour
out float vAcross;
out float vAlong;
out float vSpeed;
out float vWide;
out vec3 vPos;
void main() {
  vec3 p = vec3(uFrom.xy + aAt * uFrom.z, uFrom.w);
  float px = (uView * vec4(p, 1.0)).w * uEye.w;
  float half_ = max(uWidth.x, uWidth.y * px * uMisc.y / 1100.0);
  p.xy += aSide.xy / 63.0 * half_;
  vAcross = aSide.z;
  vAlong = aAlong;
  vSpeed = min(aSpeed * 0.2 / uWidth.z, 1.0);
  vWide = half_;
  vPos = p;
  gl_Position = uView * vec4(p, 1.0);
}
"""

    val TRAIL_F = """${TOP}${LIGHT}
in float vAcross;
in float vAlong;
in float vSpeed;
in float vWide;
in vec3 vPos;
uniform vec4 uColor;   // w: how solid
uniform float uBySpeed;
uniform float uTo2;    // ends here (metres along)
out vec4 o;

${SpeedRamp.GLSL}

void main() {
  if (vAlong > uTo2) discard;
  float x = abs(vAcross);
  float px = max(fwidth(vAcross), 0.0001);
  vec3 c = mix(uColor.rgb, speedColor(vSpeed), uBySpeed);
  float edge = clamp((1.0 - x) / px, 0.0, 1.0);
  // Up close a painted line, from afar one with a dark rim, so it stands out on any ground.
  float afar = smoothstep(0.5, 2.5, vWide);
  vec3 col = mix(c * 1.05, c * 0.35, smoothstep(0.66, 0.82, x) * afar);
  float wide = vWide * 2.0;
  float period = max(7.0, wide * 7.0);
  float t = fract((vAlong - uSkyUp.w * period * 0.22 + x * wide * 0.5) / period);
  float arrow = smoothstep(0.0, 0.02, t) * (1.0 - smoothstep(0.085, 0.105, t)) * step(x, 0.62);
  col = mix(col, vec3(1.0), arrow * 0.8);
  float light = shade(vPos, vec3(0.0, 0.0, 1.0));
  col *= mix(mix(0.42, 0.75, afar), 1.0, light);
  edge *= smoothstep(1.2, 6.0, length(vPos - uEye.xyz));
  o = vec4(pow(min(col, vec3(1.0)), vec3(1.0 / 2.2)), edge * uColor.w);
}
"""

    // ---------------------------------------------------------------- signs and glows

    /** Pictures that always face the camera: names, pins, lights. */
    const val SIGN_V = """${TOP}
layout(location = 0) in vec3 aAt;
layout(location = 1) in vec4 aCorner; // offset in pixels, place in the picture
layout(location = 2) in vec4 aColor;
uniform vec2 uScreen;
out vec2 vIn;
out vec4 vColor;
void main() {
  vec4 p = uView * vec4(aAt, 1.0);
  p.xy += aCorner.xy / uScreen * 2.0 * p.w;
  vIn = aCorner.zw;
  vColor = aColor;
  gl_Position = p;
}
"""

    const val SIGN_F = """#version 300 es
precision mediump float;
in highp vec2 vIn; // with less, letters get ragged on phones that calculate with 16 bits
in vec4 vColor;
uniform sampler2D uPicture;
out vec4 o;
void main() {
  o = texture(uPicture, vIn) * vColor;
}
"""

    /** Soft light around lamps. Size in metres. */
    const val GLOW_V = """${TOP}
layout(location = 0) in vec4 aAt;    // w: size in metres
layout(location = 1) in vec4 aColor;
out vec4 vColor;
out vec2 vIn;
void main() {
  vec2 c = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1)) * 2.0 - 1.0;
  vec4 p = uView * vec4(aAt.xyz, 1.0);
  float size = max(aAt.w / uEye.w, p.w * 1.5); // at least a few pixels
  p.xy += c * vec2(uMisc.z, 1.0) * size * 2.0 / uMisc.y;
  p.z -= 0.0004 * p.w;
  vIn = c;
  vColor = aColor;
  gl_Position = p;
}
"""

    const val GLOW_F = """#version 300 es
precision highp float;
in vec2 vIn;
in vec4 vColor;
out vec4 o;
void main() {
  float r = length(vIn);
  float a = pow(max(1.0 - r, 0.0), 2.4) + 0.6 * pow(max(1.0 - r * 3.0, 0.0), 1.5);
  o = vec4(vColor.rgb * a * vColor.a, 0.0);
}
"""

    /** A soft disc on the ground: how exact the position is, or the shade right under a bike. */
    const val DISC_V = """${TOP}
uniform vec3 uDisc; // where
uniform vec4 uAxes; // how far it reaches one way and the other
out vec2 vIn;
void main() {
  vec2 c = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1)) * 2.0 - 1.0;
  vIn = c;
  gl_Position = uView * vec4(uDisc + vec3(c.x * uAxes.xy + c.y * uAxes.zw, 0.0), 1.0);
}
"""

    const val DISC_F = """#version 300 es
precision highp float;
in vec2 vIn;
uniform vec4 uInk;
uniform float uRing;
out vec4 o;
void main() {
  float r = length(vIn);
  float f = max(fwidth(r), 0.001);
  float inside = clamp((1.0 - r) / f, 0.0, 1.0);
  float a = uRing > 0.5 ? inside * (0.35 + 0.65 * smoothstep(1.0 - 4.0 * f, 1.0 - 2.0 * f, r)) : pow(max(1.0 - r, 0.0), 1.2);
  o = vec4(uInk.rgb, uInk.a * a);
}
"""
}
