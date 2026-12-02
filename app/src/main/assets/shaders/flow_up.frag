#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;
precision highp sampler2DArray;
uniform sampler2D uCoarse;
uniform vec2 uSize;   // kich thuoc muc min
out vec4 o;
void main() {
  vec2 uv = gl_FragCoord.xy / uSize;
  o = vec4(textureLod(uCoarse, uv, 0.0).xy * 2.0, 0.0, 0.0);
}
