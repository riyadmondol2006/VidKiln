// Streaming animated GIF writer: per-frame median-cut palette, ordered dither, LZW.
#pragma once
#include <cstdint>
#include <cstdio>
#include <vector>

namespace vk {
class Gif {
 public:
  Gif(const char* path, int w, int h, bool transparent);
  ~Gif();
  bool ok() const { return f_ != nullptr; }
  void add(const uint32_t* argb, int delayCs);
  bool finish();

 private:
  FILE* f_;
  int w_, h_;
  bool alpha_, first_ = true;
  std::vector<uint8_t> idx_, lut_;
  void lzw();
};
}  // namespace vk
