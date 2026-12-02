#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;
precision highp sampler2DArray;
// push-pull: lap vung mask bang trung binh pixel sach o muc mip min nhat du trong so
uniform sampler2D uInp;
uniform sampler2DArray uF;
uniform sampler2DArray uMc;
uniform int uLayer;
uniform vec2 uSize;
out vec4 o;
float luma(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }
void main() {
  ivec2 p = ivec2(gl_FragCoord.xy);
  vec3 orig = texelFetch(uF, ivec3(p, uLayer), 0).rgb;
  if (texelFetch(uMc, ivec3(p, uLayer), 0).r <= 0.5) { o = vec4(orig, luma(orig)); return; }
  vec2 uv = (vec2(p) + 0.5) / uSize;
  vec3 col = orig;
  for (int L = 1; L < 10; L++) {
    vec4 s = textureLod(uInp, uv, float(L));
    if (s.a >= 0.2) { col = s.rgb / s.a; break; }
  }
  o = vec4(col, luma(col));
}
