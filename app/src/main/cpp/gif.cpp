#include "gif.h"

#include <algorithm>
#include <cstring>

namespace vk {
static void u16(FILE* f, int v) { fputc(v & 255, f); fputc(v >> 8 & 255, f); }

Gif::Gif(const char* path, int w, int h, bool transparent) : f_(fopen(path, "wb")), w_(w), h_(h), alpha_(transparent), idx_(w * h), lut_(32768) {
  if (!f_) return;
  fwrite("GIF89a", 1, 6, f_); u16(f_, w); u16(f_, h); fputc(0x70, f_); fputc(0, f_); fputc(0, f_);
  fwrite("\x21\xFF\x0BNETSCAPE2.0\x03\x01\x00\x00\x00", 1, 19, f_);
}
Gif::~Gif() { if (f_) fclose(f_); }

struct Box { int a, b; };  // range in the sorted colour list

void Gif::add(const uint32_t* px, int delay) {
  if (!f_) return;
  const int n = w_ * h_, colours = alpha_ ? 255 : 256;
  std::vector<uint32_t> hist(32768);
  for (int i = 0; i < n; i++) { uint32_t p = px[i]; if (alpha_ && (p >> 24) < 128) continue; hist[(p >> 9 & 0x7C00) | (p >> 6 & 0x3E0) | (p >> 3 & 31)]++; }
  std::vector<int> cs; for (int i = 0; i < 32768; i++) if (hist[i]) cs.push_back(i);
  auto ch = [](int c, int k) { return c >> (10 - 5 * k) & 31; };
  std::vector<Box> boxes; if (!cs.empty()) boxes.push_back({0, (int)cs.size()});
  while ((int)boxes.size() < colours) {
    int bi = -1, bk = 0; double bs = 0;
    for (int i = 0; i < (int)boxes.size(); i++) {
      auto b = boxes[i]; if (b.b - b.a < 2) continue; double pop = 0; int lo[3] = {31, 31, 31}, hi[3] = {0, 0, 0};
      for (int j = b.a; j < b.b; j++) { pop += hist[cs[j]]; for (int k = 0; k < 3; k++) { int v = ch(cs[j], k); lo[k] = std::min(lo[k], v); hi[k] = std::max(hi[k], v); } }
      static const double wt[3] = {1.0, 1.3, 0.7};
      for (int k = 0; k < 3; k++) { double s = (hi[k] - lo[k]) * wt[k] * std::max(1.0, __builtin_sqrt(pop)); if (hi[k] > lo[k] && s > bs) { bs = s; bi = i; bk = k; } }
    }
    if (bi < 0) break;
    auto b = boxes[bi]; std::sort(cs.begin() + b.a, cs.begin() + b.b, [&](int x, int y) { return ch(x, bk) < ch(y, bk); });
    double tot = 0, run = 0; for (int j = b.a; j < b.b; j++) tot += hist[cs[j]];
    int m = b.a + 1; for (int j = b.a; j < b.b - 1; j++) { run += hist[cs[j]]; m = j + 1; if (run >= tot / 2) break; }
    boxes[bi] = {b.a, m}; boxes.push_back({m, b.b});
  }
  uint8_t pal[768] = {0};
  for (int i = 0; i < (int)boxes.size(); i++) {
    double s[3] = {0, 0, 0}, t = 0; for (int j = boxes[i].a; j < boxes[i].b; j++) { double c = hist[cs[j]]; t += c; for (int k = 0; k < 3; k++) s[k] += c * (ch(cs[j], k) * 255.0 / 31); }
    for (int k = 0; k < 3; k++) pal[i * 3 + k] = (uint8_t)(s[k] / t + 0.5);
  }
  const int np = std::max<int>(1, boxes.size());
  std::vector<int16_t> near(32768, -1);
  auto pick = [&](int r, int g, int b) {
    int key = (r >> 3) << 10 | (g >> 3) << 5 | b >> 3; if (near[key] >= 0) return (int)near[key];
    int best = 0, bd = 1 << 30; for (int i = 0; i < np; i++) { int x = r - pal[i * 3], y = g - pal[i * 3 + 1], z = b - pal[i * 3 + 2], d = 2 * x * x + 4 * y * y + z * z; if (d < bd) { bd = d; best = i; } }
    near[key] = (int16_t)best; return best; };
  static const int8_t bay[16] = {-8, 0, -6, 2, 4, -4, 6, -2, -5, 3, -7, 1, 7, -1, 5, -3};
  for (int y = 0; y < h_; y++) for (int x = 0; x < w_; x++) {
    uint32_t p = px[y * w_ + x]; if (alpha_ && (p >> 24) < 128) { idx_[y * w_ + x] = 255; continue; }
    int d = bay[(y & 3) * 4 + (x & 3)]; auto c = [&](int s) { return std::min(255, std::max(0, (int)(p >> s & 255) + d)); };
    idx_[y * w_ + x] = (uint8_t)pick(c(16), c(8), c(0));
  }
  fwrite("\x21\xF9\x04", 1, 3, f_); fputc(alpha_ ? 0x09 : 0x04, f_); u16(f_, delay); fputc(alpha_ ? 255 : 0, f_); fputc(0, f_);
  fputc(0x2C, f_); u16(f_, 0); u16(f_, 0); u16(f_, w_); u16(f_, h_); fputc(0x87, f_); fwrite(pal, 1, 768, f_);
  lzw(); first_ = false;
}

void Gif::lzw() {
  fputc(8, f_);
  std::vector<uint16_t> tab(4096 * 256, 0);
  uint8_t block[256]; int bn = 0; uint32_t acc = 0; int bits = 0, size = 9, next = 258;
  auto emit = [&](int code) { acc |= (uint32_t)code << bits; bits += size; while (bits >= 8) { block[1 + bn++] = acc & 255; acc >>= 8; bits -= 8; if (bn == 255) { block[0] = 255; fwrite(block, 1, 256, f_); bn = 0; } } };
  emit(256); int cur = idx_[0];
  for (size_t i = 1; i < idx_.size(); i++) {
    int c = idx_[i]; uint16_t& t = tab[cur * 256 + c];
    if (t) { cur = t; continue; }
    emit(cur);
    if (next < 4096) { t = (uint16_t)next; if (next == (1 << size) && size < 12) size++; next++; }
    else { emit(256); std::fill(tab.begin(), tab.end(), 0); size = 9; next = 258; }
    cur = c;
  }
  emit(cur); emit(257); if (bits > 0) { block[1 + bn++] = acc & 255; }
  if (bn) { block[0] = (uint8_t)bn; fwrite(block, 1, bn + 1, f_); }
  fputc(0, f_);
}
bool Gif::finish() { if (!f_) return false; fputc(0x3B, f_); bool good = !ferror(f_); good &= fclose(f_) == 0; f_ = nullptr; return good; }  // the last block is only written on close
}  // namespace vk
