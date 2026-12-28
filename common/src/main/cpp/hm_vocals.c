// Spleeter 2-stem vocals with only the vocals model, straight on ONNX Runtime.
//
// sherpa-onnx runs both the vocals and the accompaniment model and builds the mask
// v^2 / (v^2 + a^2) from their outputs. Each model's output is sigmoid(s) * |X|, and the
// accompaniment sigmoid is close to 1 - s, so here the mask is s^2 / (s^2 + (1 - s)^2) from the
// vocals model alone: half the work and half the memory. On real songs the result is about
// 19-21 dB from the two-model output, with very little of the difference being music.
//
// The STFT matches sherpa / kaldi-native-fbank: n_fft 4096, hop 1024, periodic Hann,
// center = false, no normalisation; only the first 1024 bins go to the model (the rest are
// zeroed), and the model sees blocks of 512 frames.
#include "hm_vocals.h"

#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "ort/onnxruntime_c_api.h"

#define NFFT 4096
#define HOP 1024
#define BINS 1024
#define BLOCK 512

struct HmVocals {
    const OrtApi *api;
    OrtEnv *env;
    OrtSession *sess;
    OrtMemoryInfo *mem;
    float win[NFFT];
    float cs[NFFT / 2], sn[NFFT / 2];  // twiddles
    int rev[NFFT];                     // bit reversal
    char err[256];
};

static int check(HmVocals *h, OrtStatus *st) {
    if (!st) return 0;
    snprintf(h->err, sizeof h->err, "%s", h->api->GetErrorMessage(st));
    h->api->ReleaseStatus(st);
    return -1;
}

const char *hm_vocals_error(HmVocals *h) { return h ? h->err : "out of memory"; }

HmVocals *hm_vocals_create(const char *model, int threads, char *err, int errlen) {
    const OrtApiBase *base = OrtGetApiBase();
    const OrtApi *api = base ? base->GetApi(ORT_API_VERSION) : NULL;
    if (!api) { snprintf(err, errlen, "ONNX Runtime %s does not offer C API %d", base ? base->GetVersionString() : "?", ORT_API_VERSION); return NULL; }
    HmVocals *h = calloc(1, sizeof *h);
    if (!h) { snprintf(err, errlen, "out of memory"); return NULL; }
    h->api = api;
    for (int i = 0; i < NFFT; i++) h->win[i] = (float)(0.5 - 0.5 * cos(2 * M_PI * i / NFFT));
    for (int i = 0; i < NFFT / 2; i++) { h->cs[i] = (float)cos(2 * M_PI * i / NFFT); h->sn[i] = (float)-sin(2 * M_PI * i / NFFT); }
    for (int i = 0, bits = 12; i < NFFT; i++) {
        int r = 0;
        for (int b = 0; b < bits; b++) r |= ((i >> b) & 1) << (bits - 1 - b);
        h->rev[i] = r;
    }
    OrtSessionOptions *so = NULL;
    int bad = check(h, api->CreateEnv(ORT_LOGGING_LEVEL_WARNING, "hmsep", &h->env))
        || check(h, api->CreateSessionOptions(&so))
        || check(h, api->SetIntraOpNumThreads(so, threads))
        || check(h, api->SetInterOpNumThreads(so, 1))
        || check(h, api->SetSessionGraphOptimizationLevel(so, ORT_ENABLE_ALL))
        || check(h, api->CreateSession(h->env, model, so, &h->sess))
        || check(h, api->CreateCpuMemoryInfo(OrtDeviceAllocator, OrtMemTypeDefault, &h->mem));
    if (so) api->ReleaseSessionOptions(so);
    if (bad) { snprintf(err, errlen, "%s", h->err); hm_vocals_destroy(h); return NULL; }
    return h;
}

void hm_vocals_destroy(HmVocals *h) {
    if (!h) return;
    if (h->mem) h->api->ReleaseMemoryInfo(h->mem);
    if (h->sess) h->api->ReleaseSession(h->sess);
    if (h->env) h->api->ReleaseEnv(h->env);
    free(h);
}

// In-place complex FFT of size NFFT (inverse = conjugate twiddles, unscaled).
static void fft(const HmVocals *h, float *re, float *im, int inverse) {
    for (int i = 0; i < NFFT; i++) {
        int j = h->rev[i];
        if (j > i) { float t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t; }
    }
    for (int len = 2; len <= NFFT; len <<= 1) {
        int half = len >> 1, step = NFFT / len;
        for (int s = 0; s < NFFT; s += len) {
            for (int k = 0; k < half; k++) {
                float wr = h->cs[k * step], wi = inverse ? -h->sn[k * step] : h->sn[k * step];
                int a = s + k, b = a + half;
                float xr = re[b] * wr - im[b] * wi, xi = re[b] * wi + im[b] * wr;
                re[b] = re[a] - xr; im[b] = im[a] - xi;
                re[a] += xr; im[a] += xi;
            }
        }
    }
}

float *hm_vocals_process(HmVocals *h, const float *l, const float *r, int n, int *out_n) {
    *out_n = 0;
    if (n < NFFT) { snprintf(h->err, sizeof h->err, "input too short (%d samples)", n); return NULL; }
    int frames = 1 + (n - NFFT) / HOP;
    int blocks = (frames + BLOCK - 1) / BLOCK;
    int m = NFFT + (frames - 1) * HOP;
    // spec: per frame, BINS complex values for L then R: [frame][ch][re|im][BINS]
    float *spec = malloc(sizeof(float) * (size_t)frames * 4 * BINS);
    float *mag = calloc((size_t)2 * BLOCK * BINS, sizeof(float));  // (2, 1, 512, 1024) for one block
    float *out = calloc((size_t)2 * m, sizeof(float));
    float *den = calloc((size_t)m, sizeof(float));
    float *re = malloc(sizeof(float) * NFFT), *im = malloc(sizeof(float) * NFFT);
    float *res = NULL;
    if (!spec || !mag || !out || !den || !re || !im) { snprintf(h->err, sizeof h->err, "out of memory"); goto done; }

    // STFT of both channels at once: z = L + iR, then split by conjugate symmetry.
    for (int f = 0; f < frames; f++) {
        const float *pl = l + (size_t)f * HOP, *pr = r + (size_t)f * HOP;
        for (int i = 0; i < NFFT; i++) { re[i] = pl[i] * h->win[i]; im[i] = pr[i] * h->win[i]; }
        fft(h, re, im, 0);
        float *s = spec + (size_t)f * 4 * BINS;
        for (int k = 0; k < BINS; k++) {
            int j = (NFFT - k) & (NFFT - 1);
            s[k] = 0.5f * (re[k] + re[j]);              // L re
            s[BINS + k] = 0.5f * (im[k] - im[j]);       // L im
            s[2 * BINS + k] = 0.5f * (im[k] + im[j]);   // R re
            s[3 * BINS + k] = -0.5f * (re[k] - re[j]);  // R im
        }
        s[BINS] = 0; s[3 * BINS] = 0;  // DC has no imaginary part (as in knf)
    }

    for (int b = 0; b < blocks; b++) {
        int f0 = b * BLOCK, nf = frames - f0 < BLOCK ? frames - f0 : BLOCK;
        memset(mag, 0, sizeof(float) * 2 * BLOCK * BINS);
        for (int f = 0; f < nf; f++) {
            const float *s = spec + (size_t)(f0 + f) * 4 * BINS;
            for (int c = 0; c < 2; c++) {
                float *dst = mag + (size_t)c * BLOCK * BINS + (size_t)f * BINS;
                const float *sr = s + c * 2 * BINS, *si = sr + BINS;
                for (int k = 0; k < BINS; k++) dst[k] = sqrtf(sr[k] * sr[k] + si[k] * si[k]);
            }
        }
        int64_t shape[4] = {2, 1, BLOCK, BINS};
        OrtValue *x = NULL, *y = NULL;
        const char *in_names[] = {"x"}, *out_names[] = {"y"};
        if (check(h, h->api->CreateTensorWithDataAsOrtValue(h->mem, mag, sizeof(float) * 2 * BLOCK * BINS, shape, 4,
                                                             ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &x))) goto done;
        int bad = check(h, h->api->Run(h->sess, NULL, in_names, (const OrtValue *const *)&x, 1, out_names, 1, &y));
        h->api->ReleaseValue(x);
        if (bad) goto done;
        float *yv = NULL;
        if (check(h, h->api->GetTensorMutableData(y, (void **)&yv))) { h->api->ReleaseValue(y); goto done; }
        // Mask from the vocals sigmoid s = y / |X|, applied to the complex spectrum in place.
        for (int f = 0; f < nf; f++) {
            float *s = spec + (size_t)(f0 + f) * 4 * BINS;
            for (int c = 0; c < 2; c++) {
                const float *pm = mag + (size_t)c * BLOCK * BINS + (size_t)f * BINS;
                const float *py = yv + (size_t)c * BLOCK * BINS + (size_t)f * BINS;
                float *sr = s + c * 2 * BINS, *si = sr + BINS;
                for (int k = 0; k < BINS; k++) {
                    float sg = pm[k] > 1e-20f ? py[k] / pm[k] : 0.f;
                    if (sg > 1.f) sg = 1.f; else if (sg < 0.f) sg = 0.f;
                    float v = sg * sg, a = (1.f - sg) * (1.f - sg);
                    float mk = v / (v + a + 1e-10f);
                    sr[k] *= mk; si[k] *= mk;
                }
            }
        }
        h->api->ReleaseValue(y);
    }

    // ISTFT of both channels at once: Z = XL + i XR (each Hermitian), real part = L, imag = R.
    // Bins >= 1024 are zero, as in sherpa.
    for (int f = 0; f < frames; f++) {
        const float *s = spec + (size_t)f * 4 * BINS;
        const float *lr = s, *li = s + BINS, *rr = s + 2 * BINS, *ri = s + 3 * BINS;
        memset(re, 0, sizeof(float) * NFFT); memset(im, 0, sizeof(float) * NFFT);
        for (int k = 0; k < BINS; k++) {
            // Z[k] = XL[k] + i XR[k]
            re[k] = lr[k] - ri[k]; im[k] = li[k] + rr[k];
            if (k) {
                // Z[N-k] = conj(XL[k]) + i conj(XR[k])
                int j = NFFT - k;
                re[j] = lr[k] + ri[k]; im[j] = -li[k] + rr[k];
            }
        }
        fft(h, re, im, 1);
        float *ol = out + (size_t)f * HOP, *or_ = out + m + (size_t)f * HOP, *pd = den + (size_t)f * HOP;
        for (int i = 0; i < NFFT; i++) {
            float w = h->win[i];
            ol[i] += re[i] * (w / NFFT); or_[i] += im[i] * (w / NFFT); pd[i] += w * w;
        }
    }
    for (int i = 0; i < m; i++) if (den[i] != 0.f) { out[i] /= den[i]; out[m + i] /= den[i]; }
    res = out; out = NULL; *out_n = m;
done:
    free(spec); free(mag); free(out); free(den); free(re); free(im);
    return res;
}
