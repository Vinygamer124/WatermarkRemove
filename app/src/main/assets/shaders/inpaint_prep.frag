#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;
precision highp sampler2DArray;
uniform sampler2DArray uF;
uniform sampler2DArray uMc;
uniform int uLayer;
out vec4 o;
void main() {
  ivec2 p = ivec2(gl_FragCoord.xy);
  vec3 c = texelFetch(uF, ivec3(p, uLayer), 0).rgb;
  float v = texelFetch(uMc, ivec3(p, uLayer), 0).r > 0.5 ? 0.0 : 1.0;
  o = vec4(c * v, v);
}
