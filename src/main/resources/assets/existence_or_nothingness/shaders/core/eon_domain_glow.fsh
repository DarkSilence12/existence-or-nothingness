#version 150
// EON domain glow: additive layer. No custom uniforms.
// vUv  = per-style parameter (see below)
// vCol = (styleByte, time hi, time lo, alpha)   style: 0 = pillar/spire, 1 = halo ring, 2 = crown corona
in vec2 vUv;
in vec4 vCol;
out vec4 fragColor;

void main() {
    float style = floor(vCol.r * 8.0 + 0.5);
    float t = (vCol.g + vCol.b / 255.0) * 16.0;
    float alphaU = vCol.a;
    vec4 outC;
    if (style < 0.5) {
        // ---- 0: star-tip pillar / spire (thin vertical shaft, fades to the top) ----
        // r18: 域外是三角尖塔（uv.x 底 -1..+1、顶尖 0；几何本身已收尖），域内仍是细金柱
        float x = vUv.x;
        float y = clamp(vUv.y, 0.0, 1.0);
        float core = exp(-x * x * 34.0);
        float halo = exp(-x * x * 5.0);
        float rise = pow(1.0 - y, 2.2);
        float flick = 0.80 + 0.20 * sin(t * 2.4 + y * 10.0);
        float a = (core * 0.72 * rise + halo * 0.15 * pow(1.0 - y, 2.6)) * flick;
        vec3 c = mix(vec3(1.00, 0.58, 0.16), vec3(1.00, 0.80, 0.46), core * 0.7);
        outC = vec4(c * a, a);
    } else if (style < 1.5) {
        // ---- 1: zenith halo ring (band across x in [-1,1], y wraps around the ring) ----
        float x = vUv.x;
        float y = vUv.y;
        float band = exp(-x * x * 5.0);
        float dash = pow(0.5 + 0.5 * sin(y * 6.2831853 * 12.0 + t * 0.55), 3.0);
        float inner = exp(-(abs(x) - 0.55) * (abs(x) - 0.55) * 90.0) * 0.55;
        float flick = 0.85 + 0.15 * sin(t * 1.1 + y * 6.2831853 * 2.0);
        float a = (band * (0.26 + 0.74 * dash) + inner * (0.4 + 0.6 * dash)) * flick;
        vec3 c = mix(vec3(0.95, 0.55, 0.16), vec3(1.00, 0.86, 0.52), band);
        outC = vec4(c * a * 0.55, a);
    } else {
        // ---- 2: crown corona (r18b): 贴着穹顶轮廓的上半日冕金环 + 向天空外溢的柔光 + 8/16 道日芸 ----
        // billboard 半宽 1.9R、以穹顶底面中心为中心 → 穹顶轮廓 ≈ r = 0.55；只画 p.y > 0 的上半环（下半环＝地下）
        vec2 p = vUv;
        float r = length(p);
        float ang = atan(p.y, p.x);
        float rD = 0.55;
        float upMask = smoothstep(-0.03, 0.12, p.y);
        float rim = exp(-pow((r - rD) / 0.040, 2.0));
        float bloom = exp(-max(r - rD, 0.0) * 5.0) * 0.30;
        float inner = exp(-max(rD - r, 0.0) * 16.0) * 0.10;
        float rays8 = pow(0.5 + 0.5 * cos(ang * 8.0 + t * 0.18), 3.0);
        float rays16 = pow(0.5 + 0.5 * cos(ang * 16.0 - t * 0.30), 2.0);
        float ray = clamp(0.58 * rays8 + 0.42 * rays16, 0.0, 1.0);
        float outMask = smoothstep(rD - 0.03, rD + 0.03, r);
        float reach = exp(-max(r - rD, 0.0) * 2.8) * outMask;
        float a = rim * (0.72 + 0.28 * ray)
                + bloom * (0.32 + 0.68 * ray)
                + inner * (0.55 + 0.45 * ray)
                + reach * ray * 0.32;
        a *= smoothstep(1.0, 0.84, r) * upMask;
        vec3 c = mix(vec3(1.00, 0.50, 0.13), vec3(1.00, 0.80, 0.46), clamp(rim * 0.85 + ray * 0.30, 0.0, 1.0));
        outC = vec4(c * a, a);
    }
    outC *= alphaU;
    fragColor = outC;
}