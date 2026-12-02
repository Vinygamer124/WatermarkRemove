#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;
precision highp sampler2DArray;
// kiem tra flow toi-lui, danh dau diem tin cay; rg=flow, b=good (ok & ngoai mask), a=ok
uniform sampler2D uFa;
uniform sampler2D uFb;
uniform sampler2D uU;
uniform float uTol;
out vec4 o;
void main() {
  ivec2 p = ivec2(gl_FragCoord.xy);
  vec2 sz = vec2(textureSize(uFa, 0));
  vec2 fa = texelFetch(uFa, p, 0).xy;
  vec2 q = vec2(p) + fa;
  bool inside = q.x >= 0.0 && q.x <= sz.x - 1.0 && q.y >= 0.0 && q.y <= sz.y - 1.0;
  vec2 back = textureLod(uFb, (q + 0.5) / sz, 0.0).xy;
  bool ok = length(fa + back) < uTol && inside;
  bool good = ok && texelFetch(uU, p, 0).r < 0.5;
  o = vec4(fa, good ? 1.0 : 0.0, ok ? 1.0 : 0.0);
}
