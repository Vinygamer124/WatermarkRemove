#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;
precision highp sampler2DArray;
// dil(mask[A] | mask[B], rad) voi nhan elip nhu cv2.MORPH_ELLIPSE
uniform sampler2DArray uSrc;
uniform int uLayerA;
uniform int uLayerB;   // <0: bo qua
uniform int uRad;
uniform ivec2 uSize;
out vec4 o;
float s(ivec2 p) {
  if (p.x < 0 || p.y < 0 || p.x >= uSize.x || p.y >= uSize.y) return 0.0;
  float v = texelFetch(uSrc, ivec3(p, uLayerA), 0).r;
  if (uLayerB >= 0) v = max(v, texelFetch(uSrc, ivec3(p, uLayerB), 0).r);
  return v;
}
void main() {
  ivec2 p = ivec2(gl_FragCoord.xy);
  float r = 0.0;
  for (int dy = -uRad; dy <= uRad; dy++) {
    int ext = int(floor(sqrt(float(uRad * uRad - dy * dy)) + 0.5));
    for (int dx = -ext; dx <= ext; dx++) r = max(r, s(p + ivec2(dx, dy)));
  }
  o = vec4(r > 0.5 ? 1.0 : 0.0, 0.0, 0.0, 1.0);
}
