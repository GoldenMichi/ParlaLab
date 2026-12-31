/* Puente con com.parlalab.app.chat.NativeChat */
#include <jni.h>

#include <atomic>
#include <string>

#include "chat_engine.h"

#define NAME(method) Java_com_parlalab_app_chat_NativeChat_##method

static std::atomic<float> loading{0};

/* Bytes UTF-8 normales: NewStringUTF espera otra variante y falla con algunos símbolos. */
static jbyteArray bytes_of(JNIEnv *env, const std::string &text)
{
    jbyteArray bytes = env->NewByteArray((jsize)text.size());
    if (bytes != nullptr) env->SetByteArrayRegion(bytes, 0, (jsize)text.size(), reinterpret_cast<const jbyte *>(text.data()));
    return bytes;
}

extern "C" {

JNIEXPORT jlong JNICALL NAME(open)(JNIEnv *env, jobject, jint fd, jlong offset, jlong length, jstring backend, jint context_size)
{
    const char *name = env->GetStringUTFChars(backend, nullptr);
    if (name == nullptr) return 0;
    loading = 0;
    ChatEngine *engine = ChatEngine::open(fd, offset, length, name, context_size, loading);
    env->ReleaseStringUTFChars(backend, name);
    return (jlong)(intptr_t)engine;
}

JNIEXPORT jfloat JNICALL NAME(progress)(JNIEnv *, jobject) { return loading; }

JNIEXPORT jbyteArray JNICALL NAME(generate)(JNIEnv *env, jobject self, jlong handle, jbyteArray prompt, jint max_tokens, jint threads)
{
    std::string text((size_t)env->GetArrayLength(prompt), '\0');
    env->GetByteArrayRegion(prompt, 0, (jsize)text.size(), reinterpret_cast<jbyte *>(&text[0]));
    jmethodID on_text = env->GetMethodID(env->GetObjectClass(self), "onText", "([B)Z");
    if (on_text == nullptr) return nullptr;

    std::string answer;
    const bool ok = reinterpret_cast<ChatEngine *>((intptr_t)handle)->generate(text, max_tokens, threads, answer, [&](const std::string &so_far) {
        jbyteArray bytes = bytes_of(env, so_far);
        if (bytes == nullptr) return false;
        const bool more = env->CallBooleanMethod(self, on_text, bytes);
        env->DeleteLocalRef(bytes);
        return more && !env->ExceptionCheck();
    });
    return ok ? bytes_of(env, answer) : nullptr;
}

JNIEXPORT jboolean JNICALL NAME(prepare)(JNIEnv *env, jobject, jlong handle, jbyteArray prompt, jint threads, jboolean keep)
{
    std::string text((size_t)env->GetArrayLength(prompt), '\0');
    env->GetByteArrayRegion(prompt, 0, (jsize)text.size(), reinterpret_cast<jbyte *>(&text[0]));
    return reinterpret_cast<ChatEngine *>((intptr_t)handle)->prepare(text, threads, keep);
}

JNIEXPORT jstring JNICALL NAME(backend)(JNIEnv *env, jobject) { return env->NewStringUTF(ChatEngine::backend_name.c_str()); }

JNIEXPORT void JNICALL NAME(cancel)(JNIEnv *, jobject, jlong handle) { reinterpret_cast<ChatEngine *>((intptr_t)handle)->cancelled = true; }

JNIEXPORT void JNICALL NAME(close)(JNIEnv *, jobject, jlong handle) { delete reinterpret_cast<ChatEngine *>((intptr_t)handle); }

}
