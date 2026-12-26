#version 150
// EON domain vignette overlay: black, alpha only. Center alpha = 0, rises smoothly to ~0.65 at corners.
// Never brightens, never tints: pure darkening by alpha blend (SRC_ALPHA, ONE_MINUS_SRC_ALPHA).
// vUv in NDC [-1,1]^2 ; vCol = (kOpen, styleByte, 0, 255)  style: 0 inside / 1 full-dimension / 2 outside
in vec2 vUv;
in vec4 vCol;
out vec4 fragColor;

float hash21(vec2 p) {
    p = fract(p * vec2(127.1, 311.7));
    p += dot(p, p + 34.345);
    return fract(p.x * p.y);
}

void main() {
    float k = clamp(vCol.r, 0.0, 1.0);
    float style = floor(vCol.g * 255.0 + 0.5);
    float strength = 0.62;
    if (style > 0.5 && style < 1.5) {
        strength = 0.66;
    } else if (style >= 1.5) {
        strength = 0.50;
    }
    // corner-normalized radius: 0 at center, 1 at corners (aspect-tolerant ellipse)
    float r = length(vUv) * 0.70710678;
    float v = smoothstep(0.46, 1.04, r);
    float a = v * v * strength * k;
    float g = hash21(gl_FragCoord.xy * 0.71 + fract(k * 3.1) * 5.0) - 0.5;
    vec3 col = vec3(0.012, 0.009, 0.006);
    fragColor = vec4(col, clamp(a + a * g * 0.10, 0.0, 1.0));
}