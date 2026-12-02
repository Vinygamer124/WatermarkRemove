#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;
precision highp sampler2DArray;
uniform sampler2D uA;
uniform sampler2D uB;
uniform ivec2 uDir;
uniform int uRad;
uniform ivec2 uSize;   // kich thuoc muc pyramid dang xu ly
layout(location = 0) out vec4 o0;
layout(location = 1) out vec4 o1;
void main() {
  ivec2 p = ivec2(gl_FragCoord.xy);
  vec4 a = vec4(0.0), b = vec4(0.0);
  for (int i = -uRad; i <= uRad; i++) {
    ivec2 q = clamp(p + uDir * i, ivec2(0), uSize - 1);
    a += texelFetch(uA, q, 0);
    b += texelFetch(uB, q, 0);
  }
  float n = float(2 * uRad + 1);
  o0 = a / n; o1 = b / n;
}
