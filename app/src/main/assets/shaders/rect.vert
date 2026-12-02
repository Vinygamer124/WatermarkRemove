#version 300 es
// Ve 1 hinh chu nhat (toa do pixel video, goc tren-trai) len khung hinh encoder.
uniform vec4 uRect;   // x0,y0,x1,y1 (pixel video)
uniform vec2 uVid;    // W,H
out vec2 vCorner;
void main() {
  vec2 c = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
  vCorner = c;
  vec2 px = mix(uRect.xy, uRect.zw, c);
  gl_Position = vec4(px.x / uVid.x * 2.0 - 1.0, 1.0 - px.y / uVid.y * 2.0, 0.0, 1.0);
}
