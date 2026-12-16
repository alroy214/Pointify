#include <jni.h>

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <sys/stat.h>

#include "stable-diffusion.h"

namespace {
constexpr int kSide = 256;
constexpr int kBytes = kSide * kSide * 3;
constexpr long long kModelBytes = 1847909248LL;

std::mutex state_lock;
jlong active_token = 0;
jlong cancelled_through = 0;
sd_ctx_t* active_context = nullptr;

struct Generation {
    bool entered = false;
    explicit Generation(jlong token) {
        const std::lock_guard<std::mutex> guard(state_lock);
        if (active_token == 0 && token > cancelled_through) {
            active_token = token;
            entered = true;
        }
    }
    bool publish(sd_ctx_t* context) const {
        const std::lock_guard<std::mutex> guard(state_lock);
        if (active_token <= cancelled_through) return false;
        active_context = context;
        return true;
    }
    ~Generation() {
        if (entered) {
            const std::lock_guard<std::mutex> guard(state_lock);
            active_context = nullptr;
            active_token = 0;
        }
    }
};

struct ContextDeleter {
    void operator()(sd_ctx_t* p) const {
        {
            const std::lock_guard<std::mutex> guard(state_lock);
            active_context = nullptr;
        }
        sd_ctx_free(p);
    }
};

std::string read_bytes(JNIEnv* env, jbyteArray data, int cap) {
    if (!data) return {};
    const auto len = env->GetArrayLength(data);
    if (len < 1 || len > cap) return {};
    std::string output(static_cast<size_t>(len), '\0');
    env->GetByteArrayRegion(data, 0, len, reinterpret_cast<jbyte*>(output.data()));
    if (env->ExceptionCheck() || output.find('\0') != std::string::npos) return {};
    return output;
}

bool allow_model_only(const char* path, sd_dgl_file_access_t access, void* state) {
    return path != nullptr && access != SD_DGL_FILE_WRITE &&
           *static_cast<const std::string*>(state) == path;
}

void drop_logs(enum sd_log_level_t, const char*, void*) {}
}  // namespace

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_alroy_pointify_designer_offline_SdTurboCpu_generateRgbNative(JNIEnv* env, jobject,
                                                                     jlong token, jbyteArray model,
                                                                     jbyteArray prompt, jlong seed) {
    const auto model_path = read_bytes(env, model, 4096);
    const auto description = read_bytes(env, prompt, 1200);
    struct stat st {};
    if (model_path.empty() || model_path[0] != '/' || description.empty() ||
        lstat(model_path.c_str(), &st) != 0 || !S_ISREG(st.st_mode) || st.st_size != kModelBytes) {
        return nullptr;
    }

    const Generation generation(token);
    if (!generation.entered) return nullptr;
    sd_set_log_callback(drop_logs, nullptr, false);

    const std::unique_ptr<sd_opt_t, decltype(&sd_opt_free)> config(sd_ctx_opt_create(), sd_opt_free);
    const std::unique_ptr<sd_opt_t, decltype(&sd_opt_free)> params(sd_img_gen_opt_create(), sd_opt_free);
    if (!config || !params ||
        sd_opt_set_string(config.get(), "model_path", model_path.c_str()) != SD_STATUS_OK ||
        sd_opt_set_string(config.get(), "backend", "cpu") != SD_STATUS_OK ||
        sd_opt_set_int(config.get(), "n_threads", 4) != SD_STATUS_OK ||
        sd_opt_set_string(params.get(), "prompt", description.c_str()) != SD_STATUS_OK ||
        sd_opt_set_int(params.get(), "width", kSide) != SD_STATUS_OK ||
        sd_opt_set_int(params.get(), "height", kSide) != SD_STATUS_OK ||
        sd_opt_set_int(params.get(), "batch_count", 1) != SD_STATUS_OK ||
        sd_opt_set_int(params.get(), "sample.steps", 4) != SD_STATUS_OK ||
        sd_opt_set_int(params.get(), "seed", seed) != SD_STATUS_OK ||
        sd_opt_set_float(params.get(), "sample.guidance.txt_cfg", 1.0) != SD_STATUS_OK ||
        sd_opt_set_string(params.get(), "sample.method", "euler_a") != SD_STATUS_OK) {
        return nullptr;
    }
    auto allowed_path = model_path;
    sd_ctx_t* raw = nullptr;
    if (sd_ctx_create(config.get(), &raw) != SD_STATUS_OK) return nullptr;
    const std::unique_ptr<sd_ctx_t, ContextDeleter> ctx(raw);
    if (sd_ctx_set_file_access_callback(ctx.get(), allow_model_only, &allowed_path) != SD_STATUS_OK ||
        !generation.publish(ctx.get())) return nullptr;

    sd_result_t* raw_result = nullptr;
    if (sd_generate_image(ctx.get(), params.get(), &raw_result) != SD_STATUS_OK) return nullptr;
    const std::unique_ptr<sd_result_t, decltype(&sd_result_free)> result(raw_result, sd_result_free);
    if (sd_result_get_image_count(result.get()) != 1) return nullptr;
    const auto* image = sd_result_get_image(result.get(), 0);
    if (!image || sd_tensor_type(image) != SD_TENSOR_U8 || sd_tensor_rank(image) != 3 ||
        sd_tensor_dim(image, 0) != 3 || sd_tensor_dim(image, 1) != kSide ||
        sd_tensor_dim(image, 2) != kSide || sd_tensor_byte_size(image) != kBytes) return nullptr;
    jbyteArray output = env->NewByteArray(kBytes);
    if (output) {
        env->SetByteArrayRegion(output, 0, kBytes,
                                static_cast<const jbyte*>(sd_tensor_data(image)));
    }
    return output;
}

extern "C" JNIEXPORT void JNICALL
Java_com_alroy_pointify_designer_offline_SdTurboCpu_cancelNative(JNIEnv*, jobject, jlong token) {
    const std::lock_guard<std::mutex> guard(state_lock);
    cancelled_through = std::max(cancelled_through, token);
    if (active_token == token && active_context) sd_cancel_generation(active_context, SD_CANCEL_ALL);
}
