#version 150
// EON domain dome (1.20.62 r11): deep-ink -> dark-amber layered canopy, ink filaments,
// vertical rune columns, crack veins, aurora curtains, fresnel rim, zenith spokes.
//   vUv  = (azimuth 0..1, elevation 0..1)   elevation 0 = horizon, 1 = zenith
//   vCol = (time hi, time lo, open byte, inside flag: 1 = inside, 0 = outside)
// Opaque pass (alpha = 1). Fade scales rgb.
// r11: thinner frosted filament strands / slender soft rune gates (not barcode blocks) /
//      warm-gold aurora (no pale grey wash) / outside = deep ink shell, fine gold lattice.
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

float fbm3(vec2 p) {
    float v = 0.0;
    float a = 0.55;
    for (int i = 0; i < 3; i++) {
        v += a * vnoise(p);
        p = p * 2.07 + vec2(13.7, 7.3);
        a *= 0.5;
    }
    return v;
}

float ridge(float n, float c, float w) {
    return 1.0 - smoothstep(0.0, w, abs(n - c));
}

void main() {
    float u = vUv.x;
    float vv = clamp(vUv.y, 0.0, 1.0);
    float elev = vv * 1.5707963;
    float ang = u * 6.2831853;
    float t = (vCol.r + vCol.g / 255.0) * 16.0;
    float openF = clamp(vCol.b, 0.0, 1.0);
    // 1.20.64 开域 · 幕 2：穹顶自天顶（elev = π/2）向下垂落到地平线（elev = 0）——
    //   eMin = π/2·(1−openF)：openF=0 天顶未落（整壳不画），openF=1 落地闭合（全壳都画）；
    //   下边界是带角向起伏 + 流动的亮金「幕沿 / 流苏」；只画 elev > eCut 的区域。
    //   关域倒放时 openF 1→0：幕沿从地平线反向上升、穹顶自下而上收回天顶。
    const float HALFPI = 1.5707963;
    float doneD = smoothstep(0.985, 1.0, openF);
    float sweepOn = smoothstep(0.0, 0.004, openF);
    float eMin = HALFPI * (1.0 - openF);
    float hemJag = (0.030 * sin(ang * 11.0 + t * 1.6) + 0.016 * sin(ang * 27.0 - t * 2.4)) * (1.0 - doneD);
    float eCut = mix(eMin + hemJag, -1.0, doneD);
    float visD = smoothstep(eCut - 0.050, eCut + 0.030, elev) * sweepOn;
    float hem = exp(-pow((elev - eCut) / 0.032, 2.0)) * (1.0 - doneD) * sweepOn;
    float hemFlow = 0.55 + 0.45 * sin(ang * 40.0 + t * 3.2 + sin(ang * 7.0 + t * 0.9) * 2.0);
    // 1.20.64: vCol.a = shell opacity byte (was a 0/255 inside mask).
    //   0..127  = outside view: aOut 0.04..0.26 per layer (drawn double-sided -> combined ~0.08..0.42 translucent)
    //   128..255 = inside view: aIn 0.10..1.0 (deep inside = 1.0 opaque, fades to 0.10 near the inner wall)
    // So from outside / near the boundary the shell is no longer an alpha=1 ink-black wall, while gold veins/crown stay readable.
    float ab = vCol.a * 255.0;
    float ins = step(127.5, ab);
    float aIn = mix(0.10, 1.0, clamp((ab - 128.0) / 127.0, 0.0, 1.0));
    float aOut = mix(0.04, 0.26, clamp(ab / 127.0, 0.0, 1.0));
    float aShell = mix(aOut, aIn, ins);

    float breath = 0.80 + 0.20 * sin(t * 0.75 + ang * 2.0 - elev * 3.2);

    // ---- ink cloud body ----
    float cloud = fbm3(vec2(u * 8.0 + t * 0.008, elev * 2.2 - t * 0.016)) * 0.66
                + fbm3(vec2(u * 21.0 - t * 0.012, elev * 5.2 + t * 0.022)) * 0.34;

    // ---- flowing ink filaments (silky thin strands) ----
    float fl = fbm3(vec2(u * 16.0 + t * 0.022, elev * 2.7 - t * 0.018));
    float filaments = ridge(fl, 0.500, 0.022) + 0.55 * ridge(fl, 0.615, 0.019);
    filaments *= filaments;

    // ---- molten-gold aurora curtains hugging the horizon ----
    float au = fbm3(vec2(u * 15.0 + t * 0.020, elev * 0.85 - t * 0.050)) * 0.66
             + fbm3(vec2(u * 37.0 - t * 0.028, elev * 1.90 + t * 0.070)) * 0.34;
    float curtain = smoothstep(0.38, 0.64, au) * (0.62 + 0.76 * cloud);
    float curtainCore = smoothstep(0.50, 0.68, au) * (0.70 + 0.50 * cloud);

    // ---- vertical rune columns (slender gold gates, soft ends, broken cells) ----
    float cbase = abs(cos(ang * 16.0 + 0.2));
    float colLine = pow(cbase, 260.0) + 0.32 * pow(cbase, 72.0);
    float colG = elev * 15.0 - t * 0.42;
    float colSeg = fract(colG);
    float colCell = hash21(vec2(floor(u * 32.0), floor(colG)));
    float colOn = step(0.42, colCell) * smoothstep(0.0, 0.20, colSeg) * (1.0 - smoothstep(0.80, 1.0, colSeg));
    float colBand = smoothstep(0.04, 0.16, elev) * (1.0 - smoothstep(0.84, 1.06, elev));
    float colRunes = colLine * colOn * colBand;

    // ---- crack veins: branching thin gold lines ----
    float rv = fbm3(vec2(u * 19.0 - t * 0.020, elev * 2.6 + t * 0.030));
    float veins = max(ridge(rv, 0.500, 0.014), 0.55 * ridge(rv, 0.585, 0.010));
    veins *= veins;

    // ---- thin gold latitude arcs ----
    float arcs = ridge(elev, 0.105, 0.024) * 0.55
               + ridge(elev, 0.225, 0.018) * 0.38
               + ridge(elev, 0.400, 0.014) * 0.22
               + ridge(elev, 0.640, 0.012) * 0.14;
    arcs *= 0.55 + 0.45 * sin(ang * 3.0 + t * 0.30);

    // ---- zenith rays / spokes ----
    float cz = abs(cos(ang * 4.0 + t * 0.03));
    float spoke = smoothstep(0.92, 1.0, cz);
    float spokeCore = smoothstep(0.982, 1.0, cz);
    float zen = smoothstep(0.42, 1.20, elev);

    // ---- fine rune lattice: dense tiny glyph cells (strokes inside random cells) ----
    vec2 gg = vec2(u * 132.0, elev * 30.0);
    vec2 gi = floor(gg);
    vec2 gf = fract(gg);
    float gh = hash21(gi + floor(t * 0.6) * 0.0);
    float cellOn = step(0.52, gh);
    float sA = smoothstep(0.11, 0.02, abs(gf.y - 0.50)) * smoothstep(0.34, 0.10, abs(gf.x - 0.5));
    float sB = smoothstep(0.11, 0.02, abs(gf.x - (0.28 + 0.44 * fract(gh * 7.31)))) * smoothstep(0.10, 0.0, gf.y - 0.22) * smoothstep(0.10, 0.0, 0.86 - gf.y);
    float glyph = cellOn * max(sA * 0.75, sB * 0.90);
    float glyphMask = smoothstep(0.03, 0.12, elev) * (1.0 - smoothstep(0.80, 1.05, elev));

    // ---- fresnel rim ----
    float rim = exp(-elev * 7.5);
    float rimHot = exp(-elev * 18.0);

    vec3 gold = vec3(1.00, 0.64, 0.20);
    vec3 goldWarm = vec3(1.00, 0.78, 0.40);
    vec3 goldHot = vec3(1.00, 0.87, 0.58);

    // ---------- ink base: layered gradient (deep ink -> dark amber) ----------
    vec3 inkLow = vec3(0.135, 0.064, 0.023);
    vec3 inkMid = vec3(0.046, 0.027, 0.019);
    vec3 inkTop = vec3(0.028, 0.022, 0.028);
    vec3 inkIn = mix(inkLow, inkMid, smoothstep(0.0, 0.30, elev));
    inkIn = mix(inkIn, inkTop, smoothstep(0.26, 1.05, elev));
    inkIn *= 0.62 + 0.76 * cloud;
    inkIn += vec3(0.050, 0.034, 0.020) * filaments * 0.28;
    vec3 inkOut = vec3(0.030, 0.021, 0.016) * (0.50 + 0.80 * cloud);
    inkOut += vec3(0.034, 0.024, 0.014) * filaments * 0.22;
    inkOut *= mix(1.0, 0.72, smoothstep(0.2, 1.2, elev));

    float lowS = exp(-elev * 2.3);
    float lowH = exp(-elev * 9.0);

    vec3 glowIn = vec3(0.0);
    glowIn += gold * curtain * (0.045 + 0.20 * lowS) * breath;
    glowIn += goldWarm * curtainCore * (0.020 + 0.075 * lowS) * breath;
    glowIn += gold * veins * (0.210 + 0.34 * lowS) * breath;
    glowIn += gold * arcs * (0.26 + 0.22 * lowS) * breath;
    glowIn += gold * colRunes * (0.34 + 0.24 * (1.0 - abs(elev - 0.5)));
    glowIn += gold * filaments * 0.050 * (0.35 + 0.65 * lowS) * breath;
    glowIn += gold * glyph * glyphMask * 0.16 * breath;
    glowIn += gold * rim * 0.16 * breath + goldHot * rimHot * 0.10 * breath;
    glowIn += gold * spoke * zen * 0.36 * breath;
    glowIn += goldHot * spokeCore * zen * 0.50;

    vec3 glowOut = vec3(0.0);
    // 1.20.63：域外冠冕重做 —— 外壁从原来近乎全黑提亮成「黑底金纹」：远望/白天也读得出金纹、底带、顶冠。
    glowOut += gold * curtainCore * (0.045 + 0.12 * lowS) * breath;
    glowOut += gold * veins * (0.20 + 0.16 * lowS) * breath;
    glowOut += gold * colRunes * (0.22 + 0.12 * (1.0 - abs(elev - 0.5)));
    glowOut += gold * arcs * (0.30 + 0.26 * lowS) * breath;
    glowOut += gold * filaments * 0.030;
    glowOut += gold * glyph * glyphMask * 0.36 * breath;
    glowOut += goldHot * lowH * 0.62;
    glowOut += gold * rim * 0.85 * breath + goldHot * rimHot * 0.80 * breath;
    // 顶冠：穹顶收束处一圈亮金 + 八道放射金芒（从任何角度都像一顶冠冕）
    float crown = smoothstep(0.78, 1.0, elev);
    glowOut += goldWarm * crown * (0.10 + 0.24 * breath);
    glowOut += gold * spoke * zen * 0.50 * breath;
    glowOut += goldHot * spokeCore * zen * 0.70;

    vec3 glow = mix(glowOut, glowIn, ins);
    vec3 ink = mix(inkOut, inkIn, ins);
    ink += gold * 0.020 * curtain * (0.25 + lowS) * ins;

    // 1.20.64 幕沿：垂落 / 上卷时下边界那圈明亮流动的金色流苏
    glow += goldHot * hem * (0.80 + 0.60 * hemFlow) + gold * hem * 0.45 * hemFlow;

    // 1.20.64: premultiplied ink scaled by aShell; emissive gold glow kept (slightly reduced near the wall when outside).
    // Inside deep: aShell=1 -> identical to 1.20.63 (ink*0.988 + glow, alpha 1).
    float aInk = aShell * mix(0.992, 0.988, ins);
    float glowK = mix(0.45 + 0.55 * clamp(aOut / 0.26, 0.0, 1.0), 1.0, ins);
    // 1.20.64: 幕 2 的仰角阈值裁剪（visD 取代旧的 smoothstep(0,0.06,openF) 全壳淡入）
    float fade = visD;
    vec3 rgb = clamp(ink * aInk + max(glow, 0.0) * glowK, 0.0, 1.0) * fade;
    fragColor = vec4(rgb, aShell * fade);
}