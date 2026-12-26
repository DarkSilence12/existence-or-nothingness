#version 150
// EON domain ground seal (1.20.62 r5): dark ink floor + smooth concentric rune rings +
// octagram boundary gold band (domain edge) + thin spokes + tip sparks.
// No custom uniforms. vUv = planar coordinate in units of R, range [-1.16, 1.16]; vCol = (time hi, time lo, open, inside)
// 1.20.64: vCol.b = act-1 radial reveal progress 0..1 (0.035R seed ring at the foot -> 1.22R full seal with outer band);
//          a bright golden wave-front ring rides the reveal radius; the seal lights up from inside out behind it.
in vec2 vUv;
in vec4 vCol;
out vec4 fragColor;

float hash21(vec2 p) {
    p = fract(p * vec2(127.1, 311.7));
    p += dot(p, p + 34.345);
    return fract(p.x * p.y);
}

float vnoise(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    float a = hash21(i);
    float b = hash21(i + vec2(1.0, 0.0));
    float c = hash21(i + vec2(0.0, 1.0));
    float d = hash21(i + vec2(1.0, 1.0));
    return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
}

float fbm2(vec2 p) {
    return 0.62 * vnoise(p) + 0.38 * vnoise(p * 2.13 + vec2(5.7, 9.1));
}

// one straight star edge in polar form: from (theta=0, r=ra) to (theta=D, r=rb)
float starEdge(float ra, float rb, float t) {
    const float D = 0.39269908;
    float denom = rb * sin(D - t) + ra * sin(t);
    return clamp(ra * rb * sin(D) / max(denom, 1.0e-4), 0.0, 1.25);
}

// octagram: 4 long tips 0.985R / 4 mid tips 0.78R / 8 valleys 0.46R
float starR(float th) {
    const float Q = 1.57079633;
    const float VA = 0.39269908;
    float m = th - Q * floor(th / Q);
    float f = min(m, Q - m);
    if (f <= VA) {
        return starEdge(0.985, 0.46, f);
    }
    return starEdge(0.46, 0.78, f - VA);
}

float ringLine(float r, float r0, float w) {
    return 1.0 - smoothstep(0.0, w, abs(r - r0));
}

// dash pattern along angle (n dashes, duty 0..1)
float dashes(float th, float n, float duty, float phase) {
    float f = fract(th / 6.2831853 * n + phase);
    return smoothstep(0.0, 0.06, f) * (1.0 - smoothstep(duty - 0.06, duty, f));
}

void main() {
    vec2 q = vUv;
    float r = length(q);
    // 1.20.63：外缘不再用硬 discard —— 1.075→1.155 用 smoothstep 做抗锯齿淡出（圆盘边缘平滑），
    // r>1.16 兜底丢弃（quad 是方的，四角不能漏）。
    float disc = 1.0 - smoothstep(1.075, 1.155, r);
    if (r > 1.16) {
        discard;
    }
    float th = atan(q.y, q.x);
    float t = (vCol.r + vCol.g / 255.0) * 16.0;
    float P = clamp(vCol.b, 0.0, 1.0);
    // r18: 域外（vCol.a < 0.5）把内部符阵压暗：只留八芒金边 + 很淡的底纹；
    // 1.20.63：域外从 0.13 提到 0.45 —— 高空俯视/远望时也要看得清完整八芒轮廓 + 内部符阵/同心环（用户反馈②⑥）。
    float ins = step(0.5, vCol.a);
    float innerK = mix(0.45, 1.0, ins);
    // 1.20.68：抗锯齿线宽下限 0.0009 → 0.00035 —— 天空法阵放大到 R=320 后，近天顶每像素约 0.00036R，
    // 旧下限会把线条强行撑粗到 0.0009R（≈0.29 格）显得粗糊；地面法阵（R=64）的 fwidth 远大于下限，观感不变。
    float aa = max(fwidth(r), 0.00035);
    float rs = starR(th);

    // 1.20.68：统一黑金 / 暗琥珀色系 —— 法阵金从「亮金黄白」压到「暖暗琥珀 / 古金」，去掉金白高光（与墨色穹顶 / 天幕 / 地板融合）。
    vec3 gold = vec3(0.88, 0.60, 0.25);
    vec3 goldHot = vec3(0.95, 0.70, 0.38);

    // ---- 1.20.64 开域 · 幕 1：脚底起阵（径向铺开 + 波前光环）----
    // rr = 已铺开半径（R 单位）：0.035R 的脚底小符环/亮点 → 1.22R（覆盖 1.16R 外圈金带）；
    // 只画 r < rr（vis 平滑边）；rr 处一道亮金波前光环向外推进；波前扫过之后符阵由内向外点亮（lit）。
    // 关域倒放时 P 1→0：外圈金带与八芒星由外向内回缩到脚底小符环，再熄灭。
    float rr = mix(0.035, 1.22, P);
    float done = smoothstep(0.985, 1.0, P);
    float fw = max(fwidth(rr), 0.006);
    float vis = 1.0 - smoothstep(rr - 0.020, rr + 0.012, r);
    if (vis <= 0.001) {
        discard;
    }
    float front = exp(-pow((r - rr) / (0.024 + fw), 2.0)) * (1.0 - done);
    float wake = exp(-max(rr - r, 0.0) * 11.0) * step(r, rr) * (1.0 - done);
    float lit = mix(1.0 - smoothstep(rr - 0.36, rr - 0.03, r), 1.0, done);

    float on = vis;
    float breath = 0.80 + 0.20 * sin(t * 0.85 - r * 2.6);

    // ---- ink floor: dark center -> faint amber near the rim, with slow cloud ----
    float cl = fbm2(vec2(q.x * 2.4 + t * 0.010, q.y * 2.4 - t * 0.013));
    vec3 floorC = mix(vec3(0.022, 0.016, 0.017), vec3(0.072, 0.043, 0.022), smoothstep(0.10, 1.02, r));
    floorC *= 0.70 + 0.60 * cl;

    // ---- boundary gold band along the octagram silhouette ----
    float d = r - rs;
    float line = 1.0 - smoothstep(aa * 1.3, aa * 6.5, abs(d));
    // r12: r5 此处写成 exp(-max(d,0)*24)*0.30 —— d<0（域内）时 max=0 → 整片地板常亮 0.30*gold 并带 48 周期放射纹（俯视太阳发散亮斑根因）
    // 改为：域内侧 exp(d*24) 由边界向内衰减；域外侧 exp(-d*34)*0.09
    float bandGlow = exp(min(d, 0.0) * 24.0) * 0.30 + exp(-max(d, 0.0) * 34.0) * 0.09;
    float halo = exp(-abs(d) * 7.0) * 0.085;
    float pack = 0.82 + 0.18 * pow(0.5 + 0.5 * sin(th * 48.0 - t * 1.6), 2.0);
    float boundaryI = (line * 1.45 + bandGlow + halo) * pack * breath;

    // ---- smooth concentric rune rings (per-pixel arcs) ----
    float rotA = t * 0.045;
    float rotB = -t * 0.032;
    float ringI = 0.0;
    // r13: 内圈符阵（俯视时 r<0.19 原来一片空黑）
    ringI += ringLine(r, 0.075, aa * 4.6) * 0.60;
    ringI += ringLine(r, 0.132, aa * 4.2) * 0.48 * (0.45 + 0.55 * dashes(th - rotA, 24.0, 0.55, 0.15));
    ringI += ringLine(r, 0.190, aa * 4.2) * 0.85;
    ringI += ringLine(r, 0.285, aa * 4.0) * 0.72 * (0.45 + 0.55 * dashes(th - rotA, 56.0, 0.55, 0.0));
    ringI += ringLine(r, 0.395, aa * 3.7) * 0.78;
    ringI += ringLine(r, 0.520, aa * 3.6) * 0.52 * (0.45 + 0.55 * dashes(th + rotB, 44.0, 0.52, 0.3));
    ringI += ringLine(r, 0.650, aa * 3.4) * 0.46;
    ringI += ringLine(r, 0.775, aa * 3.2) * 0.34 * (0.45 + 0.55 * dashes(th - rotA, 36.0, 0.60, 0.6));
    float tickBand0 = smoothstep(0.132, 0.146, r) * (1.0 - smoothstep(0.176, 0.190, r));
    float ticks0 = pow(abs(cos(th * 24.0 + rotA * 6.0)), 90.0) * tickBand0 * 0.40;
    // short rune ticks in the band between 0.30 and 0.39
    float tickBand = smoothstep(0.300, 0.318, r) * (1.0 - smoothstep(0.378, 0.395, r));
    float ticks = pow(abs(cos(th * 28.0 + rotA * 10.0)), 90.0) * tickBand * 0.42;
    // short rune ticks between 0.54 and 0.64
    float tickBand2 = smoothstep(0.540, 0.556, r) * (1.0 - smoothstep(0.628, 0.646, r));
    float ticks2 = pow(abs(cos(th * 20.0 - rotB * 8.0)), 80.0) * tickBand2 * 0.30;
    ringI = (ringI + ticks0 + ticks + ticks2) * smoothstep(0.02, 0.05, r) * (1.0 - smoothstep(0.90, 1.00, r));
    ringI *= 0.72 + 0.28 * sin(t * 1.25 - r * 6.5);

    // ---- 8 thin spokes toward the tips ----
    float spoke = pow(abs(cos(th * 4.0)), 420.0) * smoothstep(0.06, 0.28, r) * (1.0 - smoothstep(0.80, 1.00, r));
    // soft glow at the 8 tips
    float tip = pow(abs(cos(th * 4.0)), 420.0) * smoothstep(0.70, 0.95, r) * (1.0 - smoothstep(0.98, 1.06, r));
    // r11: 中心光点缩小收窄（r10 的 0.55/520 在俯视时糊成一片金色放射亮斑）
    float center = exp(-r * r * 3400.0) * 0.16 + exp(-r * r * 9000.0) * 0.20;
    // r13: 内圈 8 短辐 + 中心环
    float spokeIn = pow(abs(cos(th * 4.0)), 260.0) * smoothstep(0.010, 0.045, r) * (1.0 - smoothstep(0.165, 0.205, r));

    // 1.20.64: 旧的「沿角度扫描揭示」换成径向波前（lit：波前扫过之后由内向外点亮；完成时恒 1，与 1.20.63 终态一致）
    float reveal = lit;

    // 1.20.68：整体亮度压一档（0.85），金白高光（goldHot）再压到 0.55 → 只见古金线条，不再有亮黄白爆点；
    // 线条对比仍在（boundaryI / ringI 的相对层次不变），符阵可读性保留。
    float glowAll = (boundaryI * reveal
            + (ringI * 0.90 + spoke * 0.30 + spokeIn * 0.20 + center * 0.8) * innerK * reveal
            + tip * 0.55 * reveal) * on * 0.85;
    // 域外：边界金带外侧再加一道向外溢的柔光，让「穹顶立在地面上」的接触线更亮更厚
    glowAll += (1.0 - ins) * exp(-abs(d) * 5.0) * 0.10 * breath * on * reveal;
    vec3 glowc = gold * glowAll
            + goldHot * (line * 0.55 * pack * reveal + (ringI * 0.16 * innerK + tip * 0.30) * reveal) * on * 0.55;

    // slow sweep trail inside the floor
    float trail = pow(0.5 + 0.5 * sin(th * 8.0 - t * 2.0 - r * 14.0), 14.0) * smoothstep(0.10, 0.80, r) * 0.022;
    glowc += gold * trail * on * reveal;

    // 1.20.64 波前亮环（金白，带角向明暗流动）+ 内侧残辉：清晰可见向外推进的"浪头"
    // 1.20.68：波前高光从「金白」改成暖暗琥珀（0.90,0.66,0.34），与整体黑金/暗琥珀统一。
    glowc += (vec3(0.90, 0.66, 0.34) * front * (1.05 + 0.30 * sin(th * 6.0 + t * 2.2)) + gold * wake * 0.45) * disc;

    float dn = hash21(gl_FragCoord.xy + fract(t) * 17.0) - 0.5;
    glowc += dn * 0.006;

    float aFloor = clamp(on * 0.975 * disc, 0.0, 1.0);
    vec3 rgb = floorC * (on * disc) + max(glowc, 0.0) * disc;
    fragColor = vec4(clamp(rgb, 0.0, 1.0), aFloor);
}