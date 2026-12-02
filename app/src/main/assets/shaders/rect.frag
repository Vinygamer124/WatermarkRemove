#version 300 es
precision highp float;
precision highp sampler2D;
uniform sampler2D uTex;
uniform vec4 uSrcRect; // x0,y0,x1,y1 trong texture (pixel)
uniform vec2 uTexSize;
in vec2 vCorner;
out vec4 o;
void main() {
  vec2 px = mix(uSrcRect.xy, uSrcRect.zw, vCorner);
  o = vec4(texture(uTex, px / uTexSize).rgb, 1.0);
}
