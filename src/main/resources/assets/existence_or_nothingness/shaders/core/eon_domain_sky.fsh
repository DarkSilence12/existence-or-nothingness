#version 150
// EON domain sky (1.20.68): full-screen screen-space sky quad.
//   vUv  = [-asp, asp] x [-1, 1]   (screen space, aspect corrected)
//   vCol = (time hi, time lo, open byte, style byte: 255 = 全维度天幕, 128 = 域外日食天幕)
//
// 1.20.65：屏幕空间「高空巨眼」(eyeball/lid/iris/eyeGold/eyeInk) 已全部移除；
//          全维度的「眼睛」改为世界空间的「天空法阵」（悬在神域拥有者头顶正上方，见 GodDomainVfx.drawSkyArray）。
// 1.20.68：全维度分支（style byte > 127 → eclipse = 0）再删「屏幕空间对数漩涡 + crownR=0.58 神冕巨环」——
//          那一套以屏幕正中为圆心、随视角锁在屏幕上，与头顶的世界空间天空法阵重复（两套法阵）。
//          现在全维度只留一层低对比墨色天幕底：横向漂移的墨云 + 极淡的暗琥珀地平余晖，
//          没有圆心、没有径向环/放射刻度、没有旋转结构 → 不再是「贴在屏幕上的法阵 / 漩涡」；
//          法阵只由世界空间「天空法阵」那唯一一套承担。
//          域外日食天幕（eclipse=1）保持 r18c 深墨云 + 暗琥珀地平余晖的既有观感不变。
// 1.20.91：全维度天幕从「几乎均匀的深蓝黑带」重做为可辨识的墨云天幕（提高对比 + α=1.0 遮住原版天空）。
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
        p = p * 2.11 + vec2(9.3, 17.7);
        a *= 0.5;
    }
    return v;
}

void main() {
    vec2 p = vUv;
    float rc = min(length(p), 1.0);
    float t = (vCol.r + vCol.g / 255.0) * 16.0;
    float U_Open = vCol.b;
    float eclipse = 1.0 - step(0.5, vCol.a);

    // r18c：横向漂移的墨云层（不做对数漩涡 —— 那会以屏幕中心为圆心，像贴屏水盆）
    vec2 spE = vec2(p.x * 1.35 + t * 0.012, p.y * 3.6 - t * 0.020);
    float c1 = fbm3(spE * 1.30 + vec2(t * 0.030, -t * 0.022));
    float c2 = fbm3(spE * 2.70 - vec2(t * 0.050, t * 0.040) + vec2(11.0, 3.0));
    float cn = c1 * 0.68 + c2 * 0.42;
    float clouds = smoothstep(0.30, 0.72, cn);
    float radial = 1.0 - smoothstep(0.20, 0.95, rc);

    // ---- 全维度天幕（eclipse = 0）：1.20.91 重做（实机反馈「只剩天空法阵、周围天幕不见」）----
    // 1.20.68~1.20.90：dimInk 只有 0.024~0.062、α=0.90，实机画面上是一条几乎均匀的深蓝黑带
    //   （10% 原版白昼蓝天空从 α=0.90 的缝里透出来 + 云纹对比被压没 → 看不出天幕）。
    // 1.20.91：提高墨云对比（暗墨云隙 ↔ 暖墨云脊）+ 云脊暗金边 + 贴地平线的暗琥珀余晖；
    //   α 改 1.0 完全遮住原版天空（太阳/月/星不透）。仍然不做屏幕居中的径向环/对数漩涡
    //   （1.20.68 删掉的那套会像贴在屏幕上的法阵，与本模组世界空间天空法阵重复）。
    vec2 q1 = vec2(p.x * 0.85 + t * 0.015, p.y * 2.60 - t * 0.022);
    float k1 = fbm3(q1 * 1.25 + vec2(t * 0.024, 4.0));
    float k2 = fbm3(vec2(p.x * 2.10 - t * 0.030, p.y * 4.80 + t * 0.018) + vec2(7.0, 13.0));
    float kc = k1 * 0.74 + k2 * 0.36;                          // 墨云密度场
    float cl = smoothstep(0.18, 0.88, kc);                     // 0 = 云隙暗墨，1 = 云脊暖墨
    float ridge = smoothstep(0.50, 0.64, kc) * (1.0 - smoothstep(0.64, 0.86, kc)); // 云脊暗金边
    vec3 inkDark = vec3(0.030, 0.022, 0.026);
    vec3 inkMid = vec3(0.140, 0.095, 0.060);
    vec3 dimCol = mix(inkDark, inkMid, cl);
    dimCol += vec3(0.420, 0.260, 0.080) * ridge * 0.45;
    float dimHz = smoothstep(0.22, -0.60, p.y);                // 贴地平线的暗琥珀余晖
    dimCol += vec3(0.300, 0.170, 0.055) * dimHz * dimHz * (0.62 + 0.38 * sin(t * 0.22));
    dimCol *= mix(0.70, 1.0, smoothstep(0.95, -0.05, p.y));    // 天顶压沉，抬头不亮成一片

    // ---- 域外日食天幕（eclipse = 1）：r18c 既有观感（墨云 + 暗琥珀地平辉，无屏幕巨环）----
    vec3 inkOut = mix(vec3(0.030, 0.021, 0.028), vec3(0.230, 0.105, 0.035), smoothstep(0.30, 0.92, c2) * 0.88);
    inkOut *= 0.55 + 0.85 * clouds;
    float edgeGold = smoothstep(0.58, 0.76, cn) * (1.0 - smoothstep(0.76, 0.94, cn));
    vec3 amberSky = vec3(0.082, 0.043, 0.017) * (0.38 + 0.90 * clouds);
    inkOut = mix(inkOut, amberSky, 0.28 + 0.62 * smoothstep(0.50, -0.80, p.y));
    inkOut *= mix(1.0, 0.62, smoothstep(0.10, 0.90, p.y));
    float eclHz = smoothstep(0.45, -0.95, p.y) * (0.66 + 0.34 * sin(t * 0.35));

    float reveal = smoothstep(0.15, 0.90, U_Open);
    float breath = 0.80 + 0.20 * sin(t * 0.6);
    vec3 gold = vec3(1.00, 0.66, 0.22);
    float hzBand = smoothstep(0.05, -0.80, p.y) * (0.55 + 0.45 * sin(t * 0.35));
    // 1.20.68：全维度的 crownR=0.58 神冕巨环（ring / ticks / ringGlow）已整段删除；
    //          域外分支原本就乘 (1-eclipse) 不用它 → 现在整份 shader 不再有屏幕居中的环。
    vec3 glowE = gold * (edgeGold * 0.22 * breath * radial + hzBand * 0.12 + eclHz * 0.24) * reveal;

    float a = mix(1.0, 0.972, eclipse) * smoothstep(0.0, 0.20, U_Open);   // 1.20.91：全维度 α 0.90 → 1.0（不再透出原版天空）
    float dn = hash21(gl_FragCoord.xy + fract(t) * 19.0) - 0.5;
    vec3 rgbDim = dimCol * a;
    vec3 rgbEcl = clamp(inkOut * a + max(glowE, 0.0), 0.0, 1.0);
    vec3 rgb = clamp(mix(rgbDim, rgbEcl, eclipse) + dn * 0.004, 0.0, 1.0);
    fragColor = vec4(rgb, a);
}