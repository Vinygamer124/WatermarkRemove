#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;
precision highp sampler2DArray;
// vung bi che: flow homography + phan du noi suy tu ngoai mask; ghi RG16F vao layer ring
uniform sampler2D uFb;     // rg=flow b=good
uniform sampler2D uBlur;   // 1/4 do phan giai: rg=sum(res*w) b=sum(w)
uniform mat3 uH;
uniform vec2 uBlurSize;    // kich thuoc texture blur (pixel)
out vec4 o;
void main() {
  ivec2 p = ivec2(gl_FragCoord.xy);
  vec4 f = texelFetch(uFb, p, 0);
  if (f.z > 0.5) { o = vec4(f.xy, 0.0, 0.0); return; }
  vec3 h = uH * vec3(vec2(p), 1.0);
  vec2 hf = h.xy / h.z - vec2(p);
  vec4 b = textureLod(uBlur, (vec2(p) + 0.5) / (4.0 * uBlurSize), 0.0);
  vec2 fill = b.z > 1e-3 ? b.xy / b.z : vec2(0.0);
  o = vec4(hf + fill, 0.0, 0.0);
}
