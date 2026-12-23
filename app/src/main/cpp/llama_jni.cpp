#include <jni.h>
#include <string>
#include <vector>
#include <cstring>
#include <android/log.h>
#include "llama.h"
#include "ggml-backend.h"
#include "jni_utf8.h"

using agora::jni::read_java_path;
using agora::jni::read_java_string;

#define LOG_TAG "LlamaEngine"
#ifndef NDEBUG
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#else
#define LOGD(...) ((void)0)
#define LOGE(...) ((void)0)
#endif

struct LlamaHandle {
    llama_model * model   = nullptr;
    llama_context * ctx   = nullptr;
    const llama_vocab * vocab = nullptr;
    int32_t n_embd        = 0;
    bool is_encoder       = false;
    bool use_last         = false;
};

static constexpr size_t MAX_TOKENS = 512;
static constexpr jsize MAX_TEXTS = 8;
// Measured: short texts are 1.4 to 2 times as fast together, but longer ones are slower together than alone.
static constexpr size_t SHARED_TOKENS = 200;

/** At most MAX_TOKENS tokens; empty when there is nothing to compute. */
static std::vector<llama_token> tokenize(const LlamaHandle * handle, const std::string & input) {
    if (input.empty()) return {};
    std::vector<llama_token> tokens(input.length() + 32);
    int32_t n_tokens = llama_tokenize(handle->vocab, input.c_str(), input.size(), tokens.data(),
                                      tokens.size(), true, true);
    if (n_tokens < 0) {
        tokens.resize(-n_tokens);
        n_tokens = llama_tokenize(handle->vocab, input.c_str(), input.size(), tokens.data(),
                                  tokens.size(), true, true);
    }
    if (n_tokens <= 0) {
        LOGE("Tokenization returned 0 tokens for text len=%zu", input.size());
        return {};
    }
    tokens.resize(n_tokens);

    // Last-token pooling needs the sequence terminator even after truncation.
    if (handle->use_last) {
        const auto eos = llama_vocab_eos(handle->vocab);
        if (eos != LLAMA_TOKEN_NULL && tokens.back() != eos) tokens.push_back(eos);
    }
    if (tokens.size() > MAX_TOKENS) {
        if (handle->use_last) tokens[MAX_TOKENS - 1] = tokens.back();
        tokens.resize(MAX_TOKENS);
    }
    return tokens;
}

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_newoether_agora_api_LlamaEngine_nativeInitializeBackends(
    JNIEnv * env, jclass /*clazz*/, jstring native_library_dir) {

    if (!native_library_dir) return JNI_FALSE;
    std::string directory;
    if (!read_java_path(env, native_library_dir, directory)) return JNI_FALSE;

    ggml_backend_load_all_from_path(directory.c_str());

    if (!ggml_backend_reg_by_name("CPU")) {
        LOGE("No compatible CPU backend was loaded");
        return JNI_FALSE;
    }
    llama_backend_init();
    return JNI_TRUE;
}

JNIEXPORT jlong JNICALL
Java_com_newoether_agora_api_LlamaEngine_nativeLoadModel(
    JNIEnv * env, jclass /*clazz*/, jstring path, jboolean last_token) {

    std::string path_str;
    if (!read_java_path(env, path, path_str)) return 0;

    LlamaHandle * handle = new LlamaHandle();
    if (!handle) {
        return 0;
    }

    // Load model
    llama_model_params model_params = llama_model_default_params();
    ggml_backend_dev_t cpu_only[] = { nullptr };
    model_params.devices = cpu_only;
    handle->model = llama_model_load_from_file(path_str.c_str(), model_params);

    if (!handle->model) {
        delete handle;
        return 0;
    }

    handle->vocab = llama_model_get_vocab(handle->model);
    handle->use_last = last_token;
    handle->n_embd = llama_model_n_embd_out(handle->model);

    // Existing manually imported models keep their previous pooling policy.
    llama_context_params ctx_params = llama_context_default_params();
    ctx_params.embeddings   = true;
    ctx_params.pooling_type = last_token ? LLAMA_POOLING_TYPE_LAST : LLAMA_POOLING_TYPE_MEAN;
    ctx_params.n_ctx = 512;   // enough for embedding input
    ctx_params.n_batch = 512;
    ctx_params.n_ubatch = 512;
    ctx_params.n_seq_max = MAX_TEXTS;   // short texts share a batch
    ctx_params.kv_unified = true;       // and one long text may still use all of it
    ctx_params.no_perf = false;

    handle->ctx = llama_init_from_model(handle->model, ctx_params);
    if (!handle->ctx) {
        llama_model_free(handle->model);
        delete handle;
        return 0;
    }

    handle->is_encoder = llama_model_has_encoder(handle->model);
    LOGD("Model loaded: n_embd=%d, is_encoder=%d, n_ctx_train=%d",
         handle->n_embd, handle->is_encoder, llama_model_n_ctx_train(handle->model));

    return reinterpret_cast<jlong>(handle);
}

JNIEXPORT void JNICALL
Java_com_newoether_agora_api_LlamaEngine_nativeFreeModel(
    JNIEnv * /*env*/, jclass /*clazz*/, jlong handle_ptr) {

    if (!handle_ptr) return;
    LlamaHandle * handle = reinterpret_cast<LlamaHandle *>(handle_ptr);

    if (handle->ctx)   llama_free(handle->ctx);
    if (handle->model) llama_model_free(handle->model);

    delete handle;
}

/** One vector per text, null for a text that failed. Short texts are computed together, up to MAX_TEXTS at once. */
JNIEXPORT jobjectArray JNICALL
Java_com_newoether_agora_api_LlamaEngine_nativeComputeEmbeddings(
    JNIEnv * env, jclass /*clazz*/, jlong handle_ptr, jobjectArray texts) {

    if (!handle_ptr || !texts) return nullptr;
    LlamaHandle * handle = reinterpret_cast<LlamaHandle *>(handle_ptr);
    if (!handle->ctx || !handle->model) return nullptr;

    const jsize count = env->GetArrayLength(texts);
    jclass vector_class = env->FindClass("[F");
    if (!vector_class) return nullptr;
    jobjectArray results = env->NewObjectArray(count, vector_class, nullptr);
    if (!results) return nullptr;

    std::vector<std::vector<llama_token>> inputs(count);
    for (jsize i = 0; i < count; i++) {
        auto text = static_cast<jstring>(env->GetObjectArrayElement(texts, i));
        if (!text) continue;
        std::string input;
        const bool read = read_java_string(env, text, input);
        env->DeleteLocalRef(text);
        if (!read) return nullptr;
        inputs[i] = tokenize(handle, input);
    }

    for (jsize first = 0; first < count;) {
        // The next text, and more while the batch stays small.
        size_t total = 0;
        jsize next = first;
        while (next < count && next - first < MAX_TEXTS &&
               (total == 0 || total + inputs[next].size() <= SHARED_TOKENS)) {
            total += inputs[next++].size();
        }
        if (total == 0) {
            first = next;
            continue;
        }

        // Every text is a sequence of its own with positions from zero, so what an earlier batch left behind
        // must go before encode/decode.
        llama_memory_clear(llama_get_memory(handle->ctx), true);
        llama_batch batch = llama_batch_init(static_cast<int32_t>(total), 0, 1);
        for (jsize i = first; i < next; i++) {
            for (size_t k = 0; k < inputs[i].size(); k++) {
                const int32_t at = batch.n_tokens++;
                batch.token[at]     = inputs[i][k];
                batch.pos[at]       = static_cast<llama_pos>(k);
                batch.n_seq_id[at]  = 1;
                batch.seq_id[at][0] = i - first;
                batch.logits[at]    = 1;
            }
        }
        const int32_t ret = handle->is_encoder ? llama_encode(handle->ctx, batch) : llama_decode(handle->ctx, batch);
        llama_batch_free(batch);
        if (ret != 0) LOGE("llama_encode/decode returned error code %d", ret);

        for (jsize i = first; ret == 0 && i < next; i++) {
            if (inputs[i].empty()) continue;
            // Mean or last-token pooling is done by llama.cpp.
            const float * embd = llama_get_embeddings_seq(handle->ctx, i - first);
            if (!embd) {
                LOGE("llama_get_embeddings_seq returned null");
                continue;
            }
            jfloatArray vector = env->NewFloatArray(handle->n_embd);
            if (!vector) return nullptr;
            env->SetFloatArrayRegion(vector, 0, handle->n_embd, embd);
            env->SetObjectArrayElement(results, i, vector);
            env->DeleteLocalRef(vector);
        }
        first = next;
    }
    return results;
}

JNIEXPORT jint JNICALL
Java_com_newoether_agora_api_LlamaEngine_nativeGetEmbeddingDim(
    JNIEnv * /*env*/, jclass /*clazz*/, jlong handle_ptr) {

    if (!handle_ptr) return 0;
    LlamaHandle * handle = reinterpret_cast<LlamaHandle *>(handle_ptr);
    return handle->n_embd;
}

} // extern "C"
