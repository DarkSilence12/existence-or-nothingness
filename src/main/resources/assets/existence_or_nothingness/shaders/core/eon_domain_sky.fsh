#version 150
// EON domain sky (1.20.103): world-space sky dome, anchored to world directions.
//   vDir  = camera-relative world direction (interpolated on the dome, normalized below)
//   vTime = full float play time in seconds (exact, no 16s wrap; slowly drifts clouds)
//   vCol  = (unused r/g, open byte, style byte: 255 = 全维度天幕, 128 = 域外日食天幕)
//
// 1.20.65：屏幕空间「高空巨眼」已移除；全维度「眼睛」改为世界空间「天空法阵」（见 GodDomainVfx.drawSkyArray）。
// 1.20.68：删除屏幕空间对数漩涡 + 神冕巨环；域外日食天幕保持墨云 + 暗琥珀地平辉。
// 1.20.102：全维度改黑金 / 暗琥珀配色（与 eon_domain_ground.fsh 法阵同组色板），α=1 遮住原版天空。
// 1.20.103：
//   - 天幕几何由整屏 quad 改为世界空间球壳（GodDomainVfx.drawSkyDome），噪声坐标改用世界方向 vDir，
//     转视角时云纹不再锁在屏幕上，而是按真实天空方位停留；云场仅随时间自行缓慢漂移；
//   - 全维度改为「天顶深墨 → 地平线暗琥珀」平滑渐变 + 低对比流云 + 细金边 + 地平线暖辉，
//     去掉大块高对比棕色云斑，整体更干净、与法阵黑金色调一致；α 仍为 1.0。
in vec3 vDir;
in float vTime;
in vec4 vCol;
out vec4 fragColor;

float hash21(vec2 p) {
    p = fract(p * vec2(127.1, 311.7));
    p += dot(p, p + 34.345);
    return fract(p.x * p.y);
}

float hash31(vec3 p) {
    p = fract(p * 0.1031);
    p += dot(p, p.yzx + 33.33);
    return fract((p.x + p.y) * p.z);
}

float vnoise3(vec3 p) {
    vec3 i = floor(p);
    vec3 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    float n000 = hash31(i);
    float n100 = hash31(i + vec3(1.0, 0.0, 0.0));
    float n010 = hash31(i + vec3(0.0, 1.0, 0.0));
    float n110 = hash31(i + vec3(1.0, 1.0, 0.0));
    float n001 = hash31(i + vec3(0.0, 0.0, 1.0));
    float n101 = hash31(i + vec3(1.0, 0.0, 1.0));
    float n011 = hash31(i + vec3(0.0, 1.0, 1.0));
    float n111 = hash31(i + vec3(1.0, 1.0, 1.0));
    float nx00 = mix(n000, n100, f.x);
    float nx10 = mix(n010, n110, f.x);
    float nx01 = mix(n001, n101, f.x);
    float nx11 = mix(n011, n111, f.x);
    float nxy0 = mix(nx00, nx10, f.y);
    float nxy1 = mix(nx01, nx11, f.y);
    return mix(nxy0, nxy1, f.z);
}

float fbm3d(vec3 p) {
    float v = 0.0;
    float a = 0.54;
    for (int i = 0; i < 3; i++) {
        v += a * vnoise3(p);
        p = p * 2.03 + vec3(11.3, 7.1, 5.7);
        a *= 0.5;
    }
    return v;
}

void main() {
    vec3 dir = normalize(vDir);
    float t = vTime;
    float U_Open = vCol.b;
    float eclipse = 1.0 - step(0.5, vCol.a);
    float elev = clamp(dir.y, -1.0, 1.0);

    // 世界空间锚定的流云场：按世界方向采样 3D 噪声（无极点/接缝/锁屏问题），随时间自行缓慢漂移。
    vec3 driftA = vec3(t * 0.006, 0.0, t * 0.004);
    vec3 driftB = vec3(-t * 0.010, t * 0.002, t * 0.006);
    float warp = vnoise3(dir * 1.35 + driftA * 0.8);
    vec3 qA = dir * vec3(1.7, 5.2, 1.7) + (warp - 0.5) * 0.65 + driftA;
    vec3 qB = dir * vec3(3.1, 9.5, 3.1) + driftB + vec3(7.1, 2.3, 5.9);
    float cn = fbm3d(qA) * 0.68 + fbm3d(qB) * 0.40;
    float body = smoothstep(0.42, 0.80, cn);
    float body2 = body * body;

    float reveal = smoothstep(0.15, 0.90, U_Open);
    float breath = 0.80 + 0.20 * sin(t * 0.6);
    vec3 gold = vec3(0.88, 0.60, 0.25);

    // ---- 全维度天幕（eclipse = 0）：黑金 / 暗琥珀，与地面法阵同色调 ----
    // 天顶深墨 → 地平线暗琥珀；低对比流云 + 细金边；地平线柔和暗琥珀暖辉；α=1.0 完全遮住原版天空。
    vec3 baseZen = vec3(0.030, 0.022, 0.023);
    vec3 baseHor = vec3(0.085, 0.050, 0.025);
    float hgrad = (1.0 - smoothstep(-0.12, 0.72, elev)) * 0.90;
    vec3 dimCol = mix(baseZen, baseHor, hgrad);
    float below = (1.0 - smoothstep(-0.72, -0.06, elev)) * 0.60;
    dimCol = mix(dimCol, vec3(0.020, 0.014, 0.013), below);
    dimCol += vec3(0.075, 0.045, 0.021) * body2 * 0.65;
    float dimRim = smoothstep(0.60, 0.72, cn) * (1.0 - smoothstep(0.72, 0.88, cn));
    dimCol += gold * dimRim * 0.07 * (0.72 + 0.28 * sin(t * 0.30));
    dimCol *= 0.95 + 0.10 * body;
    float dimHz = exp(-abs(elev) * 6.5);
    dimCol += vec3(0.90, 0.66, 0.34) * dimHz * (0.035 + 0.012 * sin(t * 0.20));

    // ---- 域外日食天幕（eclipse = 1）：深墨云 + 暗琥珀地平辉（已无屏幕空间结构）----
    vec3 inkOut = mix(vec3(0.030, 0.021, 0.028), vec3(0.230, 0.105, 0.035), smoothstep(0.30, 0.92, cn) * 0.88);
    inkOut *= 0.55 + 0.85 * body;
    float edgeGold = smoothstep(0.58, 0.76, cn) * (1.0 - smoothstep(0.76, 0.94, cn));
    vec3 amberSky = vec3(0.082, 0.043, 0.017) * (0.38 + 0.90 * body);
    float eclLow = 1.0 - smoothstep(-0.80, 0.50, elev);
    inkOut = mix(inkOut, amberSky, 0.28 + 0.62 * eclLow);
    inkOut *= mix(1.0, 0.62, smoothstep(0.10, 0.90, elev));
    float eclHz = (1.0 - smoothstep(-0.95, 0.45, elev)) * (0.66 + 0.34 * sin(t * 0.35));
    float hzBand = (1.0 - smoothstep(-0.80, 0.05, elev)) * (0.55 + 0.45 * sin(t * 0.35));
    vec3 glowE = gold * (edgeGold * 0.22 * breath + hzBand * 0.12 + eclHz * 0.24) * reveal;

    float a = mix(1.0, 0.972, eclipse) * smoothstep(0.0, 0.20, U_Open);
    float dn = hash21(gl_FragCoord.xy + fract(t) * 19.0) - 0.5;
    vec3 rgbDim = dimCol * a;
    vec3 rgbEcl = clamp(inkOut * a + max(glowE, 0.0), 0.0, 1.0);
    vec3 rgb = clamp(mix(rgbDim, rgbEcl, eclipse) + dn * 0.004, 0.0, 1.0);
    fragColor = vec4(rgb, a);
}