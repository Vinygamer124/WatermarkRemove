#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
// Renders the ROI of the video into an SxS model input (square, top row first, edge-replicated padding).
uniform samplerExternalOES uTex;
uniform mat4 uST;
uniform vec2 uVid;     // W,H
uniform vec4 uRoi;     // x0,y0,w,h in video px (top-left origin)
uniform float uScale;  // model px per video px
out vec4 o;
void main() {
  vec2 p = uRoi.xy + min(gl_FragCoord.xy / uScale, uRoi.zw - vec2(0.5));
  vec2 uv = vec2(p.x / uVid.x, 1.0 - p.y / uVid.y);
  o = vec4(texture(uTex, (uST * vec4(uv, 0.0, 1.0)).xy).rgb, 1.0);
}
