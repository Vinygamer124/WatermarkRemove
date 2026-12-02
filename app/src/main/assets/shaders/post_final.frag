#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;
precision highp sampler2DArray;
uniform sampler2D uClone;
uniform sampler2D uBlur;     // sum(diff*ring), sum(ring) da lam mo
uniform sampler2D uPfb;      // inpaint cua frame t (fallback)
uniform sampler2D uD2;
uniform sampler2DArray uF;
uniform int uLayer;
uniform ivec4 uBox;
uniform float uMaxOff;       // 30/255
out vec4 o;
float d2(ivec2 q) { return texelFetch(uD2, clamp(q, uBox.xy, uBox.zw), 0).r; }
void main() {
  ivec2 p = ivec2(gl_FragCoord.xy);
  vec3 orig = texelFetch(uF, ivec3(p, uLayer), 0).rgb;
  vec4 cl = texelFetch(uClone, p, 0);
  vec4 bl = texelFetch(uBlur, p, 0);
  bool okc = cl.a > 0.5;
  vec3 off = bl.a > 1e-3 ? bl.rgb / bl.a : vec3(0.0);
  off = clamp(off, vec3(-uMaxOff), vec3(uMaxOff));
  vec3 fillc = okc ? cl.rgb + off : texelFetch(uPfb, p, 0).rgb;
  // GaussianBlur 5x5 (sigma 1.1) tren mask nong, nhu cv2
  float w1 = exp(-1.0 / (2.0 * 1.21)), w2 = exp(-4.0 / (2.0 * 1.21));
  float wsum = 1.0 + 2.0 * (w1 + w2);
  float a = 0.0;
  for (int dy = -2; dy <= 2; dy++) {
    float wy = dy == 0 ? 1.0 : (abs(dy) == 1 ? w1 : w2);
    for (int dx = -2; dx <= 2; dx++) {
      float wx = dx == 0 ? 1.0 : (abs(dx) == 1 ? w1 : w2);
      a += wx * wy * d2(p + ivec2(dx, dy));
    }
  }
  a = clamp(a / (wsum * wsum), 0.0, 1.0);
  o = vec4(mix(orig, fillc, a), 1.0);
}
