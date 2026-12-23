// Pyramidal Lucas-Kanade on a feature grid, then a RANSAC similarity fit.
#include <random>

#include "dsp.h"

namespace vk {
struct Img { int w, h; std::vector<float> p; float at(float x, float y) const {
  x = std::min(std::max(x, 0.f), w - 1.001f); y = std::min(std::max(y, 0.f), h - 1.001f);
  int i = (int)x, j = (int)y; float a = x - i, b = y - j; const float* q = &p[j * w + i];
  return (q[0] * (1 - a) + q[1] * a) * (1 - b) + (q[w] * (1 - a) + q[w + 1] * a) * b; } };

static std::vector<Img> pyramid(const uint8_t* g, int w, int h) {
  std::vector<Img> v; Img a{w, h, std::vector<float>(w * h)};
  for (int i = 0; i < w * h; i++) a.p[i] = g[i];
  v.push_back(std::move(a));
  while (v.back().w >= 60 && v.back().h >= 60 && v.size() < 4) {
    const Img& s = v.back(); Img d{s.w / 2, s.h / 2, std::vector<float>((s.w / 2) * (s.h / 2))};
    for (int y = 0; y < d.h; y++) for (int x = 0; x < d.w; x++) { const float* q = &s.p[2 * y * s.w + 2 * x]; d.p[y * d.w + x] = 0.25f * (q[0] + q[1] + q[s.w] + q[s.w + 1]); }
    v.push_back(std::move(d));
  }
  return v;
}

struct Pt { float x, y, u, v; };

bool motion(const uint8_t* prev, const uint8_t* cur, int w, int h, const float box[4], float out[5]) {
  auto A = pyramid(prev, w, h), B = pyramid(cur, w, h);
  float x0 = std::max(4.f, box[0]), y0 = std::max(4.f, box[1]), x1 = std::min(w - 5.f, box[2]), y1 = std::min(h - 5.f, box[3]);
  if (x1 - x0 < 6 || y1 - y0 < 6) return false;
  // Strongest corner in each grid cell.
  std::vector<Pt> pts; const int G = 14; const Img& I = A[0];
  for (int gy = 0; gy < G; gy++) for (int gx = 0; gx < G; gx++) {
    float bx = 0, by = 0, bs = 0;
    float cx = x0 + (x1 - x0) * gx / G, cy = y0 + (y1 - y0) * gy / G, sx = (x1 - x0) / G, sy = (y1 - y0) / G;
    for (float y = cy; y < cy + sy; y += 2) for (float x = cx; x < cx + sx; x += 2) {
      float a = 0, b = 0, c = 0;
      for (int j = -2; j <= 2; j++) for (int i = -2; i <= 2; i++) { float dx = I.at(x + i + 1, y + j) - I.at(x + i - 1, y + j), dy = I.at(x + i, y + j + 1) - I.at(x + i, y + j - 1); a += dx * dx; b += dx * dy; c += dy * dy; }
      float s = 0.5f * (a + c - std::sqrt((a - c) * (a - c) + 4 * b * b)); if (s > bs) { bs = s; bx = x; by = y; }
    }
    if (bs > 900) pts.push_back({bx, by, 0, 0});
  }
  std::vector<Pt> ok; const int R = 5;
  for (auto& p : pts) {
    float u = 0, v = 0; bool good = true;
    for (int L = (int)A.size() - 1; L >= 0 && good; L--) {
      float s = 1.f / (1 << L), px = p.x * s, py = p.y * s; const Img &a = A[L], &b = B[L]; u *= 2; v *= 2;
      if (L == (int)A.size() - 1) u = v = 0;
      float gxx = 0, gxy = 0, gyy = 0; float gx[121], gy[121], iv[121]; int k = 0;
      for (int j = -R; j <= R; j++) for (int i = -R; i <= R; i++, k++) { gx[k] = 0.5f * (a.at(px + i + 1, py + j) - a.at(px + i - 1, py + j)); gy[k] = 0.5f * (a.at(px + i, py + j + 1) - a.at(px + i, py + j - 1)); iv[k] = a.at(px + i, py + j); gxx += gx[k] * gx[k]; gxy += gx[k] * gy[k]; gyy += gy[k] * gy[k]; }
      float det = gxx * gyy - gxy * gxy; if (det < 1) { good = L > 0; continue; }
      for (int it = 0; it < 12; it++) {
        float bx = 0, by = 0; k = 0;
        for (int j = -R; j <= R; j++) for (int i = -R; i <= R; i++, k++) { float e = iv[k] - b.at(px + i + u, py + j + v); bx += e * gx[k]; by += e * gy[k]; }
        float du = (gyy * bx - gxy * by) / det, dv = (gxx * by - gxy * bx) / det; u += du; v += dv; if (du * du + dv * dv < 1e-4f) break;
      }
      if (L == 0) { float err = 0; k = 0; for (int j = -R; j <= R; j++) for (int i = -R; i <= R; i++, k++) err += std::fabs(iv[k] - b.at(px + i + u, py + j + v)); if (err / 121 > 22) good = false; }
    }
    if (good && std::isfinite(u) && std::isfinite(v)) ok.push_back({p.x, p.y, p.x + u, p.y + v});
  }
  if (ok.size() < 4) return false;
  std::mt19937 rng(7); std::vector<int> bestIn; const float tol = std::max(1.2f, w / 320.f * 1.2f);
  for (int it = 0; it < 160; it++) {
    const Pt &p = ok[rng() % ok.size()], &q = ok[rng() % ok.size()]; float dx = q.x - p.x, dy = q.y - p.y, d = dx * dx + dy * dy; if (d < 25) continue;
    float du = q.u - p.u, dv = q.v - p.v, a = (dx * du + dy * dv) / d, b = (dx * dv - dy * du) / d, tx = p.u - a * p.x + b * p.y, ty = p.v - b * p.x - a * p.y;
    std::vector<int> in; for (int i = 0; i < (int)ok.size(); i++) { float ex = a * ok[i].x - b * ok[i].y + tx - ok[i].u, ey = b * ok[i].x + a * ok[i].y + ty - ok[i].v; if (ex * ex + ey * ey < tol * tol) in.push_back(i); }
    if (in.size() > bestIn.size()) bestIn = std::move(in);
  }
  if (bestIn.size() < 4) return false;
  double mx = 0, my = 0, mu = 0, mv = 0; for (int i : bestIn) { mx += ok[i].x; my += ok[i].y; mu += ok[i].u; mv += ok[i].v; }
  double n = bestIn.size(); mx /= n; my /= n; mu /= n; mv /= n; double sa = 0, sb = 0, sd = 1e-9;
  for (int i : bestIn) { double x = ok[i].x - mx, y = ok[i].y - my, u = ok[i].u - mu, v = ok[i].v - mv; sa += x * u + y * v; sb += x * v - y * u; sd += x * x + y * y; }
  double a = sa / sd, b = sb / sd; if (a < 0.3 || a > 3) return false;
  out[0] = (float)a; out[1] = (float)b; out[2] = (float)(mu - a * mx + b * my); out[3] = (float)(mv - b * mx - a * my); out[4] = (float)(n / ok.size());
  return true;
}
}  // namespace vk
