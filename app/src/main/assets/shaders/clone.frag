#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;
precision highp sampler2DArray;
// Di theo flow qua cac frame lan can, thu thap toi da NSAMP mau sach, lay median moi kenh (nanmedian).
uniform sampler2DArray uF;
uniform sampler2DArray uFw;
uniform sampler2DArray uBw;
uniform sampler2DArray uMs;
uniform sampler2D uT;
uniform int uTf;
uniform int uN;
uniform int uC;
uniform int uMaxSteps;
uniform int uNSamp;
uniform int uMinSamp;
uniform vec2 uSize;
out vec4 o;
void main() {
  ivec2 p = ivec2(gl_FragCoord.xy);
  if (texelFetch(uT, p, 0).r < 0.5) { o = vec4(0.0); return; }
  vec2 pos[2];
  pos[0] = vec2(p); pos[1] = vec2(p);
  bool alive[2];
  alive[0] = true; alive[1] = true;
  vec3 smp[9];
  int cnt = 0;
  for (int k = 1; k <= uMaxSteps; k++) {
    for (int di = 0; di < 2; di++) {
      int d = di == 0 ? -1 : 1;
      int nx = uTf + d * k;
      if (nx < 0 || nx >= uN) continue;
      int c = uTf + d * (k - 1);
      float fl_layer = float((d == -1 ? nx : c) % uC);
      vec3 uvf = vec3((pos[di] + 0.5) / uSize, fl_layer);
      vec2 fl = d == -1 ? textureLod(uBw, uvf, 0.0).xy : textureLod(uFw, uvf, 0.0).xy;
      pos[di] += fl;
      if (pos[di].x < 0.0 || pos[di].x > uSize.x - 1.0 || pos[di].y < 0.0 || pos[di].y > uSize.y - 1.0) alive[di] = false;
      vec3 uv = vec3((pos[di] + 0.5) / uSize, float(nx % uC));
      float mk = textureLod(uMs, uv, 0.0).r;
      if (alive[di] && mk < 0.02 && cnt < uNSamp) {
        smp[cnt] = textureLod(uF, uv, 0.0).rgb;
        cnt++;
      }
    }
    if (cnt >= uNSamp) break;
  }
  vec3 med = vec3(0.0);
  if (cnt > 0) {
    for (int ch = 0; ch < 3; ch++) {
      float s[9];
      for (int i = 0; i < 9; i++) s[i] = i < cnt ? smp[i][ch] : 2.0;
      for (int i = 1; i < 9; i++) {
        float v = s[i];
        int j = i - 1;
        while (j >= 0 && s[j] > v) { s[j + 1] = s[j]; j--; }
        s[j + 1] = v;
      }
      int h = cnt / 2;
      med[ch] = (cnt & 1) == 1 ? s[h] : 0.5 * (s[h - 1] + s[h]);
    }
  }
  o = vec4(med, cnt >= uMinSamp ? 1.0 : 0.0);
}
