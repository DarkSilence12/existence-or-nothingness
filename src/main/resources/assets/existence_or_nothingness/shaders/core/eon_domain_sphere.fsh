#version 150
// EON beacon (pinned) domain shell — closed sphere (1.20.68).
//   vUv  = (azimuth 0..1, latitude-mapped 0..1: 0 = south pole, 0.5 = equator, 1 = north pole)
//   vCol = (time hi, time lo, open byte, shell opacity byte)
//          shell byte 0..127  = outside look (aOut 0.04..0.26 per layer)
//          shell byte 128..255 = inside look (aIn 0.10..1.0; deep inside = 1.0, near the inner wall fades to 0.10)
// Same premultiplied-alpha contract as eon_domain_dome.fsh: rgb already scaled by the shell alpha.
// 1.20.68: sphere is a single seam-free mesh (azimuth wrap is continuous); every noise lookup is periodic in
//          azimuth (uses (cos ang, sin ang) instead of the raw 0..1 u), so there is no seam at u = 0 / 1.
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
    float ang = u * 6.2831853;
    float lat = (vv - 0.5) * 3.14159265;      // -pi/2 south pole ... +pi/2 north pole
    float alat = abs(lat);                    // 0 equator ... pi/2 poles
    float t = (vCol.r + vCol.g / 255.0) * 16.0;
    float openF = clamp(vCol.b, 0.0, 1.0);

    // 开域 · 幕 2：球壳自北极向下「织出」——openF 0→1：vCut 1 → -0.05（约 0.5 时合于赤道，1.0 时包住南极）；
    // 下边界是带角向起伏 + 流动的亮金「织沿」；关域倒放时织沿自下向上收回北极。
    float doneD = smoothstep(0.985, 1.0, openF);
    float sweepOn = smoothstep(0.0, 0.004, openF);
    float vMin = 1.0 - openF * 1.05;
    float hemJag = (0.014 * sin(ang * 11.0 + t * 1.6) + 0.007 * sin(ang * 27.0 - t * 2.4)) * (1.0 - doneD);
    float vCut = mix(vMin + hemJag, -1.0, doneD);
    float visD = smoothstep(vCut - 0.022, vCut + 0.014, vv) * sweepOn;
    float hem = exp(-pow((vv - vCut) / 0.014, 2.0)) * (1.0 - doneD) * sweepOn;
    float hemFlow = 0.55 + 0.45 * sin(ang * 40.0 + t * 3.2 + sin(ang * 7.0 + t * 0.9) * 2.0);

    // vCol.a = shell opacity byte (same encoding as dome): 0..127 outside look, 128..255 inside look
    float ab = vCol.a * 255.0;
    float ins = step(127.5, ab);
    float aIn = mix(0.10, 1.0, clamp((ab - 128.0) / 127.0, 0.0, 1.0));
    float aOut = mix(0.04, 0.26, clamp(ab / 127.0, 0.0, 1.0));
    float aShell = mix(aOut, aIn, ins);

    float breath = 0.80 + 0.20 * sin(t * 0.75 + ang * 2.0 - lat * 3.2);

    // ---- periodic azimuth frame: pc = unit circle in az; all noise lookups are periodic in ang ----
    vec2 pc = vec2(cos(ang), sin(ang));

    // ---- ink cloud body ----
    float cloud = fbm3(pc * 2.6 + vec2(alat * 1.4 - t * 0.016, lat * 0.8 + t * 0.008)) * 0.66
                + fbm3(pc * 6.8 + vec2(alat * 3.3 + t * 0.022, lat * 2.0 - t * 0.012) + 7.3) * 0.34;

    // ---- flowing ink filaments (silky thin strands) ----
    float fl = fbm3(pc * 5.2 + vec2(alat * 1.7 + t * 0.022, lat * 1.1 - t * 0.018) + 3.1);
    float filaments = ridge(fl, 0.500, 0.022) + 0.55 * ridge(fl, 0.615, 0.019);
    filaments *= filaments;

    // ---- molten-gold aurora curtains hugging the equator belt ----
    float au = fbm3(pc * 4.8 + vec2(alat * 0.85 - t * 0.050, lat * 0.6 + t * 0.020)) * 0.66
             + fbm3(pc * 11.5 + vec2(alat * 1.90 + t * 0.070, lat * 1.2 - t * 0.028) + 5.2) * 0.34;
    float curtain = smoothstep(0.38, 0.64, au) * (0.62 + 0.76 * cloud);
    float curtainCore = smoothstep(0.50, 0.68, au) * (0.70 + 0.50 * cloud);

    // ---- meridian rune columns (slender gold gates running pole to pole, broken cells) ----
    float cbase = abs(cos(ang * 16.0 + 0.2));
    float colLine = pow(cbase, 260.0) + 0.32 * pow(cbase, 72.0);
    float colG = vv * 30.0 - t * 0.42;
    float colSeg = fract(colG);
    float colCell = hash21(vec2(floor(u * 32.0), floor(colG)));
    float colOn = step(0.42, colCell) * smoothstep(0.0, 0.20, colSeg) * (1.0 - smoothstep(0.80, 1.0, colSeg));
    float colBand = smoothstep(0.05, 0.14, vv) * (1.0 - smoothstep(0.86, 0.95, vv));
    float colRunes = colLine * colOn * colBand;

    // ---- crack veins: branching thin gold lines ----
    float rv = fbm3(pc * 6.4 + vec2(alat * 2.6 + t * 0.030, lat * 2.0 - t * 0.020) + 11.3);
    float veins = max(ridge(rv, 0.500, 0.014), 0.55 * ridge(rv, 0.585, 0.010));
    veins *= veins;

    // ---- thin gold latitude arcs (mirrored north / south of the equator) ----
    float arcs = ridge(alat, 0.105, 0.024) * 0.55
               + ridge(alat, 0.225, 0.018) * 0.38
               + ridge(alat, 0.400, 0.014) * 0.22
               + ridge(alat, 0.640, 0.012) * 0.14;
    arcs *= 0.55 + 0.45 * sin(ang * 3.0 + t * 0.30);

    // ---- polar rays / spokes (both poles glow like a crown) ----
    float cz = abs(cos(ang * 4.0 + t * 0.03));
    float spoke = smoothstep(0.92, 1.0, cz);
    float spokeCore = smoothstep(0.982, 1.0, cz);
    float zen = smoothstep(0.42, 1.20, alat);

    // ---- fine rune lattice: dense tiny glyph cells (32 columns per revolution = seamless wrap) ----
    vec2 gg = vec2(u * 32.0, vv * 32.0);
    vec2 gi = floor(gg);
    vec2 gf = fract(gg);
    float gh = hash21(gi);
    float cellOn = step(0.52, gh);
    float sA = smoothstep(0.11, 0.02, abs(gf.y - 0.50)) * smoothstep(0.34, 0.10, abs(gf.x - 0.5));
    float sB = smoothstep(0.11, 0.02, abs(gf.x - (0.28 + 0.44 * fract(gh * 7.31)))) * smoothstep(0.10, 0.0, gf.y - 0.22) * smoothstep(0.10, 0.0, 0.86 - gf.y);
    float glyph = cellOn * max(sA * 0.75, sB * 0.90);
    float glyphMask = smoothstep(0.03, 0.10, vv) * (1.0 - smoothstep(0.90, 0.97, vv));

    // ---- equator fresnel belt (replaces the dome's horizon rim: a closed golden belt with no ends) ----
    float rim = exp(-alat * 7.5);
    float rimHot = exp(-alat * 18.0);

    // ---- warm antique-gold palette (unified with the 1.20.68 warm amber / dark-gold ground tuning) ----
    vec3 gold = vec3(0.90, 0.62, 0.26);
    vec3 goldWarm = vec3(0.96, 0.72, 0.38);
    vec3 goldHot = vec3(0.98, 0.80, 0.50);

    float lowS = exp(-alat * 2.3);
    float lowH = exp(-alat * 9.0);
    float colFade = 1.0 - 0.55 * (alat / 1.5707963);

    // ---------- ink base: layered gradient (dark amber belt -> deep ink -> ink violet poles) ----------
    vec3 inkLow = vec3(0.135, 0.064, 0.023);
    vec3 inkMid = vec3(0.046, 0.027, 0.019);
    vec3 inkTop = vec3(0.028, 0.022, 0.028);
    vec3 inkIn = mix(inkLow, inkMid, smoothstep(0.0, 0.30, alat));
    inkIn = mix(inkIn, inkTop, smoothstep(0.26, 1.05, alat));
    inkIn *= 0.62 + 0.76 * cloud;
    inkIn += vec3(0.050, 0.034, 0.020) * filaments * 0.28;
    // 域外黑金：墨底更黑、金线更收（第一版 q158 域外整球白得发灰 —— 改深墨 + 低金光晕，只留赤道金带 / 极点冠 / 经线符柱）
    vec3 inkOut = vec3(0.024, 0.014, 0.010) * (0.45 + 0.85 * cloud);
    inkOut += vec3(0.030, 0.017, 0.008) * lowS;
    inkOut += vec3(0.030, 0.020, 0.011) * filaments * 0.22;
    inkOut *= mix(1.0, 0.72, smoothstep(0.2, 1.2, alat));

    vec3 glowIn = vec3(0.0);
    glowIn += gold * curtain * (0.045 + 0.20 * lowS) * breath;
    glowIn += goldWarm * curtainCore * (0.020 + 0.075 * lowS) * breath;
    glowIn += gold * veins * (0.210 + 0.34 * lowS) * breath;
    glowIn += gold * arcs * (0.26 + 0.22 * lowS) * breath;
    glowIn += gold * colRunes * (0.34 + 0.24 * colFade);
    glowIn += gold * filaments * 0.050 * (0.35 + 0.65 * lowS) * breath;
    glowIn += gold * glyph * glyphMask * 0.16 * breath;
    glowIn += gold * rim * 0.16 * breath + goldHot * rimHot * 0.10 * breath;
    glowIn += gold * spoke * zen * 0.36 * breath;
    glowIn += goldHot * spokeCore * zen * 0.50;

    // 域外黑金（q158 审图后压暗）：金线只做「黑底上的暗金纹」，别把整颗球洗成白/灰黄
    vec3 glowOut = vec3(0.0);
    glowOut += gold * curtainCore * (0.020 + 0.060 * lowS) * breath;
    glowOut += gold * veins * (0.085 + 0.090 * lowS) * breath;
    glowOut += gold * colRunes * (0.060 + 0.040 * colFade);
    glowOut += gold * arcs * (0.100 + 0.110 * lowS) * breath;
    glowOut += gold * filaments * 0.012;
    glowOut += gold * glyph * glyphMask * 0.085 * breath;
    glowOut += goldHot * lowH * 0.30;                      // closed equator belt
    glowOut += gold * rim * 0.26 * breath + goldHot * rimHot * 0.34 * breath;
    float crown = smoothstep(0.78, 1.0, alat / 1.5707963);  // both poles
    glowOut += goldWarm * crown * (0.045 + 0.085 * breath);
    glowOut += gold * spoke * zen * 0.17 * breath;
    glowOut += goldHot * spokeCore * zen * 0.26;

    vec3 glow = mix(glowOut, glowIn, ins);
    vec3 ink = mix(inkOut, inkIn, ins);
    ink += gold * 0.020 * curtain * (0.25 + lowS) * ins;

    // 幕沿：织出 / 收回时那条流动的金色织沿
    glow += goldHot * hem * (0.80 + 0.60 * hemFlow) + gold * hem * 0.45 * hemFlow;

    float aInk = aShell * mix(0.992, 0.988, ins);
    float glowK = mix(0.42 + 0.40 * clamp(aOut / 0.26, 0.0, 1.0), 1.0, ins);
    float fade = visD;
    vec3 rgb = clamp(ink * aInk + max(glow, 0.0) * glowK, 0.0, 1.0) * fade;
    fragColor = vec4(rgb, aShell * fade);
}