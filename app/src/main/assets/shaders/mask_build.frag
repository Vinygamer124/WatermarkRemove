#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;
precision highp sampler2DArray;
// mask.mp4 da bake (nhi phan, 4 frame / layer / kenh RGBA) -> mask video-res (nearest, theo TI LE) -> dilate elip
uniform sampler2DArray uAtlas;
uniform int uFrame;          // <0: khong co mask
uniform ivec2 uVid;
uniform ivec2 uMaskSize;
uniform ivec4 uUnion;        // x0,y0,x1,y1 (inclusive, toa do mask goc)
uniform ivec2 uOrigin;       // goc ROI
uniform int uRad;
out vec4 o;
float rawMask(ivec2 v) {
  if (uFrame < 0 || v.x < 0 || v.y < 0 || v.x >= uVid.x || v.y >= uVid.y) return 0.0;
  ivec2 m = ivec2(floor(vec2(float(v.x) * float(uMaskSize.x) / float(uVid.x),
                             float(v.y) * float(uMaskSize.y) / float(uVid.y))));
  m = min(m, uMaskSize - 1);
  if (m.x < uUnion.x || m.y < uUnion.y || m.x > uUnion.z || m.y > uUnion.w) return 0.0;
  vec4 t = texelFetch(uAtlas, ivec3(m - uUnion.xy, uFrame >> 2), 0);
  return t[uFrame & 3] > 0.5 ? 1.0 : 0.0;
}
void main() {
  ivec2 p = ivec2(gl_FragCoord.xy) + uOrigin;
  float r = 0.0;
  for (int dy = -uRad; dy <= uRad; dy++) {
    int ext = int(floor(sqrt(float(uRad * uRad - dy * dy)) + 0.5));
    for (int dx = -ext; dx <= ext; dx++) r = max(r, rawMask(p + ivec2(dx, dy)));
  }
  o = vec4(r, 0.0, 0.0, 1.0);
}
