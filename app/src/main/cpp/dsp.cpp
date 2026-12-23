#include "dsp.h"

#include <cstring>

extern "C" {
#include "third_party/rnnoise/rnnoise.h"
}

namespace vk {
// ---------- filters (RBJ cookbook) ----------
static void norm(Biquad& q, float b0, float b1, float b2, float a0, float a1, float a2) {
  q.b0 = b0 / a0; q.b1 = b1 / a0; q.b2 = b2 / a0; q.a1 = a1 / a0; q.a2 = a2 / a0;
}
static float clampHz(float f) { return std::min(std::max(f, 10.f), kRate * 0.45f); }
void Biquad::peak(float f, float q, float db) {
  float A = std::pow(10.f, db / 40), w = 2 * kPi * clampHz(f) / kRate, al = std::sin(w) / (2 * q), c = std::cos(w);
  norm(*this, 1 + al * A, -2 * c, 1 - al * A, 1 + al / A, -2 * c, 1 - al / A);
}
void Biquad::lowpass(float f, float q) {
  float w = 2 * kPi * clampHz(f) / kRate, al = std::sin(w) / (2 * q), c = std::cos(w);
  norm(*this, (1 - c) / 2, 1 - c, (1 - c) / 2, 1 + al, -2 * c, 1 - al);
}
void Biquad::highpass(float f, float q) {
  float w = 2 * kPi * clampHz(f) / kRate, al = std::sin(w) / (2 * q), c = std::cos(w);
  norm(*this, (1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + al, -2 * c, 1 - al);
}
void Biquad::notch(float f, float q) {
  float w = 2 * kPi * clampHz(f) / kRate, al = std::sin(w) / (2 * q), c = std::cos(w);
  norm(*this, 1, -2 * c, 1, 1 + al, -2 * c, 1 - al);
}

// ---------- reverb: parallel damped combs into series allpasses ----------
struct Comb {
  std::vector<float> b; int i = 0; float lp = 0;
  float run(float x, float fb, float damp) {
    float y = b[i];
    lp = y * (1 - damp) + lp * damp;
    b[i] = x + lp * fb;
    if (++i == (int)b.size()) i = 0;
    return y;
  }
};
struct Allpass {
  std::vector<float> b; int i = 0;
  float run(float x) {
    float d = b[i], y = d - 0.5f * x;
    b[i] = x + 0.5f * y;
    if (++i == (int)b.size()) i = 0;
    return y;
  }
};

struct Denoiser {  // one channel, 480-sample frames through RNNoise
  DenoiseState* st = nullptr;
  float in[480] = {0}, out[480] = {0};
  int n = 0;
  float dry[960] = {0}; int dw = 0;
  ~Denoiser() { if (st) rnnoise_destroy(st); }
  float run(float x, float mix) {
    if (!st) st = rnnoise_create(nullptr);
    float y = out[n];
    float d = dry[dw]; dry[dw] = x; if (++dw == 960) dw = 0;
    in[n] = x * 32768.f;
    if (++n == 480) { rnnoise_process_frame(st, out, in); for (float& v : out) v /= 32768.f; n = 0; }
    return d + (y - d) * mix;
  }
};

struct Chain::Impl {
  Biquad eq[2][10], lo[2], hi[2], hum[2][6], ess[2], occ[2], ear[2], air[2];
  float essEnv = 0, compEnv = 0.05f, compGain = 1;
  Denoiser nr[2];
  Delay chorus[2], flange[2], echo[2], comb[2], ear3d[2], stut[2], pre[2];
  float flFb[2] = {0, 0};
  double phRing = 0, phCh = 0, phFl = 0, phTr = 0; int stN = 0;
  float crushHold[2] = {0, 0}; float crushN = 0;
  Comb cb[2][8]; Allpass ap[2][4];
  float gL = 1, gR = 1, dl = 0, dr = 0, eL = 1, eR = 1; bool first = true;
  Impl() {
    static const int C[8] = {1214, 1293, 1389, 1475, 1547, 1622, 1694, 1759}, A[4] = {605, 480, 371, 245};
    for (int c = 0; c < 2; c++) {
      for (int i = 0; i < 8; i++) cb[c][i].b.assign(C[i] + c * 25, 0.f);
      for (int i = 0; i < 4; i++) ap[c][i].b.assign(A[i] + c * 25, 0.f);
      chorus[c].size(4800); flange[c].size(2048); echo[c].size(96000); comb[c].size(4800);
      ear3d[c].size(256); stut[c].size(kRate); pre[c].size(24000);
    }
  }
};

Chain::Chain() : d_(new Impl) { p_[GAIN_L] = p_[GAIN_R] = 1; }
Chain::~Chain() = default;
void Chain::reset() { d_.reset(new Impl); configure(p_); }

void Chain::configure(const float* p) {
  if (p != p_) std::memcpy(p_, p, sizeof(p_));
  static const float F[10] = {31.5f, 63, 125, 250, 500, 1000, 2000, 4000, 8000, 16000};
  auto& d = *d_;
  for (int c = 0; c < 2; c++) {
    for (int i = 0; i < 10; i++) d.eq[c][i].peak(F[i], 1.2f, p_[EQ0 + i]);
    if (p_[LOWCUT] > 0) d.lo[c].highpass(p_[LOWCUT], 0.707f);
    if (p_[HIGHCUT] > 0) d.hi[c].lowpass(p_[HIGHCUT], 0.707f);
    if (p_[HUM_HZ] > 0) for (int i = 0; i < 6; i++) d.hum[c][i].notch(p_[HUM_HZ] * (i + 1), 30.f - i * 3);
    d.ess[c].highpass(5500, 0.707f);
    float dist = p_[SP_DIST], occ = p_[SP_OCC];
    d.occ[c].lowpass(20000 * std::pow(0.03f, occ) / (1 + 0.6f * dist), 0.707f);
  }
}

void Chain::process(float* io, int frames) {
  auto& d = *d_;
  const float* p = p_;
  bool eqOn = false;
  for (int i = 0; i < 10; i++) eqOn |= std::fabs(p[EQ0 + i]) > 0.05f;
  const bool spatial = p[SP_ON] > 0.5f;
  float tdl = 0, tdr = 0, teL = 1, teR = 1;
  if (spatial) {  // Woodworth ITD plus a head-shadow low pass on the far ear
    float az = p[SP_AZ] * kPi / 180, el = p[SP_EL] * kPi / 180;
    float s = std::sin(az) * std::cos(el) * (1 - 0.8f * p[SP_SPREAD]);
    float itd = 0.0875f / 343 * (std::asin(std::fabs(s)) + std::fabs(s)) * kRate;
    if (s > 0) tdl = itd; else tdr = itd;
    float att = 1 / (1 + 0.55f * p[SP_DIST]);
    float back = std::cos(az) < 0 ? 0.86f : 1.f;
    teL = att * back * (1 - 0.55f * std::max(0.f, s));
    teR = att * back * (1 - 0.55f * std::max(0.f, -s));
    d.ear[0].lowpass(18000 - 13500 * std::max(0.f, s) - (back < 1 ? 5000 : 0) * 0.6f, 0.707f);
    d.ear[1].lowpass(18000 - 13500 * std::max(0.f, -s) - (back < 1 ? 5000 : 0) * 0.6f, 0.707f);
  }
  if (d.first) { d.gL = p[GAIN_L]; d.gR = p[GAIN_R]; d.dl = tdl; d.dr = tdr; d.eL = teL; d.eR = teR; d.first = false; }
  const float k = 1.f / std::max(1, frames);
  float gL0 = d.gL, gR0 = d.gR, dl0 = d.dl, dr0 = d.dr, eL0 = d.eL, eR0 = d.eR;

  for (int n = 0; n < frames; n++) {
    float x[2] = {io[2 * n], io[2 * n + 1]};
    for (int c = 0; c < 2; c++) {
      if (p[NR] > 0) x[c] = d.nr[c].run(x[c], p[NR]);
      if (p[HUM_HZ] > 0) { float y = x[c]; for (auto& h : d.hum[c]) y = h.run(y); x[c] += (y - x[c]) * p[HUM_AMT]; }
      if (p[LOWCUT] > 0) x[c] = d.lo[c].run(x[c]);
      if (p[HIGHCUT] > 0) x[c] = d.hi[c].run(x[c]);
      if (eqOn) for (int i = 0; i < 10; i++) if (std::fabs(p[EQ0 + i]) > 0.05f) x[c] = d.eq[c][i].run(x[c]);
    }
    if (p[DEESS] > 0) {
      float h0 = d.ess[0].run(x[0]), h1 = d.ess[1].run(x[1]), e = std::max(std::fabs(h0), std::fabs(h1));
      d.essEnv += (e - d.essEnv) * (e > d.essEnv ? 0.02f : 0.0008f);
      float th = 0.06f * (1.2f - p[DEESS]), g = d.essEnv > th ? th / d.essEnv : 1.f, cut = (1 - g) * p[DEESS];
      x[0] -= h0 * cut; x[1] -= h1 * cut;
    }
    if (p[COMP] > 0) {  // automatic level rider
      float e = std::max(std::fabs(x[0]), std::fabs(x[1]));
      d.compEnv += (e - d.compEnv) * (e > d.compEnv ? 0.004f : 0.00006f);
      float want = d.compEnv > 0.003f ? std::min(4.f, std::max(0.25f, 0.32f / d.compEnv)) : d.compGain;
      d.compGain += (want - d.compGain) * 0.0006f;
      float g = 1 + (d.compGain - 1) * p[COMP];
      x[0] *= g; x[1] *= g;
    }
    if (p[DRIVE] > 0) { float g = 1 + p[DRIVE] * 24; for (float& v : x) v = std::tanh(v * g) / (1 + p[DRIVE] * 1.6f); }
    if (p[CRUSH] > 0) {
      d.crushN += 1; float hold = 1 + p[CRUSH] * 22;
      if (d.crushN >= hold) { d.crushN -= hold; float q = std::pow(2.f, 12 - 8 * p[CRUSH]); for (int c = 0; c < 2; c++) d.crushHold[c] = std::round(x[c] * q) / q; }
      x[0] = d.crushHold[0]; x[1] = d.crushHold[1];
    }
    if (p[RING_MIX] > 0) {
      float m = (float)std::sin(2 * M_PI * d.phRing); d.phRing += p[RING_HZ] / kRate; if (d.phRing > 1) d.phRing -= 1;
      for (float& v : x) v += (v * m * 1.4f - v) * p[RING_MIX];
    }
    if (p[COMB_MIX] > 0) {
      float dl = kRate / std::max(20.f, p[COMB_HZ]);
      for (int c = 0; c < 2; c++) { float y = x[c] + d.comb[c].at(dl) * 0.82f; d.comb[c].push(y); x[c] += (y * 0.45f - x[c]) * p[COMB_MIX]; }
    }
    if (p[CHORUS_MIX] > 0) {
      d.phCh += p[CHORUS_RATE] / kRate; if (d.phCh > 1) d.phCh -= 1;
      for (int c = 0; c < 2; c++) {
        d.chorus[c].push(x[c]); float w = 0;
        for (int v = 0; v < 3; v++) w += d.chorus[c].at(720 + 480 * p[CHORUS_DEPTH] * (float)std::sin(2 * M_PI * (d.phCh + v / 3.0 + c * 0.25)) + v * 210);
        x[c] = x[c] * (1 - 0.4f * p[CHORUS_MIX]) + w * 0.42f * p[CHORUS_MIX];
      }
    }
    if (p[FLANGE_MIX] > 0) {
      d.phFl += p[FLANGE_RATE] / kRate; if (d.phFl > 1) d.phFl -= 1;
      for (int c = 0; c < 2; c++) {
        d.flange[c].push(x[c] + d.flFb[c] * p[FLANGE_FB]);
        float y = d.flange[c].at(60 + 200 * p[FLANGE_DEPTH] * (1 + (float)std::sin(2 * M_PI * d.phFl)));
        d.flFb[c] = y; x[c] = x[c] * (1 - 0.35f * p[FLANGE_MIX]) + y * 0.65f * p[FLANGE_MIX];
      }
    }
    if (p[TREM_DEPTH] > 0) {
      d.phTr += p[TREM_RATE] / kRate; if (d.phTr > 1) d.phTr -= 1;
      float g = 1 - p[TREM_DEPTH] * 0.5f * (1 + (float)std::sin(2 * M_PI * d.phTr)); x[0] *= g; x[1] *= g;
    }
    if (p[STUT_DEPTH] > 0) {  // repeats the first half of every slice over the second half
      int len = std::max(400, (int)(kRate / std::max(0.5f, p[STUT_RATE]))), h = len / 2, q = d.stN % len;
      for (int c = 0; c < 2; c++) { if (q < h) d.stut[c].b[q] = x[c]; else x[c] += (d.stut[c].b[q - h] - x[c]) * p[STUT_DEPTH]; }
      if (++d.stN >= len) d.stN = 0;
    }
    if (p[ECHO_MIX] > 0) {
      float t = std::min(95000.f, p[ECHO_MS] * kRate / 1000);
      for (int c = 0; c < 2; c++) { float y = d.echo[c].at(t); d.echo[c].push(x[c] + y * p[ECHO_FB]); x[c] += y * p[ECHO_MIX]; }
    }
    if (spatial) {
      float a = n * k, dL = dl0 + (tdl - dl0) * a, dR = dr0 + (tdr - dr0) * a;
      float mono = 0.5f * (x[0] + x[1]), sp = p[SP_SPREAD];
      for (int c = 0; c < 2; c++) d.ear3d[c].push(d.occ[c].run(mono + (x[c] - mono) * sp));
      x[0] = d.ear[0].run(d.ear3d[0].at(dL)) * (eL0 + (teL - eL0) * a);
      x[1] = d.ear[1].run(d.ear3d[1].at(dR)) * (eR0 + (teR - eR0) * a);
    }
    if (p[REV_MIX] > 0) {
      float in = (x[0] + x[1]) * 0.018f;
      d.pre[0].push(in); in = d.pre[0].at(std::min(23000.f, p[REV_PRE] * kRate / 1000));
      float fb = 0.7f + 0.28f * p[REV_SIZE], dm = p[REV_DAMP] * 0.6f, w[2] = {0, 0};
      for (int c = 0; c < 2; c++) { for (auto& q : d.cb[c]) w[c] += q.run(in, fb, dm); for (auto& q : d.ap[c]) w[c] = q.run(w[c]); }
      float m = 0.5f * (w[0] + w[1]), wd = p[REV_WIDTH];
      for (int c = 0; c < 2; c++) x[c] = x[c] * (1 - 0.5f * p[REV_MIX]) + (m + (w[c] - m) * wd) * 3.2f * p[REV_MIX];
    }
    float a = n * k;
    io[2 * n] = x[0] * (gL0 + (p[GAIN_L] - gL0) * a);
    io[2 * n + 1] = x[1] * (gR0 + (p[GAIN_R] - gR0) * a);
  }
  d.gL = p[GAIN_L]; d.gR = p[GAIN_R]; d.dl = tdl; d.dr = tdr; d.eL = teL; d.eR = teR;
}

// ---------- FFT ----------
void fft(float* re, float* im, int n, bool inv) {
  for (int i = 1, j = 0; i < n; i++) {
    int bit = n >> 1;
    for (; j & bit; bit >>= 1) j ^= bit;
    j ^= bit;
    if (i < j) { std::swap(re[i], re[j]); std::swap(im[i], im[j]); }
  }
  for (int len = 2; len <= n; len <<= 1) {
    double ang = 2 * M_PI / len * (inv ? 1 : -1);
    float wr = (float)std::cos(ang), wi = (float)std::sin(ang);
    for (int i = 0; i < n; i += len) {
      float cr = 1, ci = 0;
      for (int k = 0; k < len / 2; k++) {
        int a = i + k, b = a + len / 2;
        float tr = re[b] * cr - im[b] * ci, ti = re[b] * ci + im[b] * cr;
        re[b] = re[a] - tr; im[b] = im[a] - ti; re[a] += tr; im[a] += ti;
        float t = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = t;
      }
    }
  }
  if (inv) for (int i = 0; i < n; i++) { re[i] /= n; im[i] /= n; }
}

// ---------- vocal split ----------
// Keeps time-frequency bins whose left and right channels agree in level and phase
// (centre-panned) inside the voice band. A mono source is split by band only.
VocalSplit::VocalSplit() : inL_(kSplitN), inR_(kSplitN), win_(kSplitN), outV_(kSplitN), outVR_(kSplitN) {
  for (int i = 0; i < kSplitN; i++) win_[i] = std::sqrt(0.5f - 0.5f * std::cos(2 * kPi * i / kSplitN));
}
void VocalSplit::hop() {
  const int N = kSplitN;
  std::vector<float> lr(N), li(N), rr(N), ri(N);
  for (int i = 0; i < N; i++) { lr[i] = inL_[i] * win_[i]; rr[i] = inR_[i] * win_[i]; }
  fft(lr.data(), li.data(), N, false); fft(rr.data(), ri.data(), N, false);
  for (int k = 0; k <= N / 2; k++) {
    float hz = (float)k * kRate / N;
    float pl = lr[k] * lr[k] + li[k] * li[k], pr = rr[k] * rr[k] + ri[k] * ri[k];
    float cross = lr[k] * rr[k] + li[k] * ri[k], sim = 2 * cross / (pl + pr + 1e-12f);
    float m = std::max(0.f, (sim - 0.55f) / 0.45f); m = m * m;
    float band = hz < 90 ? 0.f : hz < 180 ? (hz - 90) / 90 : hz > 11000 ? 0.f : hz > 8000 ? (11000 - hz) / 3000 : 1.f;
    m *= band;
    lr[k] *= m; li[k] *= m; rr[k] *= m; ri[k] *= m;
    if (k > 0 && k < N / 2) { lr[N - k] = lr[k]; li[N - k] = -li[k]; rr[N - k] = rr[k]; ri[N - k] = -ri[k]; }
  }
  fft(lr.data(), li.data(), N, true); fft(rr.data(), ri.data(), N, true);
  for (int i = 0; i < N; i++) { outV_[i] += lr[i] * win_[i] * 0.5f; outVR_[i] += rr[i] * win_[i] * 0.5f; }
}
void VocalSplit::process(const float* in, int frames, float* vocal, float* music) {
  const int N = kSplitN, H = N / 4;
  for (int n = 0; n < frames; n++) {
    // Oldest input sample lines up with the fully overlapped output sample.
    float dl = inL_[pos_], dr = inR_[pos_];
    vocal[2 * n] = outV_[pos_]; vocal[2 * n + 1] = outVR_[pos_];
    music[2 * n] = dl - vocal[2 * n]; music[2 * n + 1] = dr - vocal[2 * n + 1];
    vL_.push_back(in[2 * n]); vR_.push_back(in[2 * n + 1]);
    if (++pos_ == H) {
      std::memmove(inL_.data(), inL_.data() + H, (N - H) * sizeof(float)); std::memmove(inR_.data(), inR_.data() + H, (N - H) * sizeof(float));
      std::memmove(outV_.data(), outV_.data() + H, (N - H) * sizeof(float)); std::memmove(outVR_.data(), outVR_.data() + H, (N - H) * sizeof(float));
      std::fill(outV_.begin() + N - H, outV_.end(), 0.f); std::fill(outVR_.begin() + N - H, outVR_.end(), 0.f);
      pos_ = 0;
      // vL_/vR_ collect the incoming hop
      std::copy(vL_.begin(), vL_.end(), inL_.begin() + N - H); std::copy(vR_.begin(), vR_.end(), inR_.begin() + N - H);
      vL_.clear(); vR_.clear();
      hop();
    }
  }
}

// ---------- beats: spectral flux, autocorrelated tempo, dynamic programming ----------
std::vector<float> detectBeats(const float* x, int n, int rate, float sens, float* bpmOut) {
  const int N = 1024, H = 441 * rate / 44100;
  std::vector<float> beats, re(N), im(N), prev(N / 2), on;
  for (int s = 0; s + N < n; s += H) {
    for (int i = 0; i < N; i++) { re[i] = x[s + i] * (0.5f - 0.5f * std::cos(2 * kPi * i / N)); im[i] = 0; }
    fft(re.data(), im.data(), N, false);
    float f = 0;
    for (int k = 1; k < N / 2; k++) {
      float m = std::log1p(100 * std::sqrt(re[k] * re[k] + im[k] * im[k]));
      f += std::max(0.f, m - prev[k]) * (k < 12 ? 2.f : 1.f); prev[k] = m;
    }
    on.push_back(f);
  }
  int M = (int)on.size();
  if (M < 200) { if (bpmOut) *bpmOut = 0; return beats; }
  float fps = (float)rate / H;
  std::vector<float> o(M);
  for (int i = 0; i < M; i++) { float a = 0; int c = 0; for (int j = std::max(0, i - 40); j < std::min(M, i + 41); j++) { a += on[j]; c++; } o[i] = std::max(0.f, on[i] - a / c); }
  float sd = 0; for (float v : o) sd += v * v; sd = std::sqrt(sd / M) + 1e-9f; for (float& v : o) v /= sd;
  float best = -1; int lagB = (int)(fps * 0.5f);
  for (int lag = (int)(fps * 60 / 200); lag <= (int)(fps * 60 / 55); lag++) {
    double a = 0; for (int i = lag; i < M; i++) a += o[i] * o[i - lag];
    a /= (M - lag);
    float r = std::log2(lag / (fps * 0.5f)); a *= std::exp(-0.5f * r * r / 0.55f);
    if (a > best) { best = (float)a; lagB = lag; }
  }
  if (bpmOut) *bpmOut = 60 * fps / lagB;
  std::vector<float> sc(M); std::vector<int> bk(M, -1);
  const float tight = 60 + 160 * (1 - sens);
  for (int i = 0; i < M; i++) {
    float b = 0; int bi = -1;
    for (int j = std::max(0, i - 2 * lagB); j <= i - lagB / 2; j++) { float r = std::log((float)(i - j) / lagB), v = sc[j] - tight * r * r; if (v > b || bi < 0) { b = v; bi = j; } }
    sc[i] = o[i] + (bi >= 0 ? std::max(0.f, b) : 0); bk[i] = b > 0 ? bi : -1;
  }
  int e = M - 1; for (int i = std::max(0, M - 2 * lagB); i < M; i++) if (sc[i] > sc[e]) e = i;
  for (int i = e; i >= 0; i = bk[i]) { beats.push_back((i * H + N / 2.f) / rate); if (bk[i] < 0) break; }
  std::reverse(beats.begin(), beats.end());
  return beats;
}
}  // namespace vk
