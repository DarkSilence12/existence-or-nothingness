#version 150
// EON domain screen-space vertex shader: Position.xy is already NDC, z taken from Position.z (0.0 or 1.0)
in vec3 Position;
in vec2 UV0;
in vec4 Color;

out vec2 vUv;
out vec4 vCol;

void main() {
    gl_Position = vec4(Position.xy, Position.z, 1.0);
    vUv = UV0;
    vCol = Color;
}