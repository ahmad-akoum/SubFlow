#include "sentencepiece_processor.h"

#include <jni.h>
#include <memory>
#include <string>
#include <vector>

namespace {
std::string bytes(JNIEnv *env, jbyteArray value) {
    if (!value) return {};
    std::string result(env->GetArrayLength(value), '\0');
    env->GetByteArrayRegion(value, 0, result.size(), reinterpret_cast<jbyte *>(result.data()));
    return result;
}

jbyteArray byte_array(JNIEnv *env, const std::string &value) {
    auto result = env->NewByteArray(value.size());
    if (result) env->SetByteArrayRegion(result, 0, value.size(), reinterpret_cast<const jbyte *>(value.data()));
    return result;
}
}

extern "C" JNIEXPORT jlong JNICALL
Java_dev_subflow_app_NativeTokenizer_open(JNIEnv *env, jobject, jbyteArray path) {
    try {
        auto model = std::make_unique<sentencepiece::SentencePieceProcessor>();
        if (!model->Load(bytes(env, path)).ok()) return 0;
        return reinterpret_cast<jlong>(model.release());
    } catch (...) {
        return 0;
    }
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_dev_subflow_app_NativeTokenizer_encode(JNIEnv *env, jobject, jlong handle, jbyteArray input) {
    try {
        auto *model = reinterpret_cast<sentencepiece::SentencePieceProcessor *>(handle);
        std::vector<std::string> pieces;
        if (!model->Encode(bytes(env, input), &pieces).ok()) return nullptr;
        const auto array_type = env->FindClass("[B");
        if (!array_type) return nullptr;
        auto result = env->NewObjectArray(pieces.size(), array_type, nullptr);
        if (!result) return nullptr;
        for (size_t i = 0; i < pieces.size(); ++i) {
            auto piece = byte_array(env, pieces[i]);
            if (!piece) return nullptr;
            env->SetObjectArrayElement(result, i, piece);
            env->DeleteLocalRef(piece);
            if (env->ExceptionCheck()) return nullptr;
        }
        return result;
    } catch (...) {
        return nullptr;
    }
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_dev_subflow_app_NativeTokenizer_decode(JNIEnv *env, jobject, jlong handle, jobjectArray input) {
    try {
        auto *model = reinterpret_cast<sentencepiece::SentencePieceProcessor *>(handle);
        std::vector<std::string> pieces;
        const jsize n = env->GetArrayLength(input);
        pieces.reserve(n);
        for (jsize i = 0; i < n; ++i) {
            auto value = static_cast<jbyteArray>(env->GetObjectArrayElement(input, i));
            pieces.push_back(bytes(env, value));
            env->DeleteLocalRef(value);
            if (env->ExceptionCheck()) return nullptr;
        }
        std::string output;
        if (!model->Decode(pieces, &output).ok()) return nullptr;
        return byte_array(env, output);
    } catch (...) {
        return nullptr;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_dev_subflow_app_NativeTokenizer_close(JNIEnv *, jobject, jlong handle) {
    delete reinterpret_cast<sentencepiece::SentencePieceProcessor *>(handle);
}
