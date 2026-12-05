// Spleeter vocals with only the vocals model (see hm_vocals.c).
#pragma once

typedef struct HmVocals HmVocals;

/** Loads the vocals model. Returns NULL and fills err on failure. */
HmVocals *hm_vocals_create(const char *model, int threads, char *err, int errlen);
void hm_vocals_destroy(HmVocals *h);
/**
 * Planar stereo in (n samples each, 44.1 kHz). Returns malloc'd planar vocals [L..., R...],
 * *out_n samples per channel (a little shorter than n: it ends on the STFT hop). NULL on error.
 */
float *hm_vocals_process(HmVocals *h, const float *l, const float *r, int n, int *out_n);
const char *hm_vocals_error(HmVocals *h);
