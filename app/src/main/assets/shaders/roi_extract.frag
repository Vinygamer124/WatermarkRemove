#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
uniform samplerExternalOES uTex;
uniform mat4 uST;
uniform vec2 uVid;     // W,H video
uniform vec2 uOrigin;  // x0,y0 cua ROI
out vec4 o;
void main() {
  vec2 px = uOrigin + gl_FragCoord.xy;               // tam pixel, goc tren-trai
  vec2 uv = vec2(px.x / uVid.x, 1.0 - px.y / uVid.y);
  o = vec4(texture(uTex, (uST * vec4(uv, 0.0, 1.0)).xy).rgb, 1.0);
}
