package me.rrmm.yinduo.pond

/**
 * 鱼池着色器 —— 逐段移植 iOS PondKit/Rendering/PondShaders.swift（Metal → GLSL ES 3.0）。
 * 坐标约定：世界坐标 dp，原点左上；所有离屏纹理「v = 0 = 世界顶边」。
 * 画进离屏 FBO 时 ndc.y = y/H*2-1（uFlip=0）；画到屏幕时 ndc.y = 1-y/H*2（uFlip=1）。
 * 省掉了 iOS 的「玻璃方块」水底封面（App 默认是瓷砖样式）和半折叠倒影（安卓直板机用不到）。
 */
object PondShaders {
    const val HEADER = """#version 300 es
precision highp float;
precision highp int;
"""

    /** 所有 pass 共用的 uniform 块（字段名和 iOS PondUniforms 一一对应） */
    const val UNIFORMS = """
uniform vec4 u0;        // viewW, viewH, time, refraction
uniform vec4 tint;      // rgb, caustics
uniform vec4 deep;      // rgb, causticScale
uniform vec4 skyTop;    // rgb, specular
uniform vec4 skyBottom; // rgb, edgeShadow
uniform vec4 light;     // rgb, brightness
uniform vec4 lightDir;  // xyz, breeze
uniform vec4 bedXform;  // scale.xy, offset.xy
uniform vec4 misc;      // simTexel.xy, energy, cellPt
uniform vec4 extra;     // reflection, hasSky, fastField, night
uniform vec4 coverRect;
uniform vec4 coverA;
uniform vec4 coverB;
uniform vec4 beat;
uniform vec4 capRect;
uniform vec4 capA;
uniform vec4 look;
"""

    const val COMMON = """
vec2 hash22(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * vec3(0.1031, 0.1030, 0.0973));
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.xx + p3.yz) * p3.zy);
}
float vnoise(vec2 p) {
    vec2 i = floor(p), f = fract(p);
    vec2 w = f * f * (3.0 - 2.0 * f);
    float a = hash22(i).x, b = hash22(i + vec2(1, 0)).x;
    float c = hash22(i + vec2(0, 1)).x, d = hash22(i + vec2(1, 1)).x;
    return mix(mix(a, b, w.x), mix(c, d, w.x), w.y) - 0.5;
}
float breezeH(vec2 p, float t, float amp) {
    amp *= 4.0;
    vec2 q = p * 0.018;
    float h = vnoise(q + vec2(t * 0.11, t * 0.05)) * 1.0
            + vnoise(q * 1.9 + vec2(-t * 0.16, t * 0.12) + 7.3) * 0.55
            + vnoise(q * 3.7 + vec2(t * 0.21, -t * 0.19) + 3.1) * 0.25
            + vnoise(q * 7.1 + vec2(-t * 0.33, -t * 0.27) + 9.7) * 0.10;
    return amp * h;
}
float voroEdge(vec2 x, float t) {
    vec2 n = floor(x), f = fract(x);
    float f1 = 8.0, f2 = 8.0;
    for (int j = -1; j <= 1; j++) {
        for (int i = -1; i <= 1; i++) {
            vec2 gq = vec2(float(i), float(j));
            vec2 o = hash22(n + gq);
            o = 0.5 + 0.42 * sin(t * (0.6 + o.yx * 0.5) + 6.2831 * o);
            float d = length(gq + o - f);
            if (d < f1) { f2 = f1; f1 = d; } else if (d < f2) { f2 = d; }
        }
    }
    return f2 - f1;
}
float causticField(vec2 p, float t) {
    vec2 w = p + 0.22 * vec2(sin(p.y * 1.7 + t * 0.9), sin(p.x * 1.9 - t * 0.8));
    float a = voroEdge(w, t);
    float b = voroEdge(w * 1.61 + vec2(3.1, 7.7), t * 1.3 + 2.0);
    float la = pow(clamp(1.0 - a / 0.17, 0.0, 1.0), 2.4);
    float lb = pow(clamp(1.0 - b / 0.21, 0.0, 1.0), 2.4);
    return la * 0.75 + lb * 0.45 + la * lb * 0.9;
}
float coverSD(vec2 q, vec2 b, float r) {
    vec2 d = abs(q) - b + r;
    return length(max(d, 0.0)) + min(max(d.x, d.y), 0.0) - r;
}
"""

    // ---------------------------------------------------------------- 全屏三角形
    const val FULLSCREEN_VS = HEADER + """
uniform float uFlip;
out vec2 vUv;
void main() {
    vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
    gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
    vUv = uFlip > 0.5 ? vec2(p.x, 1.0 - p.y) : p;
}
"""

    // ---------------------------------------------------------------- 波动模拟（高度场，ping-pong）
    const val WAVE_FS = HEADER + """
uniform sampler2D src;
uniform int dropCount;
uniform vec4 drops[32];   // pos.xy(格), radius(格), strength
uniform float damping;
out vec4 o;
void main() {
    ivec2 sz = textureSize(src, 0);
    ivec2 g = ivec2(gl_FragCoord.xy);
    ivec2 mx = sz - 1;
    vec2 c = texelFetch(src, g, 0).xy;
    float l = texelFetch(src, clamp(g + ivec2(-1, 0), ivec2(0), mx), 0).x;
    float r = texelFetch(src, clamp(g + ivec2( 1, 0), ivec2(0), mx), 0).x;
    float u = texelFetch(src, clamp(g + ivec2(0, -1), ivec2(0), mx), 0).x;
    float d = texelFetch(src, clamp(g + ivec2(0,  1), ivec2(0), mx), 0).x;
    float avg = (l + r + u + d) * 0.25;
    float vel = (c.y + (avg - c.x) * 2.0) * damping;
    float hgt = c.x + vel;
    for (int i = 0; i < 32; i++) {
        if (i >= dropCount) break;
        float dd = distance(vec2(g), drops[i].xy);
        if (dd < drops[i].z) hgt += drops[i].w * (cos(dd / drops[i].z * 3.14159265) * 0.5 + 0.5);
    }
    vec2 e = min(vec2(g), vec2(mx) - vec2(g));
    float edge = clamp(min(e.x, e.y) / 5.0, 0.0, 1.0);
    float k = mix(0.93, 1.0, edge);
    o = vec4(hgt * k * 0.9996, vel * k, 0.0, 1.0);
}
"""

    // ---------------------------------------------------------------- 水面场：坡度 + 曲率（每个模拟格一次）
    const val FIELD_FS = HEADER + UNIFORMS + COMMON + """
uniform sampler2D hm;
in vec2 vUv;
out vec4 o;
float surfH(vec2 uv) {
    vec2 p = uv * u0.xy;
    return texture(hm, uv).x + breezeH(p, u0.z, lightDir.w * (1.0 + misc.z * 2.5));
}
void main() {
    vec2 uv = vUv;
    float e = max(1.5, misc.w);
    vec2 du = vec2(e / u0.x, 0.0), dv = vec2(0.0, e / u0.y);
    float hx = surfH(uv + du) - surfH(uv - du);
    float hy = surfH(uv + dv) - surfH(uv - dv);
    vec2 g = vec2(hx, hy) / (2.0 * e);
    float h0 = texture(hm, uv).x;
    float lap = (texture(hm, uv + du).x + texture(hm, uv - du).x + texture(hm, uv + dv).x + texture(hm, uv - dv).x - 4.0 * h0) / (e * e);
    o = vec4(g, lap, 0.0);
}
"""

    // ---------------------------------------------------------------- 焦散（半分辨率）
    const val CAUSTIC_FS = HEADER + UNIFORMS + COMMON + """
uniform sampler2D field;
in vec2 vUv;
out vec4 o;
void main() {
    vec2 p = vUv * u0.xy;
    vec3 f = texture(field, vUv).xyz;
    float cs = causticField(p / deep.w + f.xy * 9.0, beat.y);
    float focus = clamp(-f.z * 14.0, -0.55, 1.8);
    o = vec4(cs, focus, 0.0, 1.0);
}
"""

    // ---------------------------------------------------------------- 池底（省电版：焦散取半分辨率图）+ 水底封面瓷砖 + 水底歌名
    const val BED_FS = HEADER + UNIFORMS + COMMON + """
uniform sampler2D bed;
uniform sampler2D caus;
uniform sampler2D field;
uniform sampler2D cover;
uniform sampler2D caption;
in vec2 vUv;
out vec4 o;

vec3 bedAt(vec2 uv) {
    vec2 buv = uv * bedXform.xy + bedXform.zw;   // 纹理 wrap = MIRRORED_REPEAT（同 iOS bedSampler）
    return texture(bed, buv).rgb;
}

vec4 bedCover(vec3 c, vec2 p, vec2 g, vec2 gLow) {
    float a = coverA.x;
    if (a <= 0.001) return vec4(c, 0.0);
    vec2 hb = coverRect.zw;
    vec2 rel = p - coverRect.xy;
    float lift = coverA.w;
    float reach = 18.0 + lift * 40.0;
    if (any(greaterThan(abs(rel), hb + reach))) return vec4(c, 0.0);
    float r = min(coverA.y, min(hb.x, hb.y));
    float sw = 5.0 + lift * 26.0;
    float sd = coverSD(rel - coverB.xy, hb, r);
    float sh = (1.0 - smoothstep(-sw * 0.6, sw, sd)) * (0.50 - 0.28 * lift) * a;
    c *= 1.0 - sh;
    float d0 = coverSD(rel, hb, r);
    float inner = (1.0 - smoothstep(-16.0, -2.0, d0)) * (1.0 - lift);
    float k = coverB.w;
    vec2 ge = mix(g, gLow * 0.6 + g * k * 0.5, inner);
    vec2 q = rel - ge * u0.w * (1.0 + lift * 1.5);
    float d = coverSD(q, hb, r);
    float soft = 1.1 + lift * 7.0;
    float m = (1.0 - smoothstep(-soft, soft, d)) * a;
    if (m <= 0.0) return vec4(c, 0.0);
    vec2 tuv = q / (2.0 * min(hb.x, hb.y)) + 0.5;
    vec3 col = texture(cover, tuv, coverA.z).rgb;
    float lum = dot(col, vec3(0.299, 0.587, 0.114));
    col = mix(vec3(lum), col, 0.88);
    col = mix(vec3(0.32), col, 0.92);
    col *= mix(vec3(1.0), tint.rgb * vec3(0.90, 1.0, 0.98), 0.75);
    col = mix(col, deep.rgb * 2.2, 0.06);
    col *= 1.0 - 0.30 * smoothstep(-16.0, 0.0, d);
    col += coverB.z;
    return vec4(mix(c, col, m), m * inner * 0.72);
}

vec4 bedCaption(vec3 c, vec2 p, vec2 g, float amt, vec3 addc) {
    float a = capA.x;
    if (a <= 0.001) return vec4(c, 0.0);
    vec2 hb = capRect.zw;
    vec2 rel = p - capRect.xy;
    if (any(greaterThan(abs(rel), hb + 10.0))) return vec4(c, 0.0);
    vec2 q = rel - g * u0.w * capA.y;
    vec2 span = 2.0 * hb;
    float sh = texture(caption, (q - vec2(2.0, 3.0)) / span + 0.5, 2.5).a;
    c *= 1.0 - 0.32 * sh * a;
    vec2 tuv = q / span + 0.5;
    if (any(lessThan(tuv, vec2(0.0))) || any(greaterThan(tuv, vec2(1.0)))) return vec4(c, 0.0);
    vec4 t = texture(caption, tuv);
    float kk = mix(1.0, amt, capA.z);
    vec3 col = t.rgb * kk + addc * capA.z * t.a;
    return vec4(c * (1.0 - t.a * a) + col * a, t.a * a);
}

void main() {
    vec2 uv = vUv;
    vec3 c = bedAt(uv);
    vec2 g = vec2(0.0);
    float gm = 0.0;
    if (coverA.x > 0.001) {
        g = texture(field, uv).xy;
        vec2 cc0 = coverRect.xy / u0.xy, hh = coverRect.zw * 0.6 / u0.xy;
        vec2 gLow = (texture(field, cc0).xy + texture(field, cc0 + hh).xy + texture(field, cc0 - hh).xy
                   + texture(field, cc0 + vec2(hh.x, -hh.y)).xy + texture(field, cc0 + vec2(-hh.x, hh.y)).xy) * 0.2;
        vec4 bc = bedCover(c, uv * u0.xy, g, gLow);
        c = bc.rgb; gm = bc.a;
    } else if (capA.x > 0.001) {
        g = texture(field, uv).xy;
    }
    vec2 kc = texture(caus, uv).xy;
    float cs = kc.x, focus = kc.y;
    float ca = tint.w * (1.0 + beat.x * 0.6) * (1.0 - 0.7 * gm);
    float amt = 0.80 + ca * (cs * 0.95 + focus * 0.55);
    amt = mix(amt, amt + 0.14, gm);
    amt -= max(amt - 1.25, 0.0) * (1.0 - look.x) * 0.8;
    c *= amt;
    vec3 addc = light.rgb * ca * (cs * 0.05 + max(focus, 0.0) * 0.05);
    c += addc;
    vec4 cc = capA.x > 0.001 ? bedCaption(c, uv * u0.xy, g, amt, addc) : vec4(c, 0.0);
    o = vec4(cc.rgb * light.rgb * light.w, max(cc.a * 0.45, gm * mix(1.1, 0.4, coverB.w)));
}
"""

    // ---------------------------------------------------------------- 鱼（精灵蒙皮到程序化脊柱上）
    const val FISH_VS = HEADER + UNIFORMS + """
#define SPINE_N 14
#define FISH_SEG 40
uniform float uFlip;
uniform float uShadow;
uniform vec4 fa;   // length, width, headSign, alpha
uniform vec4 fb;   // depth, gulp, shadowDX, shadowDY
uniform vec4 fc;   // bank, rest, seed, 0
uniform vec2 spine[SPINE_N];
out vec2 vUv; out vec2 vWorld; out float vAlpha; out float vDepth; out float vEdge;
out vec2 vTx; out vec2 vTy; out vec2 vOutw; out float vBank; out float vSv; out float vRowA; out float vRowB;

vec2 catmull(vec2 p0, vec2 p1, vec2 p2, vec2 p3, float t) {
    float t2 = t * t, t3 = t2 * t;
    return 0.5 * ((2.0 * p1) + (-p0 + p2) * t + (2.0 * p0 - 5.0 * p1 + 4.0 * p2 - p3) * t2 + (-p0 + 3.0 * p1 - 3.0 * p2 + p3) * t3);
}
vec2 spineAt(float s) {
    if (s < 0.0) { vec2 d = spine[0] - spine[1]; return spine[0] + d * (-s * float(SPINE_N - 1)); }
    if (s > 1.0) { vec2 d = spine[SPINE_N - 1] - spine[SPINE_N - 2]; return spine[SPINE_N - 1] + d * ((s - 1.0) * float(SPINE_N - 1)); }
    float x = s * float(SPINE_N - 1);
    int i = min(int(floor(x)), SPINE_N - 2);
    float t = x - float(i);
    vec2 p0 = spine[max(i - 1, 0)], p1 = spine[i], p2 = spine[i + 1], p3 = spine[min(i + 2, SPINE_N - 1)];
    if (i == 0) p0 = p1 * 2.0 - p2;
    if (i + 2 > SPINE_N - 1) p3 = p2 * 2.0 - p1;
    return catmull(p0, p1, p2, p3, t);
}
void main() {
    bool shadow = uShadow > 0.5;
    float seg = float(gl_VertexID / 2);
    float side = float(gl_VertexID % 2);
    float s = seg / float(FISH_SEG);
    float sp = s * 1.04 - 0.02;
    vec2 c = spineAt(sp);
    vec2 c2 = spineAt(sp + 0.02), c1 = spineAt(sp - 0.02);
    vec2 tn = normalize(c1 - c2 + vec2(1e-5, 0.0));
    vec2 nrm = vec2(-tn.y, tn.x);
    float w = fa.y;
    float bodyK = 1.0 - smoothstep(0.55, 0.85, s);
    float bank = fc.x * bodyK;
    float sideSign = side - 0.5;
    float hw = w * (1.0 - 0.16 * abs(bank));
    float t = u0.z + fc.z;
    float rest = fc.y;
    float gill = exp(-pow((s - 0.14) / 0.035, 2.0)) * (sin(t * 3.4) * 0.5 + 0.5);
    hw *= 1.0 + rest * gill * 0.03;
    vec2 world = c + nrm * (sideSign * 2.0 * hw * 0.5 + bank * w * 0.06) * (shadow ? 1.08 : 1.0);
    if (shadow) world += fb.zw;
    float ny = world.y / u0.y * 2.0;
    gl_Position = vec4(world.x / u0.x * 2.0 - 1.0, uFlip > 0.5 ? 1.0 - ny : ny - 1.0, 0.0, 1.0);
    float uu = fa.z > 0.0 ? 1.0 - s : s;
    vUv = vec2(uu, side);
    vWorld = world;
    vAlpha = fa.w;
    vDepth = fb.x;
    vEdge = side;
    vTx = tn * (fa.z > 0.0 ? 1.0 : -1.0);
    vTy = nrm;
    float tailw = smoothstep(0.72, 0.95, s);
    vOutw = nrm * (side - 0.5) * 2.0 * (1.0 - tailw) - tn * tailw;
    vBank = bank;
    vSv = s;
    float row = rest * 0.018;
    vRowA = sin(t * 4.6) * row;
    vRowB = sin(t * 4.6 + 2.6) * row;
}
"""

    const val FISH_FS = HEADER + UNIFORMS + COMMON + """
uniform sampler2D tex;
uniform sampler2D caus;
uniform sampler2D mat;
in vec2 vUv; in vec2 vWorld; in float vAlpha; in float vDepth; in float vEdge;
in vec2 vTx; in vec2 vTy; in vec2 vOutw; in float vBank; in float vSv; in float vRowA; in float vRowB;
out vec4 o;
void main() {
    float d = vDepth;
    vec2 uv = vUv;
    if (look.y > 0.5 && (vRowA != 0.0 || vRowB != 0.0)) {
        float pect = exp(-pow((vSv - 0.31) / 0.08, 2.0));
        float fin0 = texture(mat, uv).z;
        float du = (uv.y < 0.5 ? vRowA : vRowB) * pect * smoothstep(0.15, 0.6, fin0);
        uv.x += du;
    }
    vec4 s = texture(tex, uv, d * 0.7);
    vec3 c = s.rgb;
    float cs = texture(caus, vWorld / u0.xy).x;
    float causK = tint.w * (1.0 + beat.x * 0.6) * cs;
    c *= 0.88 + causK * (0.45 - d * 0.30);
    float a = s.a * vAlpha * (1.0 - d * 0.10);
    if (look.y > 0.5) {
        vec4 m = texture(mat, uv, d * 0.7);
        vec2 nt = m.xy * 2.0 - 1.0;
        float fin = m.z;
        float body = 1.0 - fin;
        vec2 nw = nt.x * vTx + nt.y * vTy;
        vec3 N = normalize(vec3(nw, sqrt(clamp(1.0 - dot(nt, nt), 0.0, 1.0))));
        vec3 ax = normalize(vec3(vTx, 0.0));
        float cb = cos(vBank), sb = sin(vBank);
        N = N * cb + cross(ax, N) * sb + ax * dot(ax, N) * (1.0 - cb);
        vec3 L = normalize(lightDir.xyz);
        vec3 V = normalize(vec3(0.0, 0.45, 1.0));
        float ndl = dot(N, L);
        c *= mix(1.0, 0.50 + 0.68 * clamp(ndl * 1.25, 0.0, 1.0), body);
        vec3 H = normalize(L + V);
        float nh = clamp(dot(N, H), 0.0, 1.0);
        float wet = pow(nh, 24.0) * 0.55 + pow(nh, 160.0) * 1.70;
        wet *= body * (1.0 - d * 0.55) * (0.65 + 0.7 * clamp(causK, 0.0, 1.0)) * mix(1.0, look.x, 0.3);
        c += light.rgb * wet;
        vec2 ow = vOutw;
        float back = clamp(dot(ow * inversesqrt(max(dot(ow, ow), 1e-4)), -normalize(L.xy + 1e-4)), 0.0, 1.0);
        vec3 waterc = tint.rgb * 0.55 + deep.rgb * 0.45;
        c = mix(c, c * 0.92 + waterc * 0.12, fin * 0.25);
        c += light.rgb * fin * (0.03 + 0.12 * back) * (0.55 + causK * 1.1) * (1.0 - d * 0.5);
        a *= 1.0 - fin * 0.15;
    } else {
        float ridge = 1.0 - abs(vEdge - 0.5) * 2.0;
        c *= 0.86 + 0.22 * ridge;
    }
    vec3 water = c * tint.rgb * 0.7 + deep.rgb * 0.3;
    c = mix(c, water, clamp(0.05 + d * 0.55, 0.0, 1.0));
    o = vec4(c * a * light.w, a);
}
"""

    const val FISH_SHADOW_FS = HEADER + """
uniform sampler2D tex;
in vec2 vUv; in vec2 vWorld; in float vAlpha; in float vDepth; in float vEdge;
in vec2 vTx; in vec2 vTy; in vec2 vOutw; in float vBank; in float vSv; in float vRowA; in float vRowB;
out vec4 o;
void main() {
    float a = texture(tex, vUv, 2.0 + (1.0 - vDepth) * 2.5).a * vAlpha * (0.38 - vDepth * 0.12);
    o = vec4(0.0, 0.0, 0.0, a);
}
"""

    // ---------------------------------------------------------------- 粒子：水珠 / 气泡 / 泡沫圈（每粒 6 顶点，属性：角 q、a、b）
    const val PARTICLE_VS = HEADER + UNIFORMS + """
uniform float uFlip;
layout(location = 1) in vec4 aA;  // x y radius kind（每实例）
layout(location = 2) in vec4 aB;  // age/life, z, seed, 0（每实例）
out vec2 vQ; out float vKind; out float vT; out float vSeed; out float vZ; out float vR;
void main() {
    vec2 aQ = vec2(float(gl_VertexID & 1) * 2.0 - 1.0, float((gl_VertexID >> 1) & 1) * 2.0 - 1.0);
    float kind = aA.w;
    float t = aB.x;
    float r = aA.z;
    vec2 c = aA.xy;
    float ext;
    if (kind < 0.5) { r *= 1.0 + aB.y / 260.0; c.y -= aB.y * 0.35; ext = r * 2.6; }
    else if (kind < 1.5) { ext = r * 1.6; }
    else { float e = 1.0 - pow(1.0 - clamp(t, 0.0, 1.0), 2.6); r = r * (0.35 + 0.95 * e); ext = r * 1.5 + 6.0; }
    vec2 w = c + aQ * ext;
    float ny = w.y / u0.y * 2.0;
    gl_Position = vec4(w.x / u0.x * 2.0 - 1.0, uFlip > 0.5 ? 1.0 - ny : ny - 1.0, 0.0, 1.0);
    vQ = aQ * ext; vKind = kind; vT = t; vSeed = aB.z; vZ = aB.y; vR = r;
}
"""

    const val PARTICLE_FS = HEADER + UNIFORMS + COMMON + """
uniform sampler2D sky;
in vec2 vQ; in float vKind; in float vT; in float vSeed; in float vZ; in float vR;
out vec4 o;
void main() {
    float d = length(vQ);
    float r = vR;
    if (vKind < 0.5) {
        float k = d / r;
        if (k > 1.25) discard;
        float body = 1.0 - smoothstep(0.85, 1.05, k);
        float rim = smoothstep(0.55, 1.0, k) * body;
        vec2 sv = vec2(0.5) + vQ / r * 0.18;
        vec3 skyc = extra.y > 0.5 ? texture(sky, sv).rgb : skyTop.rgb;
        vec3 c = mix(skyc * 1.05, skyc * 0.35, rim);
        vec2 hq = vQ / r - vec2(-0.35, -0.38);
        float spec = exp(-dot(hq, hq) * 28.0);
        c += light.rgb * spec * 1.6;
        float a = body * 0.92 * clamp(vZ / 6.0 + 0.4, 0.0, 1.0);
        o = vec4(c * a, a);
    } else if (vKind < 1.5) {
        float k = d / r;
        float ring = exp(-pow((k - 0.85) / 0.16, 2.0));
        float inner = (1.0 - smoothstep(0.75, 0.95, k)) * 0.10;
        vec2 hq = vQ / r - vec2(-0.3, -0.35);
        float spec = exp(-dot(hq, hq) * 40.0);
        float fade = (1.0 - smoothstep(0.7, 1.0, vT)) * smoothstep(0.0, 0.08, vT);
        float a = (ring * 0.55 + inner + spec * 0.9) * fade;
        vec3 c = mix(skyTop.rgb, vec3(1.0), 0.6);
        o = vec4(c * a, a);
    } else {
        float th = mix(5.5, 1.4, vT);
        float ring = exp(-pow((d - r) / th, 2.0));
        float ang = atan(vQ.y, vQ.x);
        float br = vnoise(vec2(ang * 6.0 + vSeed * 30.0, d * 0.25)) + 0.5;
        float br2 = vnoise(vec2(ang * 17.0 - vSeed * 11.0, d * 0.6 + 3.0)) + 0.5;
        float foam = ring * smoothstep(0.25, 0.75, br * 0.7 + br2 * 0.5);
        float core = exp(-d * d / (r * r * 0.15 + 1.0)) * (1.0 - smoothstep(0.0, 0.35, vT));
        float a = (foam * 0.75 + core * 0.55) * pow(1.0 - vT, 1.4);
        vec3 c = mix(light.rgb, vec3(1.0), 0.5);
        o = vec4(c * a, a);
    }
}
"""

    // ---------------------------------------------------------------- 字
    const val GLYPH_VS = HEADER + UNIFORMS + """
uniform float uFlip;
uniform vec4 ga;   // x y w h
uniform vec4 gb;   // rot alpha blur depth
out vec2 vUv;
void main() {
    vec2 q = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
    vec2 local = (q - 0.5) * ga.zw;
    float c = cos(gb.x), s = sin(gb.x);
    vec2 w = ga.xy + vec2(local.x * c - local.y * s, local.x * s + local.y * c);
    float ny = w.y / u0.y * 2.0;
    gl_Position = vec4(w.x / u0.x * 2.0 - 1.0, uFlip > 0.5 ? 1.0 - ny : ny - 1.0, 0.0, 1.0);
    vUv = q;
}
"""

    const val GLYPH_FS = HEADER + UNIFORMS + """
uniform sampler2D tex;
uniform vec4 gb;
uniform vec4 gcolor;
in vec2 vUv;
out vec4 o;
void main() {
    float a = texture(tex, vUv, gb.z).a * gb.y * gcolor.a;
    vec3 c = mix(gcolor.rgb, gcolor.rgb * tint.rgb * 0.7 + deep.rgb * 0.3, gb.w);
    o = vec4(c * a, a);
}
"""

    // ---------------------------------------------------------------- 水面合成：折射 + 色散 + 天空倒影 + 高光
    const val SURFACE_FS = HEADER + UNIFORMS + COMMON + """
uniform sampler2D under;
uniform sampler2D sky;
uniform sampler2D field;
// 安卓独有：iOS 的 Liquid Glass（胶囊 / 面板 / 月亮按钮 / 滚筒）在这里画——玻璃要模糊的是活的鱼池，
// Compose 层拿不到 GLSurfaceView 的像素。每块：rect = x,y,w,h(dp)；p = 圆角, 种类(0 regular / 1 clear / 2 挖孔), 不透明度, 0
uniform vec4 glassRect[8];
uniform vec4 glassP[8];
uniform int glassN;
in vec2 vUv;
out vec4 o;
float sdRR(vec2 p, vec4 r, float rad) {
    vec2 c = r.xy + r.zw * 0.5;
    vec2 q = abs(p - c) - r.zw * 0.5 + rad;
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - rad;
}
vec3 glassSample(vec2 q, float br) {
    vec3 acc = vec3(0.0);
    for (int k = 0; k < 24; k++) {
        float fk = float(k);
        float r = br * sqrt((fk + 0.5) / 24.0);
        float a = fk * 2.39996;
        acc += textureLod(under, clamp((q + vec2(cos(a), sin(a)) * r) / u0.xy, 0.0, 1.0), br > 5.0 ? 3.7 : 1.0).rgb;
    }
    return acc / 24.0 * tint.rgb;
}
vec3 applyGlass(vec3 c, vec2 p) {
    for (int i = 0; i < 8; i++) {
        if (i >= glassN) break;
        vec4 R = glassRect[i]; vec4 P = glassP[i];
        if (P.y > 1.5) continue;
        float rad = min(P.x, min(R.z, R.w) * 0.5);
        float sd = sdRR(p, R, rad);
        if (sd > 1.0) continue;
        float m = clamp(0.5 - sd, 0.0, 1.0);
        if (i + 1 < glassN && glassP[i + 1].y > 1.5) {
            vec4 H = glassRect[i + 1];
            float sh = sdRR(p, H, min(glassP[i + 1].x, min(H.z, H.w) * 0.5));
            m *= clamp(0.5 + sh, 0.0, 1.0);
        }
        if (m <= 0.0) continue;
        float d = -sd;
        vec2 e = vec2(0.6, 0.0);
        vec2 nrm = vec2(sdRR(p + e.xy, R, rad) - sdRR(p - e.xy, R, rad), sdRR(p + e.yx, R, rad) - sdRR(p - e.yx, R, rad));
        nrm = nrm / max(length(nrm), 1e-4);
        bool clearG = P.y > 0.5;
        float lens = 1.0 - smoothstep(0.0, clearG ? 8.0 : 18.0, d);
        vec2 q = p - nrm * lens * lens * (clearG ? 4.0 : 12.0);
        vec3 g = glassSample(q, clearG ? 2.5 : 20.0);
        g = mix(g, vec3(1.0), clearG ? 0.03 : 0.105);
        float rim = 1.0 - smoothstep(0.0, 1.4, d);
        float facing = 0.35 + 0.65 * abs(nrm.y);
        g += vec3(1.0) * rim * (clearG ? 0.22 : 0.30) * facing;
        g += vec3(1.0) * 0.04 * (1.0 - smoothstep(0.0, 7.0, d)) * (nrm.y < 0.0 ? 1.0 : 0.5);
        c = mix(c, g, m * P.z);
    }
    return c;
}
void main() {
    vec2 uv = vUv;
    vec2 g = texture(field, uv).xy;
    vec3 n = normalize(vec3(-g * 1.3, 1.0));
    float m = clamp(texture(under, uv).a * 1.2, 0.0, 1.0);
    vec2 off = -g * u0.w / u0.xy * (1.0 - 0.6 * m);
    float disp = 0.07 * (1.0 - m);
    vec3 c;
    c.r = texture(under, uv + off * (1.0 + disp)).r;
    c.g = texture(under, uv + off).g;
    c.b = texture(under, uv + off * (1.0 - disp)).b;
    c *= tint.rgb;

    vec2 d = min(uv, 1.0 - uv) * u0.xy;
    float edge = 1.0 - smoothstep(0.0, 90.0, min(d.x, d.y));
    float far = 1.0 - uv.y;
    c = mix(c, deep.rgb, clamp(edge * edge * skyBottom.w + far * 0.12 * skyBottom.w, 0.0, 1.0));

    vec3 V = normalize(vec3(0.0, 0.55 + far * 0.5, 1.0));
    vec3 R = reflect(-V, n);
    float fres = 0.02 + 0.98 * pow(1.0 - clamp(dot(n, V), 0.0, 1.0), 5.0);
    vec3 skyc;
    if (extra.y > 0.5) {
        vec2 suv = vec2(uv.x, 1.0 - uv.y * 0.85) + R.xy * vec2(0.35, 0.35);
        skyc = texture(sky, clamp(suv, 0.0, 1.0), 1.2).rgb;
    } else {
        skyc = mix(skyBottom.rgb, skyTop.rgb, clamp(-R.y * 1.8 + 0.30, 0.0, 1.0));
    }
    skyc = mix(skyc, skyc * vec3(1.0, 0.62, 0.28) * light.w, extra.w);
    float lum = dot(c, vec3(0.3, 0.55, 0.15));
    float refl = clamp((fres * extra.x + 0.05) * (1.25 - lum) + far * far * 0.12 * extra.x, 0.0, 1.0);
    refl *= look.x;
    refl *= 1.0 - 0.85 * m;
    c = mix(c, skyc, refl);

    vec3 L = normalize(lightDir.xyz);
    vec3 H = normalize(L + V);
    float nh = clamp(dot(n, H), 0.0, 1.0);
    c += light.rgb * (pow(nh, 1400.0) * 1.6 + pow(nh, 120.0) * 0.05) * skyTop.w * look.x;
    float slope = length(g);
    c *= 1.0 + clamp(dot(g, normalize(L.xy + 1e-4)) * 6.0, -0.12, 0.12);
    c += light.rgb * smoothstep(0.08, 0.35, slope) * 0.05 * mix(1.0, look.x, 0.5);
    c *= mix(vec3(1.0), vec3(1.0, 0.75, 0.30), extra.w);
    c = applyGlass(c, uv * u0.xy);
    o = vec4(c, 1.0);
}
"""
}
