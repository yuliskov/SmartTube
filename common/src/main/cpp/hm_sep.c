// Tiny JNI bridge to the sherpa-onnx C API (Spleeter 2-stem source separation).
// Declarations mirror sherpa-onnx v2.0.3 c-api.h (only the parts we use).
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

typedef struct { const char *vocals; const char *accompaniment; } SpleeterCfg;
typedef struct { const char *model; } UvrCfg;
typedef struct { SpleeterCfg spleeter; UvrCfg uvr; int32_t num_threads; int32_t debug; const char *provider; } ModelCfg;
typedef struct { ModelCfg model; } SepCfg;
typedef struct { float **samples; int32_t num_channels; int32_t n; } Stem;
typedef struct { const Stem *stems; int32_t num_stems; int32_t sample_rate; } SepOut;

const void *SherpaOnnxCreateOfflineSourceSeparation(const SepCfg *config);
void SherpaOnnxDestroyOfflineSourceSeparation(const void *ss);
const SepOut *SherpaOnnxOfflineSourceSeparationProcess(const void *ss, const float *const *samples,
                                                      int32_t num_channels, int32_t num_samples, int32_t sample_rate);
void SherpaOnnxDestroySourceSeparationOutput(const SepOut *p);

JNIEXPORT jlong JNICALL
Java_org_hatemusic_app_ondevice_NativeSeparator_nCreate(JNIEnv *env, jclass cls, jstring jv, jstring ja, jint threads) {
    const char *v = (*env)->GetStringUTFChars(env, jv, 0);
    const char *a = (*env)->GetStringUTFChars(env, ja, 0);
    SepCfg cfg; memset(&cfg, 0, sizeof cfg);
    cfg.model.spleeter.vocals = v;
    cfg.model.spleeter.accompaniment = a;
    cfg.model.num_threads = threads;
    cfg.model.provider = "cpu";
    const void *h = SherpaOnnxCreateOfflineSourceSeparation(&cfg);
    (*env)->ReleaseStringUTFChars(env, jv, v);
    (*env)->ReleaseStringUTFChars(env, ja, a);
    return (jlong)(intptr_t)h;
}

JNIEXPORT void JNICALL
Java_org_hatemusic_app_ondevice_NativeSeparator_nDestroy(JNIEnv *env, jclass cls, jlong h) {
    if (h) SherpaOnnxDestroyOfflineSourceSeparation((const void *)(intptr_t)h);
}

// left/right: planar float PCM at sampleRate. Returns planar vocals [L..., R...] (length 2*n) or null.
JNIEXPORT jfloatArray JNICALL
Java_org_hatemusic_app_ondevice_NativeSeparator_nVocals(JNIEnv *env, jclass cls, jlong h,
                                                       jfloatArray jl, jfloatArray jr, jint sampleRate) {
    if (!h) return NULL;
    jsize n = (*env)->GetArrayLength(env, jl);
    float *l = (*env)->GetFloatArrayElements(env, jl, 0);
    float *r = (*env)->GetFloatArrayElements(env, jr, 0);
    const float *chans[2] = {l, r};
    const SepOut *out = SherpaOnnxOfflineSourceSeparationProcess((const void *)(intptr_t)h, chans, 2, n, sampleRate);
    (*env)->ReleaseFloatArrayElements(env, jl, l, JNI_ABORT);
    (*env)->ReleaseFloatArrayElements(env, jr, r, JNI_ABORT);
    if (!out || out->num_stems < 1) { if (out) SherpaOnnxDestroySourceSeparationOutput(out); return NULL; }
    const Stem *s = &out->stems[0];  // stem 0 = vocals
    int32_t m = s->n;
    jfloatArray res = (*env)->NewFloatArray(env, 2 * m);
    if (res) {
        (*env)->SetFloatArrayRegion(env, res, 0, m, s->samples[0]);
        (*env)->SetFloatArrayRegion(env, res, m, m, s->samples[s->num_channels > 1 ? 1 : 0]);
    }
    SherpaOnnxDestroySourceSeparationOutput(out);
    return res;
}
