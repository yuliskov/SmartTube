// JNI bridge for voice-only mode: Spleeter vocals from the vocals model alone (hm_vocals.c).
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <android/log.h>

#include "hm_vocals.h"

static void throw_ise(JNIEnv *env, const char *msg) {
    jclass c = (*env)->FindClass(env, "java/lang/IllegalStateException");
    if (c) (*env)->ThrowNew(env, c, msg);
}

JNIEXPORT jlong JNICALL
Java_org_hatemusic_app_ondevice_NativeSeparator_nCreate(JNIEnv *env, jclass cls, jstring jv, jint threads) {
    const char *v = (*env)->GetStringUTFChars(env, jv, 0);
    char err[256] = "";
    HmVocals *h = hm_vocals_create(v, threads, err, sizeof err);
    (*env)->ReleaseStringUTFChars(env, jv, v);
    if (!h) {
        __android_log_print(ANDROID_LOG_ERROR, "VoiceOnly", "model load failed: %s", err);
        throw_ise(env, err);
    }
    return (jlong)(intptr_t)h;
}

JNIEXPORT void JNICALL
Java_org_hatemusic_app_ondevice_NativeSeparator_nDestroy(JNIEnv *env, jclass cls, jlong h) {
    hm_vocals_destroy((HmVocals *)(intptr_t)h);
}

// left/right: planar float PCM at 44.1 kHz. Returns planar vocals [L..., R...] (length 2*m).
JNIEXPORT jfloatArray JNICALL
Java_org_hatemusic_app_ondevice_NativeSeparator_nVocals(JNIEnv *env, jclass cls, jlong jh,
                                                       jfloatArray jl, jfloatArray jr) {
    HmVocals *h = (HmVocals *)(intptr_t)jh;
    jsize n = (*env)->GetArrayLength(env, jl);
    if ((*env)->GetArrayLength(env, jr) < n) n = (*env)->GetArrayLength(env, jr);
    float *l = (*env)->GetFloatArrayElements(env, jl, 0);
    float *r = (*env)->GetFloatArrayElements(env, jr, 0);
    int m = 0;
    float *out = hm_vocals_process(h, l, r, n, &m);
    (*env)->ReleaseFloatArrayElements(env, jl, l, JNI_ABORT);
    (*env)->ReleaseFloatArrayElements(env, jr, r, JNI_ABORT);
    if (!out) { throw_ise(env, hm_vocals_error(h)); return NULL; }
    jfloatArray res = (*env)->NewFloatArray(env, 2 * m);
    if (res) (*env)->SetFloatArrayRegion(env, res, 0, 2 * m, out);
    free(out);
    return res;
}
