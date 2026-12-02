#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;
precision highp sampler2DArray;
// phan du flow - flow homography, nhan trong so; ha 4x4 -> 1 pixel
uniform sampler2D uFb;
uniform mat3 uH;      // a->b
out vec4 o;
void main() {
  ivec2 sz = textureSize(uFb, 0);
  ivec2 q0 = ivec2(gl_FragCoord.xy) * 4;
  vec3 acc = vec3(0.0);
  for (int j = 0; j < 4; j++) for (int i = 0; i < 4; i++) {
    ivec2 p = clamp(q0 + ivec2(i, j), ivec2(0), sz - 1);
    vec4 f = texelFetch(uFb, p, 0);
    vec3 h = uH * vec3(vec2(p), 1.0);
    vec2 hf = h.xy / h.z - vec2(p);
    float w = f.z;
    acc += vec3((f.xy - hf) * w, w);
  }
  o = vec4(acc / 16.0, 0.0);
}
