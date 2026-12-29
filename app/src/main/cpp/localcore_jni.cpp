#include <jni.h>
#include <android/log.h>
#include <sys/auxv.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <mutex>
#include <sstream>
#include <string>
#include <utility>
#include <vector>

#include "ggml.h"
#include "ggml-cpu.h"
#include "llama.h"
#include "mtmd.h"
#include "mtmd-helper.h"

#define LOG_TAG "LocalCoreJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

std::once_flag g_backend_once;
std::mutex g_llm_mutex;
std::mutex g_embed_mutex;
std::mutex g_log_mutex;
std::atomic<bool> g_cancel_flag{false};
std::vector<std::string> g_kleidiai_logs;

struct CoreFreq {
    int cpu_id;
    long max_khz;
};

std::vector<CoreFreq> detect_sorted_cores() {
    long n_cores = sysconf(_SC_NPROCESSORS_ONLN);
    if (n_cores <= 0) n_cores = 4;
    std::vector<CoreFreq> cores;
    cores.reserve(static_cast<size_t>(n_cores));
    for (int i = 0; i < n_cores && i < GGML_MAX_N_THREADS; ++i) {
        long khz = 0;
        char path[128];
        std::snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq", i);
        std::ifstream f(path);
        if (f >> khz) {
            cores.push_back({i, khz});
        } else {
            cores.push_back({i, 1000000L + i});
        }
    }
    std::sort(cores.begin(), cores.end(), [](const CoreFreq & a, const CoreFreq & b) {
        if (a.max_khz != b.max_khz) return a.max_khz > b.max_khz;
        return a.cpu_id > b.cpu_id;
    });
    return cores;
}

ggml_threadpool_t create_tuned_threadpool(int n_threads, bool pin_big_cores, std::string & mask_desc) {
    auto params = ggml_threadpool_params_default(std::max(1, n_threads));
    params.prio = GGML_SCHED_PRIO_HIGH;
    params.poll = 80; // Low-latency spin-wait between layers during decode
    params.paused = true; // Start paused so worker threads sleep immediately until inference starts

    if (pin_big_cores) {
        auto sorted = detect_sorted_cores();
        int count = std::min<int>(params.n_threads, static_cast<int>(sorted.size()));
        std::ostringstream oss;
        for (int i = 0; i < count; ++i) {
            int cid = sorted[static_cast<size_t>(i)].cpu_id;
            if (cid >= 0 && cid < GGML_MAX_N_THREADS) {
                params.cpumask[cid] = true;
                if (i > 0) oss << ",";
                oss << cid << "@" << (sorted[static_cast<size_t>(i)].max_khz / 1000) << "MHz";
            }
        }
        params.strict_cpu = true;
        mask_desc = oss.str();
    } else {
        mask_desc = "OS default scheduler";
    }
    return ggml_threadpool_new(&params);
}

struct ThreadpoolResumeGuard {
    ggml_threadpool_t tp;
    explicit ThreadpoolResumeGuard(ggml_threadpool_t pool) : tp(pool) {
        if (tp) ggml_threadpool_resume(tp);
    }
    ~ThreadpoolResumeGuard() {
        if (tp) ggml_threadpool_pause(tp);
    }
};

struct LlmHolder {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    mtmd_context * mtmd = nullptr;
    ggml_threadpool_t threadpool = nullptr;
    std::string model_path;
    std::string mmproj_path;
    std::string pinned_cores_desc;
    int n_ctx = 4096;
    int n_threads = 5;
    bool quantized_kv = true;
    bool pin_big_cores = true;

    void reset() {
        if (ctx) {
            llama_detach_threadpool(ctx);
        }
        if (mtmd) {
            mtmd_free(mtmd);
            mtmd = nullptr;
        }
        if (ctx) {
            llama_free(ctx);
            ctx = nullptr;
        }
        if (threadpool) {
            ggml_threadpool_free(threadpool);
            threadpool = nullptr;
        }
        if (model) {
            llama_model_free(model);
            model = nullptr;
        }
        model_path.clear();
        mmproj_path.clear();
        pinned_cores_desc.clear();
    }
};

struct EmbedHolder {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    std::string model_path;
    int n_threads = 4;

    void reset() {
        if (ctx) {
            llama_free(ctx);
            ctx = nullptr;
        }
        if (model) {
            llama_model_free(model);
            model = nullptr;
        }
        model_path.clear();
    }
};

LlmHolder g_llm;
EmbedHolder g_embed;

static const char * kJsonGbnf = R"GBNF(
root   ::= object
value  ::= object | array | string | number | ("true" | "false" | "null") ws
object ::= "{" ws ( string ":" ws value ("," ws string ":" ws value)* )? "}" ws
array  ::= "[" ws ( value ("," ws value)* )? "]" ws
string ::= "\"" ( [^"\\\x7F\x00-\x1F] | "\\" (["\\bfnrt] | "u" [0-9a-fA-F]{4}) )* "\"" ws
number ::= ("-"? ([0-9] | [1-9] [0-9]{0,15})) ("." [0-9]+)? ([eE] [-+]? [0-9] [1-9]{0,15})? ws
ws     ::= | " " | "\n" [ \t]{0,20}
)GBNF";

void capture_log_cb(ggml_log_level level, const char * text, void *) {
    if (!text) return;
    if (std::strstr(text, "kleidiai:") != nullptr) {
        std::lock_guard<std::mutex> lg(g_log_mutex);
        std::string line(text);
        while (!line.empty() && (line.back() == '\n' || line.back() == '\r')) line.pop_back();
        if (!line.empty() && g_kleidiai_logs.size() < 12) {
            g_kleidiai_logs.push_back(line);
        }
        LOGI("%s", line.c_str());
    } else if (level == GGML_LOG_LEVEL_ERROR) {
        LOGE("%s", text);
    } else if (level == GGML_LOG_LEVEL_WARN) {
        LOGI("%s", text);
    }
}

void ensure_backend() {
    std::call_once(g_backend_once, []() {
        ggml_log_set(capture_log_cb, nullptr);
        llama_log_set(capture_log_cb, nullptr);
        llama_backend_init();
        LOGI("llama_backend_init completed (KleidiAI enabled)");
    });
}

bool abort_cb(void *) {
    return g_cancel_flag.load(std::memory_order_relaxed);
}

std::string jstring_to_std(JNIEnv * env, jstring s) {
    if (!s) return "";
    const char * chars = env->GetStringUTFChars(s, nullptr);
    if (!chars) return "";
    std::string out(chars);
    env->ReleaseStringUTFChars(s, chars);
    return out;
}

std::string json_escape(const std::string & in) {
    std::string out;
    out.reserve(in.size() + 16);
    for (unsigned char c : in) {
        switch (c) {
            case '\"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\b': out += "\\b"; break;
            case '\f': out += "\\f"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (c < 0x20) {
                    char buf[8];
                    std::snprintf(buf, sizeof(buf), "\\u%04x", c);
                    out += buf;
                } else {
                    out.push_back(static_cast<char>(c));
                }
        }
    }
    return out;
}

std::string pop_valid_utf8(std::string & pending) {
    size_t i = 0;
    const size_t n = pending.size();
    while (i < n) {
        unsigned char c = static_cast<unsigned char>(pending[i]);
        size_t len = 1;
        if ((c & 0x80) == 0x00) len = 1;
        else if ((c & 0xE0) == 0xC0) len = 2;
        else if ((c & 0xF0) == 0xE0) len = 3;
        else if ((c & 0xF8) == 0xF0) len = 4;
        else {
            pending[i] = '?';
            len = 1;
        }
        if (i + len > n) break;
        i += len;
    }
    std::string valid = pending.substr(0, i);
    pending.erase(0, i);
    return valid;
}

long read_rss_kb() {
    std::ifstream f("/proc/self/status");
    std::string line;
    while (std::getline(f, line)) {
        if (line.rfind("VmRSS:", 0) == 0) {
            long kb = 0;
            std::sscanf(line.c_str(), "VmRSS: %ld kB", &kb);
            return kb;
        }
    }
    return 0;
}

std::string build_chat_prompt(
    const llama_model * model,
    const std::vector<std::string> & roles,
    const std::vector<std::string> & contents
) {
    const char * tmpl = llama_model_chat_template(model, nullptr);
    std::vector<llama_chat_message> msgs;
    msgs.reserve(roles.size());
    size_t total_chars = 0;
    for (size_t i = 0; i < roles.size(); ++i) {
        msgs.push_back({roles[i].c_str(), contents[i].c_str()});
        total_chars += roles[i].size() + contents[i].size();
    }

    if (tmpl && std::strlen(tmpl) > 0) {
        std::vector<char> buf(std::max<size_t>(2048, total_chars * 2 + 512));
        int32_t res = llama_chat_apply_template(
            tmpl,
            msgs.data(),
            msgs.size(),
            true,
            buf.data(),
            static_cast<int32_t>(buf.size())
        );
        if (res > static_cast<int32_t>(buf.size())) {
            buf.resize(static_cast<size_t>(res) + 16);
            res = llama_chat_apply_template(
                tmpl,
                msgs.data(),
                msgs.size(),
                true,
                buf.data(),
                static_cast<int32_t>(buf.size())
            );
        }
        if (res > 0) {
            return std::string(buf.data(), static_cast<size_t>(res));
        }
    }

    std::ostringstream oss;
    for (size_t i = 0; i < roles.size(); ++i) {
        oss << "<|im_start|>" << roles[i] << "\n" << contents[i] << "<|im_end|>\n";
    }
    oss << "<|im_start|>assistant\n";
    return oss.str();
}

llama_sampler * create_sampler_chain(
    const llama_vocab * vocab,
    float temperature,
    float top_p,
    float repeat_penalty,
    bool json_grammar
) {
    auto sparams = llama_sampler_chain_default_params();
    llama_sampler * smpl = llama_sampler_chain_init(sparams);

    if (json_grammar) {
        llama_sampler * g = llama_sampler_init_grammar(vocab, kJsonGbnf, "root");
        if (g) llama_sampler_chain_add(smpl, g);
    }

    if (repeat_penalty > 1.001f) {
        llama_sampler_chain_add(
            smpl,
            llama_sampler_init_penalties(
                llama_vocab_n_tokens(vocab),
                64,
                repeat_penalty,
                0.0f,
                0.0f
            )
        );
    }

    if (temperature <= 0.01f) {
        llama_sampler_chain_add(smpl, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(smpl, llama_sampler_init_top_k(40));
        llama_sampler_chain_add(smpl, llama_sampler_init_top_p(top_p, 1));
        llama_sampler_chain_add(smpl, llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
    }
    return smpl;
}

std::string run_decode_loop(
    JNIEnv * env,
    jobject callback,
    jmethodID on_token_mid,
    llama_context * ctx,
    const llama_vocab * vocab,
    llama_sampler * smpl,
    int max_tokens,
    int n_prompt_tokens,
    long long prefill_ms,
    std::chrono::steady_clock::time_point total_start
) {
    const auto decode_start = std::chrono::steady_clock::now();
    std::string pending_utf8;
    int generated = 0;

    for (int step = 0; step < max_tokens; ++step) {
        if (g_cancel_flag.load(std::memory_order_relaxed)) break;

        llama_token token = llama_sampler_sample(smpl, ctx, -1);
        if (llama_vocab_is_eog(vocab, token)) break;

        char piece_buf[256];
        int n = llama_token_to_piece(vocab, token, piece_buf, sizeof(piece_buf), 0, false);
        if (n < 0) {
            std::vector<char> big(static_cast<size_t>(-n) + 1);
            n = llama_token_to_piece(vocab, token, big.data(), static_cast<int>(big.size()), 0, false);
            if (n > 0) pending_utf8.append(big.data(), static_cast<size_t>(n));
        } else if (n > 0) {
            pending_utf8.append(piece_buf, static_cast<size_t>(n));
        }

        std::string ready = pop_valid_utf8(pending_utf8);
        if (!ready.empty() && callback && on_token_mid) {
            jstring jpiece = env->NewStringUTF(ready.c_str());
            if (jpiece) {
                env->CallVoidMethod(callback, on_token_mid, jpiece);
                env->DeleteLocalRef(jpiece);
                if (env->ExceptionCheck()) {
                    env->ExceptionClear();
                    break;
                }
            }
        }

        generated++;

        llama_batch next = llama_batch_get_one(&token, 1);
        if (llama_decode(ctx, next) != 0) {
            LOGE("llama_decode failed at step %d", step);
            break;
        }
    }

    const auto end_tp = std::chrono::steady_clock::now();
    const long long decode_ms = std::chrono::duration_cast<std::chrono::milliseconds>(end_tp - decode_start).count();
    const long long total_ms = std::chrono::duration_cast<std::chrono::milliseconds>(end_tp - total_start).count();

    std::ostringstream oss;
    oss << "{\"ok\":true"
        << ",\"promptTokens\":" << n_prompt_tokens
        << ",\"generatedTokens\":" << generated
        << ",\"prefillMs\":" << prefill_ms
        << ",\"decodeMs\":" << decode_ms
        << ",\"totalMs\":" << total_ms
        << ",\"cancelled\":" << (g_cancel_flag.load() ? "true" : "false")
        << ",\"backend\":\"ARMv9 KleidiAI + Repack (" << json_escape(g_llm.pinned_cores_desc) << ")\"}";
    return oss.str();
}

} // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_localcore_app_engine_LlamaNative_nativeGetHardwareInfoJson(JNIEnv * env, jclass) {
    ensure_backend();
    long cores = sysconf(_SC_NPROCESSORS_ONLN);
    long rss_kb = read_rss_kb();
    unsigned long hwcap = getauxval(AT_HWCAP);
    unsigned long hwcap2 = getauxval(AT_HWCAP2);

    std::vector<std::string> isa;
#if defined(__aarch64__)
    if (hwcap & (1UL << 1)) isa.emplace_back("NEON");
    if (hwcap & (1UL << 9)) isa.emplace_back("FP16");
    if (hwcap & (1UL << 20)) isa.emplace_back("DotProd");
    if (hwcap2 & (1UL << 1)) isa.emplace_back("SVE2");
    if (hwcap2 & (1UL << 13)) isa.emplace_back("I8MM");
    if (hwcap2 & (1UL << 14)) isa.emplace_back("BF16");
    if (hwcap2 & (1UL << 18)) isa.emplace_back("MTE");
    if (hwcap2 & (1UL << 23)) isa.emplace_back("SME");
#endif

    std::string kleidiai_summary;
    {
        std::lock_guard<std::mutex> lg(g_log_mutex);
        for (size_t i = 0; i < g_kleidiai_logs.size(); ++i) {
            if (i > 0) kleidiai_summary += " | ";
            kleidiai_summary += g_kleidiai_logs[i];
        }
    }
    if (kleidiai_summary.empty()) {
        kleidiai_summary = "KleidiAI v1.32.0 compiled (activates on model load)";
    }

    std::ostringstream oss;
    oss << "{\"cores\":" << cores
        << ",\"rssMb\":" << (rss_kb / 1024)
        << ",\"vulkanCompiled\":false"
        << ",\"kleidiaiCompiled\":true"
        << ",\"cpuBackend\":\"ARMv9 KleidiAI v1.32 (SME/I8MM/BF16)\""
        << ",\"kleidiaiStatus\":\"" << json_escape(kleidiai_summary) << "\""
        << ",\"pinnedCores\":\"" << json_escape(g_llm.pinned_cores_desc) << "\""
        << ",\"llmLoaded\":" << (g_llm.ctx != nullptr ? "true" : "false")
        << ",\"visionLoaded\":" << (g_llm.mtmd != nullptr ? "true" : "false")
        << ",\"embedLoaded\":" << (g_embed.ctx != nullptr ? "true" : "false")
        << ",\"isa\":[";
    for (size_t i = 0; i < isa.size(); ++i) {
        if (i > 0) oss << ",";
        oss << "\"" << isa[i] << "\"";
    }
    oss << "]}";
    return env->NewStringUTF(oss.str().c_str());
}

JNIEXPORT jstring JNICALL
Java_com_localcore_app_engine_LlamaNative_nativeLoadLlm(
    JNIEnv * env,
    jclass,
    jstring jmodel_path,
    jstring jmmproj_path,
    jint n_ctx,
    jint n_threads,
    jboolean quantized_kv,
    jboolean pin_big_cores
) {
    ensure_backend();
    std::lock_guard<std::mutex> lock(g_llm_mutex);

    const std::string model_path = jstring_to_std(env, jmodel_path);
    const std::string mmproj_path = jstring_to_std(env, jmmproj_path);
    const bool pin_big = static_cast<bool>(pin_big_cores);

    if (g_llm.ctx && g_llm.model_path == model_path &&
        g_llm.mmproj_path == mmproj_path &&
        g_llm.n_ctx == n_ctx &&
        g_llm.n_threads == n_threads &&
        g_llm.quantized_kv == static_cast<bool>(quantized_kv) &&
        g_llm.pin_big_cores == pin_big) {
        return env->NewStringUTF("{\"ok\":true,\"reused\":true}");
    }

    g_llm.reset();
    const auto t0 = std::chrono::steady_clock::now();

    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = 0;
    mparams.use_extra_bufts = true; // Enables KleidiAI & ARM weight repacking (Q4_0 / Q4_K_M / Q8_0)

    llama_model * model = llama_model_load_from_file(model_path.c_str(), mparams);
    if (!model) {
        return env->NewStringUTF("{\"ok\":false,\"error\":\"Failed to load GGUF model file\"}");
    }

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = static_cast<uint32_t>(std::max(512, n_ctx));
    cparams.n_batch = 1024;
    cparams.n_ubatch = 512;
    cparams.n_threads = std::max(1, n_threads);
    cparams.n_threads_batch = std::max(1, n_threads);
    cparams.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_AUTO;
    if (quantized_kv) {
        cparams.type_k = GGML_TYPE_Q8_0;
        cparams.type_v = GGML_TYPE_Q8_0;
    }
    cparams.abort_callback = abort_cb;
    cparams.abort_callback_data = nullptr;

    llama_context * ctx = llama_init_from_model(model, cparams);
    if (!ctx) {
        llama_model_free(model);
        return env->NewStringUTF("{\"ok\":false,\"error\":\"Failed to allocate llama_context (out of memory?)\"}");
    }

    std::string mask_desc;
    ggml_threadpool_t tp = create_tuned_threadpool(cparams.n_threads, pin_big, mask_desc);
    if (tp) {
        llama_attach_threadpool(ctx, tp, tp);
    }

    mtmd_context * mtmd = nullptr;
    std::string vision_note;
    if (!mmproj_path.empty()) {
        mtmd_context_params vparams = mtmd_context_params_default();
        vparams.use_gpu = false;
        vparams.n_threads = std::max(1, n_threads);
        vparams.warmup = false;
        mtmd = mtmd_init_from_file(mmproj_path.c_str(), model, vparams);
        if (!mtmd) {
            vision_note = "Warning: failed to load mmproj vision projector";
            LOGE("%s: %s", vision_note.c_str(), mmproj_path.c_str());
        }
    }

    g_llm.model = model;
    g_llm.ctx = ctx;
    g_llm.mtmd = mtmd;
    g_llm.threadpool = tp;
    g_llm.model_path = model_path;
    g_llm.mmproj_path = mtmd ? mmproj_path : "";
    g_llm.pinned_cores_desc = mask_desc;
    g_llm.n_ctx = n_ctx;
    g_llm.n_threads = n_threads;
    g_llm.quantized_kv = static_cast<bool>(quantized_kv);
    g_llm.pin_big_cores = pin_big;

    const long long load_ms = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now() - t0).count();

    std::ostringstream oss;
    oss << "{\"ok\":true,\"reused\":false,\"loadMs\":" << load_ms
        << ",\"nCtx\":" << llama_n_ctx(ctx)
        << ",\"pinnedCores\":\"" << json_escape(mask_desc) << "\""
        << ",\"visionReady\":" << (mtmd != nullptr && mtmd_support_vision(mtmd) ? "true" : "false")
        << ",\"note\":\"" << json_escape(vision_note) << "\"}";
    return env->NewStringUTF(oss.str().c_str());
}

JNIEXPORT void JNICALL
Java_com_localcore_app_engine_LlamaNative_nativeUnloadLlm(JNIEnv *, jclass) {
    std::lock_guard<std::mutex> lock(g_llm_mutex);
    g_llm.reset();
}

JNIEXPORT void JNICALL
Java_com_localcore_app_engine_LlamaNative_nativeCancel(JNIEnv *, jclass) {
    g_cancel_flag.store(true, std::memory_order_relaxed);
}

JNIEXPORT jstring JNICALL
Java_com_localcore_app_engine_LlamaNative_nativeGenerateChat(
    JNIEnv * env,
    jclass,
    jobjectArray jroles,
    jobjectArray jcontents,
    jint max_tokens,
    jfloat temperature,
    jfloat top_p,
    jfloat repeat_penalty,
    jboolean json_grammar,
    jobject callback
) {
    std::lock_guard<std::mutex> lock(g_llm_mutex);
    if (!g_llm.ctx || !g_llm.model) {
        return env->NewStringUTF("{\"ok\":false,\"error\":\"No LLM model is loaded\"}");
    }
    ThreadpoolResumeGuard tp_guard(g_llm.threadpool);

    g_cancel_flag.store(false, std::memory_order_relaxed);
    const auto total_start = std::chrono::steady_clock::now();

    jsize n_msgs = env->GetArrayLength(jroles);
    std::vector<std::string> roles;
    std::vector<std::string> contents;
    roles.reserve(static_cast<size_t>(n_msgs));
    contents.reserve(static_cast<size_t>(n_msgs));
    for (jsize i = 0; i < n_msgs; ++i) {
        auto jr = static_cast<jstring>(env->GetObjectArrayElement(jroles, i));
        auto jc = static_cast<jstring>(env->GetObjectArrayElement(jcontents, i));
        roles.push_back(jstring_to_std(env, jr));
        contents.push_back(jstring_to_std(env, jc));
        if (jr) env->DeleteLocalRef(jr);
        if (jc) env->DeleteLocalRef(jc);
    }

    const std::string prompt = build_chat_prompt(g_llm.model, roles, contents);
    const llama_vocab * vocab = llama_model_get_vocab(g_llm.model);

    int32_t n_prompt = -llama_tokenize(vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()), nullptr, 0, true, true);
    if (n_prompt <= 0) {
        return env->NewStringUTF("{\"ok\":false,\"error\":\"Failed to tokenize prompt\"}");
    }
    const int32_t max_prompt = static_cast<int32_t>(llama_n_ctx(g_llm.ctx)) - 64;
    std::vector<llama_token> tokens(static_cast<size_t>(n_prompt));
    llama_tokenize(vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()), tokens.data(), n_prompt, true, true);
    if (static_cast<int32_t>(tokens.size()) > max_prompt && max_prompt > 64) {
        tokens.erase(tokens.begin(), tokens.end() - max_prompt);
    }

    llama_memory_clear(llama_get_memory(g_llm.ctx), true);

    const auto prefill_start = std::chrono::steady_clock::now();
    const int32_t chunk_size = 1024;
    for (size_t pos = 0; pos < tokens.size(); pos += static_cast<size_t>(chunk_size)) {
        if (g_cancel_flag.load(std::memory_order_relaxed)) {
            return env->NewStringUTF("{\"ok\":true,\"cancelled\":true,\"promptTokens\":0,\"generatedTokens\":0}");
        }
        int32_t cur = static_cast<int32_t>(std::min<size_t>(chunk_size, tokens.size() - pos));
        llama_batch batch = llama_batch_get_one(tokens.data() + pos, cur);
        if (llama_decode(g_llm.ctx, batch) != 0) {
            return env->NewStringUTF("{\"ok\":false,\"error\":\"Prompt prefill failed (context limit or aborted)\"}");
        }
    }
    const long long prefill_ms = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now() - prefill_start).count();

    jmethodID on_token_mid = nullptr;
    if (callback) {
        jclass cls = env->GetObjectClass(callback);
        on_token_mid = env->GetMethodID(cls, "onToken", "(Ljava/lang/String;)V");
        env->DeleteLocalRef(cls);
    }

    llama_sampler * smpl = create_sampler_chain(
        vocab, temperature, top_p, repeat_penalty, static_cast<bool>(json_grammar));

    std::string metrics = run_decode_loop(
        env, callback, on_token_mid, g_llm.ctx, vocab, smpl,
        std::max(1, max_tokens), static_cast<int>(tokens.size()), prefill_ms, total_start);

    llama_sampler_free(smpl);
    return env->NewStringUTF(metrics.c_str());
}

JNIEXPORT jstring JNICALL
Java_com_localcore_app_engine_LlamaNative_nativeDescribeImage(
    JNIEnv * env,
    jclass,
    jstring jimage_path,
    jstring jprompt,
    jint max_tokens,
    jfloat temperature,
    jobject callback
) {
    std::lock_guard<std::mutex> lock(g_llm_mutex);
    if (!g_llm.ctx || !g_llm.model) {
        return env->NewStringUTF("{\"ok\":false,\"error\":\"No LLM model is loaded\"}");
    }
    if (!g_llm.mtmd || !mtmd_support_vision(g_llm.mtmd)) {
        return env->NewStringUTF("{\"ok\":false,\"error\":\"No vision projector (mmproj) is loaded with this LLM\"}");
    }
    ThreadpoolResumeGuard tp_guard(g_llm.threadpool);

    g_cancel_flag.store(false, std::memory_order_relaxed);
    const auto total_start = std::chrono::steady_clock::now();

    const std::string img_path = jstring_to_std(env, jimage_path);
    const std::string user_prompt = jstring_to_std(env, jprompt);

    auto init_opt = mtmd_helper_init_opt_default();
    auto bmp_wrap = mtmd_helper_bitmap_init_from_file(g_llm.mtmd, img_path.c_str(), false, init_opt);
    if (!bmp_wrap.bitmap) {
        return env->NewStringUTF("{\"ok\":false,\"error\":\"Could not decode image file\"}");
    }

    const char * marker = mtmd_default_marker();
    std::vector<std::string> roles = {"user"};
    std::vector<std::string> contents = {std::string(marker) + "\n" + user_prompt};
    std::string formatted = build_chat_prompt(g_llm.model, roles, contents);

    mtmd_input_text text_in{};
    text_in.text = formatted.c_str();
    text_in.add_special = true;
    text_in.parse_special = true;

    mtmd_input_chunks * chunks = mtmd_input_chunks_init();
    const mtmd_bitmap * bmp_ptr = bmp_wrap.bitmap;
    int32_t tok_rc = mtmd_tokenize(g_llm.mtmd, chunks, &text_in, &bmp_ptr, 1);
    if (tok_rc != 0) {
        mtmd_input_chunks_free(chunks);
        mtmd_bitmap_free(bmp_wrap.bitmap);
        return env->NewStringUTF("{\"ok\":false,\"error\":\"Multimodal tokenization failed\"}");
    }

    llama_memory_clear(llama_get_memory(g_llm.ctx), true);
    const auto prefill_start = std::chrono::steady_clock::now();
    llama_pos new_n_past = 0;
    int32_t eval_rc = mtmd_helper_eval_chunks(
        g_llm.mtmd, g_llm.ctx, chunks, 0, 0, 512, true, &new_n_past);
    const size_t n_prompt_tokens = mtmd_helper_get_n_tokens(chunks);

    mtmd_input_chunks_free(chunks);
    mtmd_bitmap_free(bmp_wrap.bitmap);

    if (eval_rc != 0) {
        return env->NewStringUTF("{\"ok\":false,\"error\":\"Vision encoding / prefill failed\"}");
    }
    const long long prefill_ms = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now() - prefill_start).count();

    jmethodID on_token_mid = nullptr;
    if (callback) {
        jclass cls = env->GetObjectClass(callback);
        on_token_mid = env->GetMethodID(cls, "onToken", "(Ljava/lang/String;)V");
        env->DeleteLocalRef(cls);
    }

    const llama_vocab * vocab = llama_model_get_vocab(g_llm.model);
    llama_sampler * smpl = create_sampler_chain(vocab, temperature, 0.9f, 1.05f, false);
    std::string metrics = run_decode_loop(
        env, callback, on_token_mid, g_llm.ctx, vocab, smpl,
        std::max(1, max_tokens), static_cast<int>(n_prompt_tokens), prefill_ms, total_start);
    llama_sampler_free(smpl);
    return env->NewStringUTF(metrics.c_str());
}

JNIEXPORT jstring JNICALL
Java_com_localcore_app_engine_LlamaNative_nativeLoadEmbed(
    JNIEnv * env,
    jclass,
    jstring jmodel_path,
    jint n_threads
) {
    ensure_backend();
    std::lock_guard<std::mutex> lock(g_embed_mutex);

    const std::string model_path = jstring_to_std(env, jmodel_path);
    if (g_embed.ctx && g_embed.model_path == model_path && g_embed.n_threads == n_threads) {
        int dims = llama_model_n_embd(g_embed.model);
        std::ostringstream oss;
        oss << "{\"ok\":true,\"reused\":true,\"dims\":" << dims << "}";
        return env->NewStringUTF(oss.str().c_str());
    }

    g_embed.reset();

    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = 0;
    mparams.use_extra_bufts = true;

    llama_model * model = llama_model_load_from_file(model_path.c_str(), mparams);
    if (!model) {
        return env->NewStringUTF("{\"ok\":false,\"error\":\"Failed to load embedding GGUF model\"}");
    }

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = 512;
    cparams.n_batch = 512;
    cparams.n_ubatch = 512;
    cparams.n_threads = std::max(1, n_threads);
    cparams.n_threads_batch = std::max(1, n_threads);
    cparams.embeddings = true;
    cparams.pooling_type = LLAMA_POOLING_TYPE_MEAN;

    llama_context * ctx = llama_init_from_model(model, cparams);
    if (!ctx) {
        llama_model_free(model);
        return env->NewStringUTF("{\"ok\":false,\"error\":\"Failed to allocate embedding context\"}");
    }

    g_embed.model = model;
    g_embed.ctx = ctx;
    g_embed.model_path = model_path;
    g_embed.n_threads = n_threads;

    int dims = llama_model_n_embd(model);
    std::ostringstream oss;
    oss << "{\"ok\":true,\"reused\":false,\"dims\":" << dims << "}";
    return env->NewStringUTF(oss.str().c_str());
}

JNIEXPORT void JNICALL
Java_com_localcore_app_engine_LlamaNative_nativeUnloadEmbed(JNIEnv *, jclass) {
    std::lock_guard<std::mutex> lock(g_embed_mutex);
    g_embed.reset();
}

JNIEXPORT jfloatArray JNICALL
Java_com_localcore_app_engine_LlamaNative_nativeEmbedSingle(
    JNIEnv * env,
    jclass,
    jstring jtext
) {
    std::lock_guard<std::mutex> lock(g_embed_mutex);
    if (!g_embed.ctx || !g_embed.model) return nullptr;

    const std::string text = jstring_to_std(env, jtext);
    const llama_vocab * vocab = llama_model_get_vocab(g_embed.model);
    const int dims = llama_model_n_embd(g_embed.model);

    int32_t n_tok = -llama_tokenize(vocab, text.c_str(), static_cast<int32_t>(text.size()), nullptr, 0, true, false);
    if (n_tok <= 0) return nullptr;

    const int32_t max_len = static_cast<int32_t>(llama_n_ctx(g_embed.ctx));
    std::vector<llama_token> tokens(static_cast<size_t>(n_tok));
    llama_tokenize(vocab, text.c_str(), static_cast<int32_t>(text.size()), tokens.data(), n_tok, true, false);
    if (static_cast<int32_t>(tokens.size()) > max_len) {
        tokens.resize(static_cast<size_t>(max_len));
    }

    llama_memory_clear(llama_get_memory(g_embed.ctx), true);
    llama_batch batch = llama_batch_get_one(tokens.data(), static_cast<int32_t>(tokens.size()));
    int rc = llama_model_has_encoder(g_embed.model) && !llama_model_has_decoder(g_embed.model)
        ? llama_encode(g_embed.ctx, batch)
        : llama_decode(g_embed.ctx, batch);
    if (rc != 0) return nullptr;

    const float * raw = llama_get_embeddings_seq(g_embed.ctx, 0);
    if (!raw) raw = llama_get_embeddings_ith(g_embed.ctx, -1);
    if (!raw) raw = llama_get_embeddings(g_embed.ctx);
    if (!raw) return nullptr;

    double sum_sq = 0.0;
    for (int i = 0; i < dims; ++i) sum_sq += static_cast<double>(raw[i]) * static_cast<double>(raw[i]);
    double norm = std::sqrt(sum_sq);

    std::vector<float> out(static_cast<size_t>(dims));
    for (int i = 0; i < dims; ++i) {
        out[static_cast<size_t>(i)] = (norm > 1e-12) ? static_cast<float>(raw[i] / norm) : raw[i];
    }

    jfloatArray arr = env->NewFloatArray(dims);
    if (arr) env->SetFloatArrayRegion(arr, 0, dims, out.data());
    return arr;
}

} // extern "C"
