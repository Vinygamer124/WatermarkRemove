#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;
precision highp sampler2DArray;
// gauss tach roi tren texture 2D, kep trong hop uBox (x0,y0,x1,y1 inclusive)
uniform sampler2D uSrc;
uniform ivec2 uDir;
uniform int uRad;
uniform float uSigma;
uniform ivec4 uBox;
out vec4 o;
void main() {
  ivec2 p = ivec2(gl_FragCoord.xy);
  vec4 acc = vec4(0.0);
  float ws = 0.0;
  for (int i = -uRad; i <= uRad; i++) {
    float w = exp(-float(i * i) / (2.0 * uSigma * uSigma));
    ivec2 q = clamp(p + uDir * i, uBox.xy, uBox.zw);
    acc += texelFetch(uSrc, q, 0) * w;
    ws += w;
  }
  o = acc / ws;
}
