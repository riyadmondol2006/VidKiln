// Offline speech to text. Built twice on arm64: baseline and armv8.2 with fp16 + dotprod.
#include <jni.h>

#include <atomic>
#include <string>
#include <vector>

#include "whisper.h"

#define FN(ret, name) extern "C" JNIEXPORT ret JNICALL Java_com_riyadm_vidkiln_engine_ai_Whisper_##name
static std::atomic<bool> g_cancel{false};
struct Cb { JavaVM* vm; jobject self; jmethodID m; };

FN(jlong, nOpen)(JNIEnv* e, jobject, jstring path) {
  const char* p = e->GetStringUTFChars(path, nullptr); auto cp = whisper_context_default_params(); cp.use_gpu = false;
  g_cancel = false; whisper_log_set([](ggml_log_level, const char*, void*) {}, nullptr);
  auto* c = whisper_init_from_file_with_params(p, cp); e->ReleaseStringUTFChars(path, p); return (jlong)c;
}
FN(void, nClose)(JNIEnv*, jobject, jlong h) { whisper_free((whisper_context*)h); }
FN(void, nCancel)(JNIEnv*, jobject) { g_cancel = true; }

// Result rows: "startMs\tendMs\ttext" per word, sentence ends marked by an empty row.
FN(jobjectArray, nRun)(JNIEnv* e, jobject self, jlong h, jfloatArray pcm, jstring lang, jboolean translate, jint threads) try {
  auto* c = (whisper_context*)h; int n = e->GetArrayLength(pcm); struct Pin { JNIEnv* e; jfloatArray a; jfloat* p; ~Pin() { if (p) e->ReleaseFloatArrayElements(a, p, JNI_ABORT); } } x{e, pcm, e->GetFloatArrayElements(pcm, nullptr)}; if (!x.p) return nullptr;
  auto p = whisper_full_default_params(WHISPER_SAMPLING_GREEDY); const char* l = e->GetStringUTFChars(lang, nullptr); std::string ls(l); e->ReleaseStringUTFChars(lang, l);
  p.language = ls.c_str(); p.translate = translate; p.n_threads = threads; p.token_timestamps = true; p.print_progress = p.print_realtime = p.print_timestamps = p.print_special = false; p.no_context = true; p.suppress_blank = true; p.split_on_word = true;
  Cb cb{nullptr, self, nullptr}; e->GetJavaVM(&cb.vm); cb.m = e->GetMethodID(e->GetObjectClass(self), "onProgress", "(I)V");
  p.progress_callback_user_data = &cb;
  p.progress_callback = [](whisper_context*, whisper_state*, int v, void* u) { auto* q = (Cb*)u; JNIEnv* je; if (q->vm->GetEnv((void**)&je, JNI_VERSION_1_6) == JNI_OK) je->CallVoidMethod(q->self, q->m, v); };
  p.abort_callback = [](void*) { return g_cancel.load(); };
  std::vector<std::string> rows;
  if (whisper_full(c, p, x.p, n) == 0 && !g_cancel) {
    int eot = whisper_token_eot(c);
    for (int s = 0; s < whisper_full_n_segments(c); s++) {
      std::string w; int64_t a = 0, b = 0; auto flush = [&] { if (!w.empty()) rows.push_back(std::to_string(a * 10) + "\t" + std::to_string(b * 10) + "\t" + w); w.clear(); };
      for (int t = 0; t < whisper_full_n_tokens(c, s); t++) {
        auto d = whisper_full_get_token_data(c, s, t); if (d.id >= eot) continue; std::string k = whisper_full_get_token_text(c, s, t);
        if (!k.empty() && k[0] == ' ') flush(); if (w.empty()) a = d.t0; w += k; b = d.t1;
      }
      flush(); rows.push_back("");
    }
  }
  // Bytes, because a token can split a UTF-8 character and NewStringUTF would abort.
  auto r = e->NewObjectArray((jsize)rows.size(), e->FindClass("[B"), nullptr);
  for (size_t i = 0; i < rows.size(); i++) { auto a = e->NewByteArray((jsize)rows[i].size()); e->SetByteArrayRegion(a, 0, (jsize)rows[i].size(), (const jbyte*)rows[i].data()); e->SetObjectArrayElement(r, (jsize)i, a); e->DeleteLocalRef(a); }
  return r;
} catch (const std::exception&) { if (!e->ExceptionCheck()) e->ThrowNew(e->FindClass("java/lang/OutOfMemoryError"), "speech recognition"); return nullptr; }  // hours of sound on a 32-bit phone
FN(jstring, nDetected)(JNIEnv* e, jobject, jlong h) { return e->NewStringUTF(whisper_lang_str(whisper_full_lang_id((whisper_context*)h))); }
