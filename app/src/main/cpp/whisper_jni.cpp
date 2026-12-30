/* Puente con com.parlalab.app.speech.NativeWhisper */
#include <android/asset_manager_jni.h>
#include <jni.h>

#include "ggml.h"
#include "whisper.h"
#include "whisper_engine.h"

#define NAME(method) Java_com_parlalab_app_speech_NativeWhisper_##method

static void quiet(ggml_log_level, const char *, void *) {}

extern "C" {

/* El modelo se lee directamente del APK: así no ocupa el doble en el teléfono. */
JNIEXPORT jlong JNICALL NAME(open)(JNIEnv *env, jobject, jobject assets, jstring path)
{
    whisper_log_set(quiet, nullptr);
    const char *name = env->GetStringUTFChars(path, nullptr);
    if (name == nullptr) return 0;
    AAsset *asset = AAssetManager_open(AAssetManager_fromJava(env, assets), name, AASSET_MODE_STREAMING);
    env->ReleaseStringUTFChars(path, name);
    if (asset == nullptr) return 0;

    whisper_model_loader loader = {};
    loader.context = asset;
    loader.read = [](void *a, void *out, size_t size) -> size_t {
        size_t total = 0;
        while (total < size) {
            const int n = AAsset_read(static_cast<AAsset *>(a), static_cast<char *>(out) + total, size - total);
            if (n <= 0) break;
            total += (size_t)n;
        }
        return total;
    };
    loader.eof = [](void *a) { return AAsset_getRemainingLength64(static_cast<AAsset *>(a)) <= 0; };
    loader.close = [](void *a) { AAsset_close(static_cast<AAsset *>(a)); };

    whisper_context_params params = whisper_context_default_params();
    params.use_gpu = false;
    whisper_context *context = whisper_init_with_params(&loader, params);
    if (context == nullptr) return 0;
    auto *engine = new WhisperEngine();
    engine->context = context;
    return (jlong)(intptr_t)engine;
}

JNIEXPORT jstring JNICALL NAME(run)(JNIEnv *env, jobject, jlong handle, jshortArray pcm, jint threads)
{
    const jsize n = env->GetArrayLength(pcm);
    std::vector<jshort> raw((size_t)n);
    env->GetShortArrayRegion(pcm, 0, n, raw.data());
    std::vector<float> audio((size_t)n);
    for (jsize i = 0; i < n; i++) audio[(size_t)i] = (float)raw[(size_t)i] / 32768.0f;

    std::string text;
    if (!reinterpret_cast<WhisperEngine *>((intptr_t)handle)->transcribe(audio, threads, text)) return nullptr;
    // Bytes UTF-8 normales: NewStringUTF espera otra variante y falla con algunos símbolos.
    jbyteArray bytes = env->NewByteArray((jsize)text.size());
    if (bytes == nullptr) return nullptr;
    env->SetByteArrayRegion(bytes, 0, (jsize)text.size(), reinterpret_cast<const jbyte *>(text.data()));
    jclass type = env->FindClass("java/lang/String");
    return (jstring)env->NewObject(type, env->GetMethodID(type, "<init>", "([BLjava/lang/String;)V"), bytes, env->NewStringUTF("UTF-8"));
}

JNIEXPORT void JNICALL NAME(cancel)(JNIEnv *, jobject, jlong handle)
{
    reinterpret_cast<WhisperEngine *>((intptr_t)handle)->cancelled = true;
}

}
