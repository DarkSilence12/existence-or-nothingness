#version 150
// 神域 · 圆形柔边粒子（金烬 / 墨絮）—— 加法混合（one, one），预乘输出。
// vUv ∈ [-1,1]；vCol = 粒子颜色 rgba。1-smoothstep 圆盘，杜绝方块。
in vec2 vUv;
in vec4 vCol;
out vec4 fragColor;

void main() {
    float r2 = dot(vUv, vUv);
    float a = vCol.a * (1.0 - smoothstep(0.20, 1.0, r2));
    a = a * a;
    fragColor = vec4(vCol.rgb * a, a);
}