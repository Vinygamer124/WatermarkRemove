#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
// Full frame: original video, with the model output blended in through the soft mask inside the ROI.
uniform samplerExternalOES uOrig;
uniform mat4 uST;
uniform vec2 uVid;
uniform vec4 uRoi;
uniform float uScale;
uniform float uS;
uniform sampler2D uAi;
uniform sampler2D uMask;
out vec4 o;
void main() {
  vec2 uv = gl_FragCoord.xy / uVid;
  vec3 orig = texture(uOrig, (uST * vec4(uv, 0.0, 1.0)).xy).rgb;
  vec2 p = vec2(gl_FragCoord.x, uVid.y - gl_FragCoord.y);
  if (p.x < uRoi.x || p.y < uRoi.y || p.x >= uRoi.x + uRoi.z || p.y >= uRoi.y + uRoi.w) { o = vec4(orig, 1.0); return; }
  vec2 t = (p - uRoi.xy) * uScale / uS;
  float a = texture(uMask, t).r;
  vec3 ai = texture(uAi, t).rgb;
  o = vec4(mix(orig, ai, a), 1.0);
}
