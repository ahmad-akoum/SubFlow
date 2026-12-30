#include "whisper.h"

#include <android/log.h>
#include <jni.h>
#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <memory>
#include <string>
#include <vector>

namespace {
using Clock = std::chrono::steady_clock;
using Context = std::unique_ptr<whisper_context, decltype(&whisper_free)>;

struct Engine {
    Context context{nullptr, whisper_free};
    std::atomic<bool> cancelled{false};
    Clock::time_point deadline;
    std::atomic<bool> timed_out{false};
    std::vector<float> audio;
};

std::string utf8(JNIEnv *env, jstring value) {
    if (!value) return {};
    const char *bytes = env->GetStringUTFChars(value, nullptr);
    if (!bytes) return {};
    struct Release {
        JNIEnv *env;
        jstring value;
        const char *bytes;
        ~Release() { env->ReleaseStringUTFChars(value, bytes); }
    } release{env, value, bytes};
    return bytes;
}

jstring java_string(JNIEnv *env, const std::string &value) {
    auto bytes = env->NewByteArray(static_cast<jsize>(value.size()));
    if (!bytes) return nullptr;
    env->SetByteArrayRegion(bytes, 0, static_cast<jsize>(value.size()), reinterpret_cast<const jbyte *>(value.data()));
    if (env->ExceptionCheck()) return nullptr;
    auto type = env->FindClass("java/lang/String");
    if (!type) return nullptr;
    auto constructor = env->GetMethodID(type, "<init>", "([BLjava/lang/String;)V");
    if (!constructor) return nullptr;
    auto encoding = env->NewStringUTF("UTF-8");
    return encoding ? static_cast<jstring>(env->NewObject(type, constructor, bytes, encoding)) : nullptr;
}

bool copy_audio(JNIEnv *env, jshortArray pcm, int count, std::vector<float> &audio) {
    audio.resize(count);
    auto *samples = env->GetShortArrayElements(pcm, nullptr);
    if (!samples) return false;
    std::transform(samples, samples + count, audio.begin(), [](jshort sample) { return sample / 32768.0f; });
    env->ReleaseShortArrayElements(pcm, samples, JNI_ABORT);
    return true;
}

bool should_abort(void *data) {
    auto &engine = *static_cast<Engine *>(data);
    if (engine.cancelled.load(std::memory_order_relaxed)) return true;
    if (Clock::now() < engine.deadline) return false;
    engine.timed_out.store(true, std::memory_order_relaxed);
    return true;
}

void engine_log(ggml_log_level level, const char *message, void *) {
    if (level >= GGML_LOG_LEVEL_ERROR) __android_log_write(ANDROID_LOG_ERROR, "SubFlowNative", message);
}
}

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *, void *) {
    whisper_log_set(engine_log, nullptr);
    return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT jobjectArray JNICALL Java_dev_subflow_app_NativeEngine_languages(JNIEnv *env, jobject) {
    const int count = whisper_lang_max_id() + 1;
    auto type = env->FindClass("java/lang/String");
    if (!type) return nullptr;
    auto result = env->NewObjectArray(count, type, nullptr);
    if (!result) return nullptr;
    for (int i = 0; i < count; ++i) {
        auto language = env->NewStringUTF(whisper_lang_str(i));
        if (!language) return nullptr;
        env->SetObjectArrayElement(result, i, language);
        env->DeleteLocalRef(language);
    }
    return result;
}

extern "C" JNIEXPORT jlong JNICALL Java_dev_subflow_app_NativeEngine_open(JNIEnv *env, jobject, jstring path) {
    try {
        const auto file = utf8(env, path);
        if (file.empty()) return 0;
        auto engine = std::make_unique<Engine>();
        auto params = whisper_context_default_params();
        params.use_gpu = false;
        engine->context.reset(whisper_init_from_file_with_params(file.c_str(), params));
        if (!engine->context || !whisper_is_multilingual(engine->context.get())) return 0;
        return reinterpret_cast<jlong>(engine.release());
    } catch (...) {
        return 0;
    }
}

extern "C" JNIEXPORT jstring JNICALL Java_dev_subflow_app_NativeEngine_translate(
        JNIEnv *env, jobject, jlong handle, jshortArray pcm, jstring language, jboolean final_window) {
    try {
        if (!handle || !pcm) return nullptr;
        const int count = env->GetArrayLength(pcm);
        if (count <= 0 || count > 8 * WHISPER_SAMPLE_RATE) return nullptr;
        auto &engine = *reinterpret_cast<Engine *>(handle);
        engine.timed_out.store(false, std::memory_order_relaxed);
        if (engine.cancelled.load(std::memory_order_relaxed) || !copy_audio(env, pcm, count, engine.audio)) return nullptr;
        const std::string source = utf8(env, language);
        if (source.empty() || (source != "auto" && whisper_lang_id(source.c_str()) < 0)) return nullptr;
        if (source == "ar") return java_string(env, "");
        auto params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
        params.n_threads = 4;
        params.language = source.c_str();
        params.translate = true;
        params.no_context = true;
        params.temperature_inc = 0;
        params.max_tokens = final_window ? 64 : 48;
        params.audio_ctx = std::min(whisper_n_audio_ctx(engine.context.get()), std::max(100, (count + 319) / 320 + 50));
        params.print_progress = false;
        params.print_realtime = false;
        params.print_timestamps = false;
        params.suppress_nst = true;
        params.abort_callback = should_abort;
        params.abort_callback_user_data = &engine;
        engine.deadline = Clock::now() + std::chrono::milliseconds(final_window ? 3200 : 2400);
        if (whisper_full(engine.context.get(), params, engine.audio.data(), count) != 0) return nullptr;
        if (whisper_full_lang_id(engine.context.get()) == whisper_lang_id("ar")) {
            return java_string(env, "");
        }
        std::string output;
        for (int i = 0; i < whisper_full_n_segments(engine.context.get()); ++i) {
            if (whisper_full_get_segment_no_speech_prob(engine.context.get(), i) > 0.75f) continue;
            output += whisper_full_get_segment_text(engine.context.get(), i);
        }
        return java_string(env, output);
    } catch (...) {
        return nullptr;
    }
}

extern "C" JNIEXPORT jboolean JNICALL Java_dev_subflow_app_NativeEngine_timedOut(JNIEnv *, jobject, jlong handle) {
    return handle && reinterpret_cast<Engine *>(handle)->timed_out.load(std::memory_order_relaxed);
}

extern "C" JNIEXPORT void JNICALL Java_dev_subflow_app_NativeEngine_cancel(JNIEnv *, jobject, jlong handle) {
    if (handle) reinterpret_cast<Engine *>(handle)->cancelled.store(true, std::memory_order_relaxed);
}

extern "C" JNIEXPORT void JNICALL Java_dev_subflow_app_NativeEngine_close(JNIEnv *, jobject, jlong handle) {
    delete reinterpret_cast<Engine *>(handle);
}

extern "C" JNIEXPORT jlong JNICALL Java_dev_subflow_app_NativeEngine_openVad(JNIEnv *env, jobject, jstring path) {
    try {
        const auto file = utf8(env, path);
        if (file.empty()) return 0;
        auto params = whisper_vad_default_context_params();
        params.n_threads = 1;
        params.use_gpu = false;
        return reinterpret_cast<jlong>(whisper_vad_init_from_file_with_params(file.c_str(), params));
    } catch (...) {
        return 0;
    }
}

extern "C" JNIEXPORT jboolean JNICALL Java_dev_subflow_app_NativeEngine_vad(
        JNIEnv *env, jobject, jlong handle, jshortArray pcm, jfloatArray probabilities, jboolean reset_state) {
    try {
        constexpr int frame = 512;
        constexpr int max_frames = 4;
        if (!handle || !pcm || !probabilities) return false;
        const int count = env->GetArrayLength(pcm);
        if (count <= 0 || count > frame * max_frames || count % frame != 0 ||
            env->GetArrayLength(probabilities) != count / frame) return false;
        std::vector<float> audio;
        auto *vad = reinterpret_cast<whisper_vad_context *>(handle);
        if (reset_state) whisper_vad_reset_state(vad);
        if (!copy_audio(env, pcm, count, audio) || !whisper_vad_detect_speech_no_reset(vad, audio.data(), count)) return false;
        if (whisper_vad_n_probs(vad) != count / frame) return false;
        env->SetFloatArrayRegion(probabilities, 0, count / frame, whisper_vad_probs(vad));
        return !env->ExceptionCheck();
    } catch (...) {
        return false;
    }
}

extern "C" JNIEXPORT void JNICALL Java_dev_subflow_app_NativeEngine_closeVad(JNIEnv *, jobject, jlong handle) {
    if (handle) whisper_vad_free(reinterpret_cast<whisper_vad_context *>(handle));
}
