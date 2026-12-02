#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;
precision highp sampler2DArray;
// Lucas-Kanade: tich dao ham tai moi pixel (anh P luu luma o kenh alpha)
uniform sampler2D uP0;
uniform sampler2D uP1;
uniform sampler2D uFlow;
uniform int uLod;
layout(location = 0) out vec4 o0;
layout(location = 1) out vec4 o1;
ivec2 sz;
float I0(ivec2 p) { return texelFetch(uP0, clamp(p, ivec2(0), sz - 1), uLod).a; }
float W1(vec2 q) { return textureLod(uP1, (q + 0.5) / vec2(sz), float(uLod)).a; }
void main() {
  sz = textureSize(uP0, uLod);
  ivec2 p = ivec2(gl_FragCoord.xy);
  vec2 q = vec2(p) + texelFetch(uFlow, p, 0).xy;
  float ax = 0.5 * (I0(p + ivec2(1, 0)) - I0(p - ivec2(1, 0)));
  float ay = 0.5 * (I0(p + ivec2(0, 1)) - I0(p - ivec2(0, 1)));
  float bx = 0.5 * (W1(q + vec2(1.0, 0.0)) - W1(q - vec2(1.0, 0.0)));
  float by = 0.5 * (W1(q + vec2(0.0, 1.0)) - W1(q - vec2(0.0, 1.0)));
  float Ix = 0.5 * (ax + bx), Iy = 0.5 * (ay + by);
  float It = W1(q) - I0(p);
  o0 = vec4(Ix * Ix, Ix * Iy, Iy * Iy, 0.0);
  o1 = vec4(Ix * It, Iy * It, 0.0, 0.0);
}
