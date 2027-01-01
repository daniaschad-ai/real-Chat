#include <jni.h>
#include <android/log.h>
#include <algorithm>
#include <atomic>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <ctime>
#include <mutex>
#include <string>
#include <unistd.h>
#include <vector>
#include "llama.h"

static std::mutex g_mtx;
static llama_model * g_model = nullptr;
static llama_context * g_ctx = nullptr;
static std::atomic<bool> g_cancel(false);
static bool g_backend_init = false;

static int detect_perf_cores(int online) {
    std::vector<long> freqs;
    long maxf = 0;
    for (int i = 0; i < online && i < 16; i++) {
        char path[128];
        std::snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq", i);
        FILE * f = std::fopen(path, "r");
        if (!f) continue;
        long khz = 0;
        if (std::fscanf(f, "%ld", &khz) == 1 && khz > 0) {
            freqs.push_back(khz);
            if (khz > maxf) maxf = khz;
        }
        std::fclose(f);
    }
    if (maxf <= 0 || freqs.empty()) return std::max(2, std::min(4, online));
    int big = 0;
    for (long khz : freqs) {
        if (khz >= (maxf * 70) / 100) big++;
    }
    return std::max(2, std::min(4, big));
}

static size_t utf8_safe_len(const std::string & s) {
    size_t i = 0, n = s.size();
    while (i < n) {
        unsigned char c = static_cast<unsigned char>(s[i]);
        size_t need = (c < 0x80) ? 1 : ((c & 0xE0) == 0xC0) ? 2 : ((c & 0xF0) == 0xE0) ? 3 : ((c & 0xF8) == 0xF0) ? 4 : 0;
        if (need == 0) { i++; continue; }
        if (i + need > n) break;
        i += need;
    }
    return i;
}

static void emit_bytes(JNIEnv * env, jobject cb, jmethodID mid, const char * ptr, size_t len) {
    if (len == 0) return;
    jbyteArray arr = env->NewByteArray(static_cast<jsize>(len));
    if (!arr) return;
    env->SetByteArrayRegion(arr, 0, static_cast<jsize>(len), reinterpret_cast<const jbyte *>(ptr));
    env->CallVoidMethod(cb, mid, arr);
    env->DeleteLocalRef(arr);
}

extern "C" {
JNIEXPORT jboolean JNICALL Java_com_danielshadow_realchat_LlamaBridge_loadModel(
        JNIEnv * env, jclass, jstring jpath, jint nCtx, jint threads) {
    std::lock_guard<std::mutex> lk(g_mtx);
    if (g_ctx) { llama_free(g_ctx); g_ctx = nullptr; }
    if (g_model) { llama_model_free(g_model); g_model = nullptr; }
    if (!g_backend_init) { llama_backend_init(); g_backend_init = true; }
    const char * path = env->GetStringUTFChars(jpath, nullptr);
    llama_model_params mp = llama_model_default_params();
    g_model = llama_model_load_from_file(path, mp);
    env->ReleaseStringUTFChars(jpath, path);
    if (!g_model) return JNI_FALSE;

    int online = std::max(1, static_cast<int>(sysconf(_SC_NPROCESSORS_ONLN)));
    int perf = (threads > 0) ? threads : detect_perf_cores(online);
    int batch_t = std::min(4, std::max(perf, online / 2));

    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = nCtx > 256 ? nCtx : 2048;
    cp.n_batch = 512;
    cp.n_ubatch = 512;
    cp.n_threads = perf;
    cp.n_threads_batch = batch_t;
    __android_log_print(ANDROID_LOG_INFO, "RealChat", "Loaded model: %d decode threads, %d batch threads (%d cores)", perf, batch_t, online);

    g_ctx = llama_init_from_model(g_model, cp);
    if (!g_ctx) { llama_model_free(g_model); g_model = nullptr; return JNI_FALSE; }
    return JNI_TRUE;
}

JNIEXPORT void JNICALL Java_com_danielshadow_realchat_LlamaBridge_freeModel(JNIEnv *, jclass) {
    std::lock_guard<std::mutex> lk(g_mtx);
    g_cancel.store(true);
    if (g_ctx) { llama_free(g_ctx); g_ctx = nullptr; }
    if (g_model) { llama_model_free(g_model); g_model = nullptr; }
}

JNIEXPORT void JNICALL Java_com_danielshadow_realchat_LlamaBridge_cancel(JNIEnv *, jclass) { g_cancel.store(true); }
JNIEXPORT jboolean JNICALL Java_com_danielshadow_realchat_LlamaBridge_isLoaded(JNIEnv *, jclass) { return (g_model && g_ctx) ? JNI_TRUE : JNI_FALSE; }

JNIEXPORT jint JNICALL Java_com_danielshadow_realchat_LlamaBridge_generate(
        JNIEnv * env, jclass, jstring jprompt, jint maxTokens, jfloat temp, jobject cb) {
    std::lock_guard<std::mutex> lk(g_mtx);
    if (!g_model || !g_ctx) return -1;
    g_cancel.store(false);
    llama_memory_clear(llama_get_memory(g_ctx), true);
    const llama_vocab * vocab = llama_model_get_vocab(g_model);
    const llama_token eos_id = llama_vocab_eos(vocab);
    const char * pstr = env->GetStringUTFChars(jprompt, nullptr);
    int plen = static_cast<int>(std::strlen(pstr));
    int need = -llama_tokenize(vocab, pstr, plen, nullptr, 0, false, true);
    if (need <= 0) { env->ReleaseStringUTFChars(jprompt, pstr); return -2; }
    std::vector<llama_token> toks(static_cast<size_t>(need));
    int got = llama_tokenize(vocab, pstr, plen, toks.data(), need, false, true);
    env->ReleaseStringUTFChars(jprompt, pstr);
    if (got <= 0) return -2;
    toks.resize(static_cast<size_t>(got));

    int maxP = static_cast<int>(llama_n_ctx(g_ctx)) - maxTokens - 32;
    if (maxP < 64) maxP = 64;
    if (static_cast<int>(toks.size()) > maxP) {
        std::vector<llama_token> kept;
        kept.insert(kept.end(), toks.begin(), toks.begin() + 32);
        kept.insert(kept.end(), toks.end() - (maxP - 32), toks.end());
        toks.swap(kept);
    }
    for (int i = 0; i < static_cast<int>(toks.size()); i += 512) {
        if (g_cancel.load()) return 1;
        int cnt = std::min(512, static_cast<int>(toks.size()) - i);
        llama_batch b = llama_batch_get_one(toks.data() + i, cnt);
        if (llama_decode(g_ctx, b) != 0) return -3;
    }

    jclass cbCls = env->GetObjectClass(cb);
    jmethodID onTok = env->GetMethodID(cbCls, "onToken", "([B)V");
    llama_sampler * smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(smpl, llama_sampler_init_top_k(20));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_p(0.90f, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(temp));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(static_cast<uint32_t>(time(nullptr))));

    std::string pending;
    for (int step = 0; step < maxTokens; step++) {
        if (g_cancel.load()) break;
        llama_token tok = llama_sampler_sample(smpl, g_ctx, -1);
        if (llama_vocab_is_eog(vocab, tok) || (eos_id >= 0 && tok == eos_id)) break;
        llama_sampler_accept(smpl, tok);
        char buf[256];
        int n = llama_token_to_piece(vocab, tok, buf, sizeof(buf), 0, false);
        if (n < 0) {
            std::string tmp(static_cast<size_t>(-n), 0);
            n = llama_token_to_piece(vocab, tok, &tmp[0], static_cast<int>(tmp.size()), 0, false);
            if (n > 0) pending.append(tmp.data(), static_cast<size_t>(n));
        } else if (n > 0) {
            pending.append(buf, static_cast<size_t>(n));
        }
        size_t ok = utf8_safe_len(pending);
        if (ok > 0) { emit_bytes(env, cb, onTok, pending.data(), ok); pending.erase(0, ok); }
        llama_batch nb = llama_batch_get_one(&tok, 1);
        if (llama_decode(g_ctx, nb) != 0) break;
    }
    if (!pending.empty()) emit_bytes(env, cb, onTok, pending.data(), pending.size());
    llama_sampler_free(smpl);
    return g_cancel.load() ? 1 : 0;
}
}
