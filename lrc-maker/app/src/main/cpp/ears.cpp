// Runs whisper.cpp over a song and hands the words, with their times, back to Java.
#include <jni.h>
#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdio>
#include <string>
#include <vector>
#include "ggml-backend.h"
#include "whisper.h"

static std::atomic<bool> g_cancel(false);

struct Progress { JNIEnv *env; jobject cb; jmethodID mid; int last; };

static void quiet(ggml_log_level, const char *, void *) {}

static bool aborted(void *) { return g_cancel.load(); }

static bool encoder_begin(whisper_context *, whisper_state *, void *) { return !g_cancel.load(); }

// whisper calls this on the thread that called whisper_full, so the JNIEnv is still the right one
static void on_progress(whisper_context *, whisper_state *, int pct, void *data) {
    Progress *p = (Progress *) data;
    if (pct == p->last || p->cb == nullptr) return;
    p->last = pct;
    p->env->CallVoidMethod(p->cb, p->mid, (jint) pct);
    if (p->env->ExceptionCheck()) p->env->ExceptionClear();
}

// In songs whisper likes to write music notes, emoji and "[Music]" instead of the words. These tokens are ruled out
// before it chooses, so it has to put down what is sung.
static void no_notes(whisper_context *ctx, whisper_state *, const whisper_token_data *, int, float *logits, void *data) {
    for (whisper_token t : *(std::vector<whisper_token> *) data) logits[t] = -INFINITY;
}

static std::vector<whisper_token> note_tokens(whisper_context *ctx) {
    std::vector<whisper_token> r;
    for (whisper_token t = 0; t < whisper_token_eot(ctx); t++) {
        const std::string s = whisper_token_to_str(ctx, t);
        bool bad = false;
        for (size_t i = 0; i < s.size() && !bad; i++) {
            unsigned char c = (unsigned char) s[i], d = i + 1 < s.size() ? (unsigned char) s[i + 1] : 0;
            bad = c >= 0xF0 || c == '[' || c == ']' || c == '(' || c == ')' || c == '*' || c == '#' || (c == 0xE2 && (d == 0x99 || d == 0x98));
        }
        if (bad) r.push_back(t);
    }
    return r;
}

// True when the text ends in the middle of a UTF-8 character (whisper tokens can split one)
static bool incomplete(const std::string &s) {
    int n = (int) s.size(), i = n - 1, back = 0;
    while (i >= 0 && ((unsigned char) s[i] & 0xC0) == 0x80 && back < 3) { i--; back++; }
    if (i < 0) return n > 0;
    unsigned char c = (unsigned char) s[i];
    int need = c >= 0xF0 ? 3 : c >= 0xE0 ? 2 : c >= 0xC0 ? 1 : 0;
    return back < need;
}

// Picks the build of the maths that suits this processor. The builds sit next to this library.
extern "C" JNIEXPORT void JNICALL
Java_com_lrcmaker_app_Ears_init(JNIEnv *env, jclass, jstring dir) {
#ifdef EARS_PICK_CPU
    const char *d = env->GetStringUTFChars(dir, nullptr);
    ggml_backend_load_all_from_path(d);
    env->ReleaseStringUTFChars(dir, d);
#endif
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_lrcmaker_app_Ears_open(JNIEnv *env, jclass, jstring path, jint size) {
    whisper_log_set(quiet, nullptr);
    whisper_context_params cp = whisper_context_default_params();
    cp.use_gpu = false;
    cp.flash_attn = false;             // word times need the attention weights, which flash attention doesn't keep
    cp.dtw_token_timestamps = true;
    cp.dtw_aheads_preset = size == 0 ? WHISPER_AHEADS_TINY : size == 1 ? WHISPER_AHEADS_BASE : WHISPER_AHEADS_SMALL;
    const char *p = env->GetStringUTFChars(path, nullptr);
    whisper_context *ctx = whisper_init_from_file_with_params(p, cp);
    env->ReleaseStringUTFChars(path, p);
    return (jlong) ctx;
}

extern "C" JNIEXPORT void JNICALL
Java_com_lrcmaker_app_Ears_close(JNIEnv *, jclass, jlong h) { if (h) whisper_free((whisper_context *) h); }

extern "C" JNIEXPORT void JNICALL
Java_com_lrcmaker_app_Ears_cancel(JNIEnv *, jclass, jboolean on) { g_cancel = on; }

// Listens at a few points in the song, because the intro often has no singing. Returns a code such as "en".
extern "C" JNIEXPORT jstring JNICALL
Java_com_lrcmaker_app_Ears_language(JNIEnv *env, jclass, jlong h, jfloatArray pcm, jint threads) {
    whisper_context *ctx = (whisper_context *) h;
    jsize n = env->GetArrayLength(pcm);
    std::vector<float> sum(whisper_lang_max_id() + 1, 0.f), probs(whisper_lang_max_id() + 1, 0.f);
    const int win = 30 * WHISPER_SAMPLE_RATE;
    const float at[] = {0.25f, 0.5f, 0.75f};
    std::vector<float> buf;
    for (float f : at) {
        if (g_cancel) break;
        int start = std::max(0, std::min((int) n - win, (int) (n * f) - win / 2));
        int len = std::min(win, (int) n - start);
        buf.resize(len);
        env->GetFloatArrayRegion(pcm, start, len, buf.data());
        if (whisper_pcm_to_mel(ctx, buf.data(), len, threads) != 0) continue;
        if (whisper_lang_auto_detect(ctx, 0, threads, probs.data()) < 0) continue;
        for (size_t i = 0; i < sum.size(); i++) sum[i] += probs[i];
        if (n <= win) break;
    }
    // Loud music gets mistaken for languages with few recordings, so only common song languages count here.
    // The others can still be chosen in Settings.
    static const char *common[] = {"en", "es", "fr", "de", "it", "pt", "nl", "sv", "no", "da", "fi", "is", "pl", "ru", "uk", "cs", "sk", "ro",
                                   "hu", "el", "tr", "ar", "he", "fa", "hi", "ur", "ta", "ja", "ko", "zh", "id", "ms", "vi", "th", "tl"};
    const char *best = "en";
    float top = 0;
    for (const char *c : common) {
        int id = whisper_lang_id(c);
        if (id >= 0 && sum[id] > top) { top = sum[id]; best = c; }
    }
    return env->NewStringUTF(best);
}

// Returns one line per word: segment, start, end (1/100 s), confidence, text. Null if stopped or failed.
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_lrcmaker_app_Ears_listen(JNIEnv *env, jclass, jlong h, jfloatArray pcm, jstring lang,
                                  jint threads, jobject cb) {
    whisper_context *ctx = (whisper_context *) h;
    whisper_full_params wp = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    const char *l = env->GetStringUTFChars(lang, nullptr);
    std::string language(l);
    env->ReleaseStringUTFChars(lang, l);
    wp.n_threads = threads;
    wp.language = language.c_str();
    wp.no_context = true;
    wp.n_max_text_ctx = 0;             // otherwise one misheard line can spoil everything after it
    wp.suppress_nst = true;
    wp.print_progress = wp.print_realtime = wp.print_timestamps = wp.print_special = false;
    wp.greedy.best_of = 2;
    wp.temperature_inc = 0.4f;
    wp.token_timestamps = false;
    std::vector<whisper_token> notes = note_tokens(ctx);
    wp.logits_filter_callback = no_notes;
    wp.logits_filter_callback_user_data = &notes;
    Progress pr = {env, cb, nullptr, -1};
    if (cb != nullptr) {
        jclass c = env->GetObjectClass(cb);
        pr.mid = env->GetMethodID(c, "onPercent", "(I)V");
    }
    wp.progress_callback = on_progress;
    wp.progress_callback_user_data = &pr;
    wp.encoder_begin_callback = encoder_begin;
    wp.abort_callback = aborted;

    jsize n = env->GetArrayLength(pcm);
    jfloat *a = env->GetFloatArrayElements(pcm, nullptr);
    if (a == nullptr) return nullptr;
    int rc = whisper_full(ctx, wp, a, n);
    env->ReleaseFloatArrayElements(pcm, a, JNI_ABORT);
    if (rc != 0 || g_cancel) return nullptr;

    std::string out;
    whisper_token eot = whisper_token_eot(ctx);
    for (int s = 0; s < whisper_full_n_segments(ctx); s++) {
        long segStart = (long) whisper_full_get_segment_t0(ctx, s), segEnd = (long) whisper_full_get_segment_t1(ctx, s);
        std::string word;
        long start = segStart, end = segStart;
        float conf = 0;
        int parts = 0;
        auto flush = [&]() {
            if (!word.empty()) {
                std::replace(word.begin(), word.end(), '\n', ' ');
                std::replace(word.begin(), word.end(), '\t', ' ');
                char head[96];
                snprintf(head, sizeof head, "%d\t%ld\t%ld\t%.3f\t", s, start, end, parts ? conf / parts : 0.f);
                out += head;
                out += word;
                out += '\n';
            }
            word.clear();
            conf = 0;
            parts = 0;
        };
        for (int t = 0; t < whisper_full_n_tokens(ctx, s); t++) {
            whisper_token_data d = whisper_full_get_token_data(ctx, s, t);
            if (d.id >= eot) continue;
            std::string txt = whisper_full_get_token_text(ctx, s, t);
            bool wide = !txt.empty() && (unsigned char) txt[0] >= 0xE3 && (unsigned char) txt[0] <= 0xED;
            if (!word.empty() && !incomplete(word) && ((!txt.empty() && txt[0] == ' ') || wide)) flush();
            long at = d.t_dtw >= 0 ? (long) d.t_dtw : end;
            if (word.empty()) start = std::min(std::max(end, segStart), segEnd);
            word += txt;
            end = std::max(start, at);
            conf += d.p;
            parts++;
        }
        flush();
    }
    jbyteArray r = env->NewByteArray((jsize) out.size());
    if (r != nullptr) env->SetByteArrayRegion(r, 0, (jsize) out.size(), (const jbyte *) out.data());
    return r;
}
