/* Puente con com.parlalab.app.speech.NativePhonetics */
#include <jni.h>
#include <stdlib.h>
#include "phonetic.h"

#define NAME(method) Java_com_parlalab_app_speech_NativePhonetics_##method

JNIEXPORT jlong JNICALL NAME(open)(JNIEnv *env, jobject self, jstring dir)
{
    const char *path = (*env)->GetStringUTFChars(env, dir, NULL);
    phonetic_t *p;
    (void)self;
    if (path == NULL) return 0;
    p = phonetic_open(path);
    (*env)->ReleaseStringUTFChars(env, dir, path);
    return (jlong)(intptr_t)p;
}

JNIEXPORT void JNICALL NAME(close)(JNIEnv *env, jobject self, jlong handle)
{
    (void)env; (void)self;
    phonetic_close((phonetic_t *)(intptr_t)handle);
}

JNIEXPORT jstring JNICALL NAME(run)(JNIEnv *env, jobject self, jlong handle, jshortArray pcm, jstring lexicon, jstring words)
{
    jsize n = (*env)->GetArrayLength(env, pcm);
    jshort *audio = (*env)->GetShortArrayElements(env, pcm, NULL);
    const char *lex = (*env)->GetStringUTFChars(env, lexicon, NULL);
    const char *text = (*env)->GetStringUTFChars(env, words, NULL);
    jstring result = NULL;
    (void)self;
    if (audio && lex && text) {
        char *out = phonetic_assess((phonetic_t *)(intptr_t)handle, audio, (size_t)n, lex, text);
        if (out) { result = (*env)->NewStringUTF(env, out); free(out); }
    }
    if (text) (*env)->ReleaseStringUTFChars(env, words, text);
    if (lex) (*env)->ReleaseStringUTFChars(env, lexicon, lex);
    if (audio) (*env)->ReleaseShortArrayElements(env, pcm, audio, JNI_ABORT);
    return result;
}
