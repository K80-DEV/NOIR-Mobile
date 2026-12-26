// Connects NOIR's PhononLibrary.kt with the C interface of Phonon (ptts.h).
// Built into libnoir_phonon.so by .github/build-phonon.sh.
#include <jni.h>
#include <string.h>

#include "ptts.h"

typedef struct {
    JNIEnv *env;
    jobject sink;
    jmethodID on_sound;
} Sink;

// Runs on the thread that called ptts_speak, so its JNIEnv can be used.
static bool on_audio(const float *pcm, size_t n, void *user) {
    Sink *s = user;
    JNIEnv *env = s->env;
    jfloatArray piece = (*env)->NewFloatArray(env, (jsize) n);
    if (!piece) return false;
    (*env)->SetFloatArrayRegion(env, piece, 0, (jsize) n, pcm);
    jboolean more = (*env)->CallBooleanMethod(env, s->sink, s->on_sound, piece);
    (*env)->DeleteLocalRef(env, piece);
    // An exception stays pending and is thrown in Kotlin after ptts_speak has ended.
    return !(*env)->ExceptionCheck(env) && more;
}

// Text crosses as UTF-8 bytes, because the strings of JNI are not real UTF-8. The array ends in a zero.
static jbyte *text_in(JNIEnv *env, jbyteArray text) { return (*env)->GetByteArrayElements(env, text, NULL); }
static void text_out(JNIEnv *env, jbyteArray text, jbyte *c) { (*env)->ReleaseByteArrayElements(env, text, c, JNI_ABORT); }

#define CALL(type, name) JNIEXPORT type JNICALL Java_com_newoether_agora_speech_PhononLibrary_##name

CALL(jlong, open)(JNIEnv *env, jobject self, jbyteArray folder, jbyteArray language) {
    jbyte *f = text_in(env, folder), *l = text_in(env, language);
    PttsHandle *h = f && l ? ptts_new((const char *) f, PTTS_UNIT_CPU, (const char *) l) : NULL;
    if (f) text_out(env, folder, f);
    if (l) text_out(env, language, l);
    return (jlong) (intptr_t) h;
}

CALL(jboolean, voice)(JNIEnv *env, jobject self, jlong h, jbyteArray name) {
    jbyte *n = text_in(env, name);
    if (!n) return JNI_FALSE;
    bool ok = ptts_set_voice((PttsHandle *) (intptr_t) h, (const char *) n);
    text_out(env, name, n);
    return ok;
}

CALL(jboolean, speak)(JNIEnv *env, jobject self, jlong h, jbyteArray text, jobject sink) {
    Sink s = {env, sink, (*env)->GetMethodID(env, (*env)->GetObjectClass(env, sink), "onSound", "([F)Z")};
    if (!s.on_sound) return JNI_FALSE;
    jbyte *t = text_in(env, text);
    if (!t) return JNI_FALSE;
    PttsResult result;
    bool ok = ptts_speak((PttsHandle *) (intptr_t) h, (const char *) t, on_audio, &s, &result);
    text_out(env, text, t);
    return ok;
}

CALL(jbyteArray, problem)(JNIEnv *env, jobject self, jlong h) {
    const char *e = ptts_last_error((PttsHandle *) (intptr_t) h);
    jsize n = e ? (jsize) strlen(e) : 0;
    jbyteArray out = (*env)->NewByteArray(env, n);
    if (out && n) (*env)->SetByteArrayRegion(env, out, 0, n, (const jbyte *) e);
    return out;
}

CALL(void, close)(JNIEnv *env, jobject self, jlong h) { ptts_free((PttsHandle *) (intptr_t) h); }
