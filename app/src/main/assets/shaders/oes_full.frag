#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
uniform samplerExternalOES uTex;
uniform mat4 uST;
uniform vec2 uVid;
out vec4 o;
void main() {
  vec2 uv = gl_FragCoord.xy / uVid;
  o = vec4(texture(uTex, (uST * vec4(uv, 0.0, 1.0)).xy).rgb, 1.0);
}
