#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;
precision highp sampler2DArray;
uniform sampler2D uA;
uniform sampler2D uB;
uniform sampler2D uFlow;
uniform float uLambda;
uniform float uMaxStep;
out vec4 o;
void main() {
  ivec2 p = ivec2(gl_FragCoord.xy);
  vec4 a = texelFetch(uA, p, 0), b = texelFetch(uB, p, 0);
  float A = a.x + uLambda, B = a.y, C = a.z + uLambda;
  float det = A * C - B * B;
  vec2 d = vec2(-(C * b.x - B * b.y), -(A * b.y - B * b.x)) / det;
  d = clamp(d, vec2(-uMaxStep), vec2(uMaxStep));
  o = vec4(texelFetch(uFlow, p, 0).xy + d, 0.0, 0.0);
}
