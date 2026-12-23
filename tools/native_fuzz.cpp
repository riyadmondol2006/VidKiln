// Random parameters and block sizes through every native entry point, built with bounds-checked containers.
#include <cassert>
#include <cstdio>
#include <cstdlib>
#include "dsp.h"
#include "gif.h"
#include "third_party/signalsmith/signalsmith-stretch.h"
using namespace vk;
static float r(float a, float b) { return a + (b - a) * (rand() / (float)RAND_MAX); }
struct In { float* p; int c; float& operator[](int i) { return p[2 * i + c]; } }; struct Ch { float* p; In operator[](int c) { return {p, c}; } };
int main() {
  srand(5);
  for (int t = 0; t < 60; t++) {
    Chain c; float p[PCOUNT] = {0}; p[GAIN_L] = p[GAIN_R] = 1;
    for (int k = 0; k < 30; k++) {
      for (int i = RING_HZ; i < PCOUNT; i++) if (rand() % 4 == 0) p[i] = r(0, 1);
      p[NR] = rand() % 6 == 0; p[COMB_HZ] = r(10, 900); p[ECHO_MS] = r(0, 3000); p[REV_PRE] = r(0, 900); p[CHORUS_RATE] = r(0, 8); p[FLANGE_RATE] = r(0, 8); p[TREM_RATE] = r(0, 60); p[STUT_RATE] = r(0, 30); p[RING_HZ] = r(0, 900); p[SP_ON] = rand() % 2; p[SP_AZ] = r(-180, 180); p[SP_EL] = r(-90, 90); p[SP_DIST] = r(0, 10); p[LOWCUT] = rand() % 3 ? 0 : r(20, 9000); p[HIGHCUT] = rand() % 3 ? 0 : r(200, 23000); p[HUM_HZ] = rand() % 3 ? 0 : 50; for (int i = 0; i < 10; i++) p[EQ0 + i] = r(-15, 15);
      c.configure(p); int n = 1 + rand() % 3000; std::vector<float> b(n * 2); for (float& v : b) v = r(-1, 1); c.process(b.data(), n); for (float v : b) assert(std::isfinite(v)); if (rand() % 9 == 0) c.reset();
    }
  }
  for (int t = 0; t < 12; t++) { int w = 16 + rand() % 300, h = 16 + rand() % 300; std::vector<uint8_t> a(w * h), b(w * h); for (auto& v : a) v = rand(); for (auto& v : b) v = rand(); float bx[4] = {r(-50, w), r(-50, h), r(0, w + 50), r(0, h + 50)}, o[5]; motion(a.data(), b.data(), w, h, bx, o); }
  VocalSplit s; for (int t = 0; t < 30; t++) { int n = 1 + rand() % 5000; std::vector<float> i(n * 2), v(n * 2), m(n * 2); for (float& x : i) x = r(-1, 1); s.process(i.data(), n, v.data(), m.data()); }
  for (int n : {0, 100, 5000, 60000}) { std::vector<float> x(n); for (float& v : x) v = r(-1, 1); float bpm; detectBeats(x.data(), n, 24000, r(0, 1), &bpm); }
  for (int t = 0; t < 6; t++) { int w = 1 + rand() % 90, h = 1 + rand() % 90; Gif g(".host/f.gif", w, h, t % 2); std::vector<uint32_t> px(w * h); for (int f = 0; f < 3; f++) { for (auto& v : px) v = t < 2 ? 0xFF00FF00u : (uint32_t)rand() * 7919u; g.add(px.data(), 4); } assert(g.finish()); }
  signalsmith::stretch::SignalsmithStretch<float> st; st.presetCheaper(2, 48000); for (int t = 0; t < 80; t++) { int a = rand() % 4096, b = 256; std::vector<float> i(a * 2 + 2), o(b * 2); for (float& x : i) x = r(-1, 1); st.setTransposeSemitones(r(-24, 24), .16f); st.setFormantSemitones(r(-8, 8), true); st.process(Ch{i.data()}, a, Ch{o.data()}, b); }
  puts("fuzz ok");
}
