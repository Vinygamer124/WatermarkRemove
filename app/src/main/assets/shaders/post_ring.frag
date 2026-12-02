#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;
precision highp sampler2DArray;
uniform sampler2D uClone;
uniform sampler2DArray uF;
uniform int uLayer;
uniform sampler2D uT;
uniform sampler2D uD2;
out vec4 o;
void main() {
  ivec2 p = ivec2(gl_FragCoord.xy);
  vec4 cl = texelFetch(uClone, p, 0);
  bool ring = texelFetch(uT, p, 0).r > 0.5 && texelFetch(uD2, p, 0).r < 0.5 && cl.a > 0.5;
  vec3 orig = texelFetch(uF, ivec3(p, uLayer), 0).rgb;
  float r = ring ? 1.0 : 0.0;
  o = vec4((orig - cl.rgb) * r, r);
}
