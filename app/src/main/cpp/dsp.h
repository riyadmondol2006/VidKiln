// VidKiln native audio DSP. Interleaved stereo float at 48 kHz unless stated.
#pragma once
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <memory>
#include <vector>

namespace vk {
constexpr float kPi = 3.14159265358979f;
constexpr int kRate = 48000;

// Index layout shared with engine/audio/Dsp.kt. Keep both in sync.
enum P {
  NR = 0, HUM_HZ, HUM_AMT, DEESS, EQ0, LOWCUT = EQ0 + 10, HIGHCUT, PITCH, FORMANT,
  RING_HZ, RING_MIX, CHORUS_MIX, CHORUS_RATE, CHORUS_DEPTH, FLANGE_MIX, FLANGE_RATE, FLANGE_DEPTH, FLANGE_FB,
  ECHO_MIX, ECHO_MS, ECHO_FB, DRIVE, CRUSH, TREM_RATE, TREM_DEPTH, COMB_HZ, COMB_MIX, STUT_RATE, STUT_DEPTH,
  REV_MIX, REV_SIZE, REV_DAMP, REV_PRE, REV_WIDTH, COMP, SP_ON, SP_AZ, SP_EL, SP_DIST, SP_OCC, SP_SPREAD,
  GAIN_L, GAIN_R, PCOUNT
};

struct Biquad {
  float b0 = 1, b1 = 0, b2 = 0, a1 = 0, a2 = 0, z1 = 0, z2 = 0;
  void peak(float f, float q, float db);
  void lowpass(float f, float q);
  void highpass(float f, float q);
  void notch(float f, float q);
  inline float run(float x) {
    float y = b0 * x + z1;
    z1 = b1 * x - a1 * y + z2;
    z2 = b2 * x - a2 * y;
    return y;
  }
  void clear() { z1 = z2 = 0; }
};

struct Delay {
  std::vector<float> b;
  int w = 0;
  void size(int n) { b.assign(n, 0.f); w = 0; }
  inline void push(float x) { b[w] = x; if (++w == (int)b.size()) w = 0; }
  inline float at(float d) const {  // d samples ago, linear interpolation
    int n = (int)b.size();
    float p = w - 1 - d;
    while (p < 0) p += n;
    int i = (int)p; float f = p - i;
    if (i >= n) { i = 0; f = 0; }  // -tiny + n rounds up to n in float
    int j = i + 1 == n ? 0 : i + 1;
    return b[i] * (1 - f) + b[j] * f;
  }
};

class Chain {
 public:
  Chain();
  ~Chain();
  void configure(const float* p);
  void process(float* io, int frames);
  int latency() const { return p_[NR] > 0 ? 960 : 0; }
  void reset();

 private:
  struct Impl;
  std::unique_ptr<Impl> d_;
  float p_[PCOUNT] = {0};
};

// Complex in-place FFT, n power of two.
void fft(float* re, float* im, int n, bool inverse);

// Centre-channel vocal separation. Latency = kSplitN samples.
constexpr int kSplitN = 4096;
class VocalSplit {
 public:
  VocalSplit();
  void process(const float* in, int frames, float* vocal, float* music);

 private:
  std::vector<float> inL_, inR_, vL_, vR_, win_;
  int pos_ = 0;
  std::vector<float> outV_, outVR_;
  void hop();
};

std::vector<float> detectBeats(const float* mono, int n, int rate, float sensitivity, float* bpmOut);

// Similarity motion (a,b,tx,ty,confidence) between two 8-bit gray frames inside box (pixels).
bool motion(const uint8_t* prev, const uint8_t* cur, int w, int h, const float box[4], float out[5]);
}  // namespace vk
