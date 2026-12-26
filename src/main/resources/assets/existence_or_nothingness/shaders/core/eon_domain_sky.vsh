#version 150
// EON domain world-space sky dome vertex shader (1.20.103).
// Position = camera-relative world direction (unit sphere * radius, NOT pre-multiplied by view rotation).
// ModelViewMat is bound to the view rotation (XFORM) by GodDomainVfx.drawTriView; ProjMat = frame projection.
// vDir stays in world space so the cloud field is anchored to the world and never follows the screen.
// UV0.x = full float play time in seconds (sky dome only; avoids the 16-bit 16s wrap of Color.rg).
in vec3 Position;
in vec2 UV0;
in vec4 Color;

uniform mat4 ModelViewMat;
uniform mat4 ProjMat;

out vec3 vDir;
out float vTime;
out vec4 vCol;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    vDir = Position;
    vTime = UV0.x;
    vCol = Color;
}