#version 150
// EON domain world-space vertex shader (1.20.62 r7: vertex-attribute driven, vanilla built-in matrices only)
// All per-frame params are packed into vertex attributes (Color/UV0); no custom uniforms.
// Position is camera-relative (or pre-multiplied by view matrix on Java side when ModelViewMat is identity).
in vec3 Position;
in vec2 UV0;
in vec4 Color;

uniform mat4 ModelViewMat;
uniform mat4 ProjMat;

out vec2 vUv;
out vec4 vCol;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    vUv = UV0;
    vCol = Color;
}