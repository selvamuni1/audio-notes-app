// JNI bridge between Kotlin (com.selvam.audionotes.whisper.WhisperLib) and whisper.cpp
#include <jni.h>
#include <algorithm>
#include <atomic>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

#include "whisper.h"

#ifdef __ANDROID__
#include <android/log.h>
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "AudioNotesJNI", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "AudioNotesJNI", __VA_ARGS__)
#else
#define LOGI(...) do { fprintf(stderr, __VA_ARGS__); fprintf(stderr, "\n"); } while (0)
#define LOGE(...) do { fprintf(stderr, __VA_ARGS__); fprintf(stderr, "\n"); } while (0)
#endif

static std::atomic<bool> g_abort{false};

struct CallbackCtx {
    JNIEnv *env;
    jobject callback;
    jmethodID onProgress;
    jmethodID onSegment;
    int lastProgress;
};

static jbyteArray toBytes(JNIEnv *env, const char *s) {
    if (!s) s = "";
    const jsize n = (jsize) strlen(s);
    jbyteArray arr = env->NewByteArray(n);
    if (arr && n > 0) env->SetByteArrayRegion(arr, 0, n, reinterpret_cast<const jbyte *>(s));
    return arr;
}

static void progressCb(struct whisper_context *, struct whisper_state *, int progress, void *user) {
    auto *c = static_cast<CallbackCtx *>(user);
    if (!c || progress == c->lastProgress) return;
    c->lastProgress = progress;
    c->env->CallVoidMethod(c->callback, c->onProgress, (jint) progress);
    if (c->env->ExceptionCheck()) c->env->ExceptionClear();
}

static void segmentCb(struct whisper_context *, struct whisper_state *state, int n_new, void *user) {
    auto *c = static_cast<CallbackCtx *>(user);
    if (!c) return;
    const int n = whisper_full_n_segments_from_state(state);
    for (int i = n - n_new; i < n; ++i) {
        if (i < 0) continue;
        const int64_t t0 = whisper_full_get_segment_t0_from_state(state, i);
        const int64_t t1 = whisper_full_get_segment_t1_from_state(state, i);
        jbyteArray bytes = toBytes(c->env, whisper_full_get_segment_text_from_state(state, i));
        c->env->CallVoidMethod(c->callback, c->onSegment, (jlong) (t0 * 10), (jlong) (t1 * 10), bytes);
        if (c->env->ExceptionCheck()) c->env->ExceptionClear();
        c->env->DeleteLocalRef(bytes);
    }
}

static bool abortCb(void *) {
    return g_abort.load();
}

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_selvam_audionotes_whisper_WhisperLib_initContext(JNIEnv *env, jobject, jstring jpath) {
    const char *path = env->GetStringUTFChars(jpath, nullptr);
    whisper_context_params cparams = whisper_context_default_params();
    cparams.use_gpu = false;
    cparams.flash_attn = true;
    whisper_context *ctx = whisper_init_from_file_with_params(path, cparams);
    if (!ctx) LOGE("failed to load model %s", path);
    env->ReleaseStringUTFChars(jpath, path);
    return reinterpret_cast<jlong>(ctx);
}

JNIEXPORT void JNICALL
Java_com_selvam_audionotes_whisper_WhisperLib_freeContext(JNIEnv *, jobject, jlong ptr) {
    auto *ctx = reinterpret_cast<whisper_context *>(ptr);
    if (ctx) whisper_free(ctx);
}

JNIEXPORT void JNICALL
Java_com_selvam_audionotes_whisper_WhisperLib_requestAbort(JNIEnv *, jobject) {
    g_abort.store(true);
}

// Runs transcription on a raw PCM file (16 kHz, mono, signed 16-bit little-endian).
// Returns 0 on success, -1 bad input, -2 aborted, other = whisper error code.
JNIEXPORT jint JNICALL
Java_com_selvam_audionotes_whisper_WhisperLib_transcribePcmFile(
        JNIEnv *env, jobject, jlong ptr, jstring jpcmPath, jstring jlang,
        jboolean translate, jint threads, jstring jprompt, jobject callback) {
    auto *ctx = reinterpret_cast<whisper_context *>(ptr);
    if (!ctx) return -1;

    // ---- read PCM ----
    const char *pcmPath = env->GetStringUTFChars(jpcmPath, nullptr);
    FILE *f = fopen(pcmPath, "rb");
    env->ReleaseStringUTFChars(jpcmPath, pcmPath);
    if (!f) return -1;
    fseek(f, 0, SEEK_END);
    const long bytes = ftell(f);
    fseek(f, 0, SEEK_SET);
    const size_t nSamples = bytes > 0 ? (size_t) bytes / 2 : 0;
    if (nSamples == 0) { fclose(f); return -1; }

    std::vector<float> samples(nSamples);
    {
        std::vector<int16_t> buf(1 << 16);
        size_t done = 0;
        while (done < nSamples) {
            const size_t want = std::min(buf.size(), nSamples - done);
            const size_t got = fread(buf.data(), sizeof(int16_t), want, f);
            if (got == 0) break;
            for (size_t i = 0; i < got; ++i) samples[done + i] = (float) buf[i] / 32768.0f;
            done += got;
        }
        samples.resize(done);
    }
    fclose(f);

    // ---- params ----
    const char *lang = env->GetStringUTFChars(jlang, nullptr);
    std::string language(lang);
    env->ReleaseStringUTFChars(jlang, lang);

    std::string prompt;
    if (jprompt) {
        const char *p = env->GetStringUTFChars(jprompt, nullptr);
        prompt = p;
        env->ReleaseStringUTFChars(jprompt, p);
    }

    whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.n_threads = threads > 0 ? threads : 4;
    params.translate = translate == JNI_TRUE;
    params.language = language.c_str();       // "auto" = detect
    params.detect_language = false;
    params.print_progress = false;
    params.print_realtime = false;
    params.print_special = false;
    params.print_timestamps = false;
    params.no_timestamps = false;
    params.suppress_blank = true;
    // Don't feed previous text back into the decoder: this is the main cause of
    // whisper getting stuck repeating the same sentence for minutes.
    params.no_context = true;
    params.suppress_nst = true;
    params.initial_prompt = prompt.empty() ? nullptr : prompt.c_str();

    jclass cls = env->GetObjectClass(callback);
    CallbackCtx cbx{};
    cbx.env = env;
    cbx.callback = callback;
    cbx.onProgress = env->GetMethodID(cls, "onProgress", "(I)V");
    cbx.onSegment = env->GetMethodID(cls, "onSegment", "(JJ[B)V");
    cbx.lastProgress = -1;
    env->DeleteLocalRef(cls);
    if (!cbx.onProgress || !cbx.onSegment) return -1;

    params.progress_callback = progressCb;
    params.progress_callback_user_data = &cbx;
    params.new_segment_callback = segmentCb;
    params.new_segment_callback_user_data = &cbx;
    params.abort_callback = abortCb;
    params.abort_callback_user_data = nullptr;

    g_abort.store(false);
    LOGI("transcribing %zu samples, threads=%d, lang=%s, translate=%d",
         samples.size(), params.n_threads, language.c_str(), (int) params.translate);
    const int rc = whisper_full(ctx, params, samples.data(), (int) samples.size());
    if (g_abort.load()) return -2;
    return rc;
}

JNIEXPORT jint JNICALL
Java_com_selvam_audionotes_whisper_WhisperLib_segmentCount(JNIEnv *, jobject, jlong ptr) {
    auto *ctx = reinterpret_cast<whisper_context *>(ptr);
    return ctx ? whisper_full_n_segments(ctx) : 0;
}

JNIEXPORT jbyteArray JNICALL
Java_com_selvam_audionotes_whisper_WhisperLib_segmentText(JNIEnv *env, jobject, jlong ptr, jint i) {
    auto *ctx = reinterpret_cast<whisper_context *>(ptr);
    return toBytes(env, ctx ? whisper_full_get_segment_text(ctx, i) : "");
}

JNIEXPORT jlong JNICALL
Java_com_selvam_audionotes_whisper_WhisperLib_segmentStartMs(JNIEnv *, jobject, jlong ptr, jint i) {
    auto *ctx = reinterpret_cast<whisper_context *>(ptr);
    return ctx ? (jlong) whisper_full_get_segment_t0(ctx, i) * 10 : 0;
}

JNIEXPORT jlong JNICALL
Java_com_selvam_audionotes_whisper_WhisperLib_segmentEndMs(JNIEnv *, jobject, jlong ptr, jint i) {
    auto *ctx = reinterpret_cast<whisper_context *>(ptr);
    return ctx ? (jlong) whisper_full_get_segment_t1(ctx, i) * 10 : 0;
}

JNIEXPORT jstring JNICALL
Java_com_selvam_audionotes_whisper_WhisperLib_detectedLanguage(JNIEnv *env, jobject, jlong ptr) {
    auto *ctx = reinterpret_cast<whisper_context *>(ptr);
    const int id = ctx ? whisper_full_lang_id(ctx) : -1;
    const char *code = id >= 0 ? whisper_lang_str(id) : "";
    return env->NewStringUTF(code ? code : "");
}

JNIEXPORT jint JNICALL
Java_com_selvam_audionotes_whisper_WhisperLib_languageCount(JNIEnv *, jobject) {
    return whisper_lang_max_id() + 1;
}

JNIEXPORT jstring JNICALL
Java_com_selvam_audionotes_whisper_WhisperLib_languageCode(JNIEnv *env, jobject, jint i) {
    const char *s = whisper_lang_str(i);
    return env->NewStringUTF(s ? s : "");
}

JNIEXPORT jstring JNICALL
Java_com_selvam_audionotes_whisper_WhisperLib_languageName(JNIEnv *env, jobject, jint i) {
    const char *s = whisper_lang_str_full(i);
    return env->NewStringUTF(s ? s : "");
}

JNIEXPORT jstring JNICALL
Java_com_selvam_audionotes_whisper_WhisperLib_systemInfo(JNIEnv *env, jobject) {
    const char *s = whisper_print_system_info();
    return env->NewStringUTF(s ? s : "");
}

} // extern "C"
