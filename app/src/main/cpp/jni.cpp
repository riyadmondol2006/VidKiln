#include <jni.h>

#include "dsp.h"
#include "gif.h"
#include "third_party/signalsmith/signalsmith-stretch.h"

using Stretch = signalsmith::stretch::SignalsmithStretch<float>;
namespace {
struct Floats {  // pins a float array for the scope of a call
  JNIEnv* e; jfloatArray a; jfloat* p; int mode;
  Floats(JNIEnv* e, jfloatArray a, bool write) : e(e), a(a), p((jfloat*)e->GetPrimitiveArrayCritical(a, nullptr)), mode(write ? 0 : JNI_ABORT) {}
  ~Floats() { e->ReleasePrimitiveArrayCritical(a, p, mode); }
};
struct Interleaved { float* p; int c; float& operator[](int i) { return p[2 * i + c]; } };
struct Channels { float* p; Interleaved operator[](int c) { return {p, c}; } };
struct StretchBox { Stretch s; StretchBox() { s.presetCheaper(2, vk::kRate); } };
}  // namespace

#define FN(ret, name) extern "C" JNIEXPORT ret JNICALL Java_com_riyadm_vidkiln_engine_Native_##name

FN(jlong, chainNew)(JNIEnv*, jclass) { return (jlong) new vk::Chain(); }
FN(void, chainFree)(JNIEnv*, jclass, jlong h) { delete (vk::Chain*)h; }
FN(void, chainReset)(JNIEnv*, jclass, jlong h) { ((vk::Chain*)h)->reset(); }
FN(jint, chainLatency)(JNIEnv*, jclass, jlong h) { return ((vk::Chain*)h)->latency(); }
FN(void, chainConfigure)(JNIEnv* e, jclass, jlong h, jfloatArray p) {
  if (e->GetArrayLength(p) < vk::PCOUNT) return;
  Floats f(e, p, false); ((vk::Chain*)h)->configure(f.p);
}
FN(void, chainRun)(JNIEnv* e, jclass, jlong h, jfloatArray io, jint frames) {
  if (e->GetArrayLength(io) < frames * 2) return;
  Floats f(e, io, true); ((vk::Chain*)h)->process(f.p, frames);
}
FN(jint, paramCount)(JNIEnv*, jclass) { return vk::PCOUNT; }

FN(jlong, stretchNew)(JNIEnv*, jclass) { return (jlong) new StretchBox(); }
FN(void, stretchFree)(JNIEnv*, jclass, jlong h) { delete (StretchBox*)h; }
FN(void, stretchReset)(JNIEnv*, jclass, jlong h) { ((StretchBox*)h)->s.reset(); }
FN(void, stretchPitch)(JNIEnv*, jclass, jlong h, jfloat semis, jfloat formant) {
  auto& s = ((StretchBox*)h)->s; s.setTransposeSemitones(semis, 8000.f / vk::kRate); s.setFormantSemitones(formant, true);
}
FN(jint, stretchInLatency)(JNIEnv*, jclass, jlong h) { return ((StretchBox*)h)->s.inputLatency(); }
FN(jint, stretchOutLatency)(JNIEnv*, jclass, jlong h) { return ((StretchBox*)h)->s.outputLatency(); }
FN(void, stretchRun)(JNIEnv* e, jclass, jlong h, jfloatArray in, jint nIn, jfloatArray out, jint nOut) {
  if (e->GetArrayLength(in) < nIn * 2 || e->GetArrayLength(out) < nOut * 2) return;
  Floats a(e, in, false), b(e, out, true);
  ((StretchBox*)h)->s.process(Channels{a.p}, nIn, Channels{b.p}, nOut);
}

FN(jlong, splitNew)(JNIEnv*, jclass) { return (jlong) new vk::VocalSplit(); }
FN(void, splitFree)(JNIEnv*, jclass, jlong h) { delete (vk::VocalSplit*)h; }
FN(jint, splitLatency)(JNIEnv*, jclass) { return vk::kSplitN; }
FN(void, splitRun)(JNIEnv* e, jclass, jlong h, jfloatArray in, jint n, jfloatArray voc, jfloatArray mus) {
  if (e->GetArrayLength(in) < n * 2 || e->GetArrayLength(voc) < n * 2 || e->GetArrayLength(mus) < n * 2) return;
  Floats a(e, in, false), b(e, voc, true), c(e, mus, true); ((vk::VocalSplit*)h)->process(a.p, n, b.p, c.p);
}

// Returns [bpm, beat0, beat1, ...] in seconds.
FN(jfloatArray, beats)(JNIEnv* e, jclass, jfloatArray mono, jint rate, jfloat sens) {
  int n = e->GetArrayLength(mono); std::vector<float> x(n); e->GetFloatArrayRegion(mono, 0, n, x.data());
  float bpm = 0; auto b = vk::detectBeats(x.data(), n, rate, sens, &bpm); b.insert(b.begin(), bpm);
  auto r = e->NewFloatArray((jsize)b.size()); if (r) e->SetFloatArrayRegion(r, 0, (jsize)b.size(), b.data()); return r;
}

FN(jboolean, motion)(JNIEnv* e, jclass, jbyteArray a, jbyteArray b, jint w, jint h, jfloatArray box, jfloatArray out) {
  if (w < 16 || h < 16 || e->GetArrayLength(a) < w * h || e->GetArrayLength(b) < w * h || e->GetArrayLength(box) < 4 || e->GetArrayLength(out) < 5) return false;
  float bx[4], o[5] = {1, 0, 0, 0, 0}; e->GetFloatArrayRegion(box, 0, 4, bx);
  auto* pa = e->GetByteArrayElements(a, nullptr); auto* pb = e->GetByteArrayElements(b, nullptr);
  bool ok = pa && pb && vk::motion((uint8_t*)pa, (uint8_t*)pb, w, h, bx, o);
  if (pa) e->ReleaseByteArrayElements(a, pa, JNI_ABORT); if (pb) e->ReleaseByteArrayElements(b, pb, JNI_ABORT);
  e->SetFloatArrayRegion(out, 0, 5, o); return ok;
}

FN(jlong, gifNew)(JNIEnv* e, jclass, jstring path, jint w, jint h, jboolean transparent) {
  const char* p = e->GetStringUTFChars(path, nullptr); auto* g = new vk::Gif(p, w, h, transparent); e->ReleaseStringUTFChars(path, p);
  if (!g->ok()) { delete g; return 0; } return (jlong)g;
}
FN(void, gifAdd)(JNIEnv* e, jclass, jlong h, jintArray px, jint delay) { auto* p = e->GetIntArrayElements(px, nullptr); if (p) { ((vk::Gif*)h)->add((const uint32_t*)p, delay); e->ReleaseIntArrayElements(px, p, JNI_ABORT); } }
FN(jboolean, gifEnd)(JNIEnv*, jclass, jlong h) { auto* g = (vk::Gif*)h; bool ok = g->finish(); delete g; return ok; }
