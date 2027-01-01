#include "rw_broadphase.h"
#include <jni.h>
#include <stdlib.h>
#include <math.h>
#include <string.h>
#if defined(_M_X64) || defined(__SSE2__)
#include <emmintrin.h>
#define RW_SSE2 1
#else
static int clamp_correction(int v) { return v < -64 ? -64 : v > 64 ? 64 : v; }
#endif

/* Two bounded sweeps over the live prefix, no allocation or mutation of input. */
JNIEXPORT jboolean JNICALL Java_io_github_rwpp_api_aoi_rwml_NativeBroadphaseJni_projectPairs(
    JNIEnv *env, jclass klass, jintArray pairs, jint count, jintArray output, jint units) {
    (void)klass;
    if (!pairs || !output || units < 1 || units > 65536 || count < 1 || count > 65536 ||
        (*env)->GetArrayLength(env, pairs) < count * 7 || (*env)->GetArrayLength(env, output) < units * 2)
        return JNI_FALSE;

    if ((*env)->IsSameObject(env, pairs, output)) return JNI_FALSE;
    jint *in = (*env)->GetPrimitiveArrayCritical(env, pairs, NULL);
    if (!in) return JNI_FALSE;
    jint *out = (*env)->GetPrimitiveArrayCritical(env, output, NULL);
    jboolean valid = JNI_FALSE;
    if (!out) goto done;
    memset(out, 0, (size_t)units * 2 * sizeof(*out));
    for (int pass = 0; pass < 2; ++pass) {
        for (int k = 0; k < count * 7; k += 7) {
            int i = in[k], j = in[k+1], x = in[k+2], y = in[k+3];
            int vx = in[k+4], vy = in[k+5], r = in[k+6];
            if (i == j || (unsigned)i >= (unsigned)units || (unsigned)j >= (unsigned)units ||
                (unsigned)r - 1u >= 4096u) goto done;
#ifdef RW_SSE2
            __m128i values = _mm_loadu_si128((const __m128i *)(in + k + 2));
            __m128i limit = _mm_set1_epi32(4096);
            __m128i outside = _mm_or_si128(_mm_cmpgt_epi32(values, limit),
                                          _mm_cmpgt_epi32(_mm_set1_epi32(-4096), values));
            if (_mm_movemask_epi8(outside)) goto done;
#else
            if (x < -4096 || x > 4096 || y < -4096 || y > 4096 ||
                vx < -4096 || vx > 4096 || vy < -4096 || vy > 4096) goto done;
#endif
            int d2 = x*x + y*y;
            if (d2 < 64) continue;
#ifdef RW_SSE2
            int d = _mm_cvttsd_si32(_mm_sqrt_sd(_mm_setzero_pd(), _mm_set_sd((double)d2)));
#else
            int d = (int)sqrt((double)d2);
#endif
            int denom = 2*d2;
            i *= 2; j *= 2;
            int excess = x*(vx+out[i]-out[j]) + y*(vy+out[i+1]-out[j+1]) - d*(d-r)/12;
            if (excess <= 0) continue;
#ifdef RW_SSE2
            /* Both numerators are exact integers below 2^38. Division error is
             * less than 1/denom, so truncation agrees with integer division. */
            __m128d num = _mm_mul_pd(_mm_set_pd((double)y, (double)x), _mm_set1_pd((double)excess));
            __m128i delta = _mm_cvttpd_epi32(_mm_div_pd(num, _mm_set1_pd((double)denom)));
            __m128i a = _mm_sub_epi32(_mm_loadl_epi64((const __m128i *)(out+i)), delta);
            __m128i b = _mm_add_epi32(_mm_loadl_epi64((const __m128i *)(out+j)), delta);
            __m128i both = _mm_packs_epi32(a, b);
            both = _mm_max_epi16(_mm_set1_epi16(-64), _mm_min_epi16(both, _mm_set1_epi16(64)));
            __m128i sign = _mm_srai_epi16(both, 15);
            _mm_storel_epi64((__m128i *)(out+i), _mm_unpacklo_epi16(both, sign));
            _mm_storel_epi64((__m128i *)(out+j), _mm_unpackhi_epi16(both, sign));
#else
            int dx = (int)((int64_t)x * excess / denom);
            int dy = (int)((int64_t)y * excess / denom);
            out[i] = clamp_correction(out[i] - dx);
            out[i+1] = clamp_correction(out[i+1] - dy);
            out[j] = clamp_correction(out[j] + dx);
            out[j+1] = clamp_correction(out[j+1] + dy);
#endif
        }
    }
    valid = JNI_TRUE;
done:
    if (out) (*env)->ReleasePrimitiveArrayCritical(env, output, out, 0);
    (*env)->ReleasePrimitiveArrayCritical(env, pairs, in, JNI_ABORT);
    return valid;
}

/* Versioned by name: older DLLs infer count from the array length, which
 * would read stale slots when a thread's reusable batch shrinks. */
JNIEXPORT jlongArray JNICALL Java_io_github_rwpp_api_aoi_rwml_NativeBroadphaseJni_queryBatch(
    JNIEnv *env, jclass klass, jint count, jlongArray ids, jfloatArray xs, jfloatArray ys,
    jfloatArray radii, jintArray layers, jintArray sources, jlongArray interact,
    jfloat wrap_width, jfloat wrap_height, jfloat cell_size, jint capacity) {
    (void)klass;
    if (!ids || !xs || !ys || !radii || !layers || !sources || !interact ||
        count < 1 || count > 1048576 || capacity < 1 || capacity > 4000000 ||
        count > (*env)->GetArrayLength(env, ids) || count > (*env)->GetArrayLength(env, xs) ||
        count > (*env)->GetArrayLength(env, ys) || count > (*env)->GetArrayLength(env, radii) ||
        count > (*env)->GetArrayLength(env, layers) || count > (*env)->GetArrayLength(env, sources) ||
        count > (*env)->GetArrayLength(env, interact)) return NULL;

    rw_broadphase_body *bodies = malloc((size_t)count * sizeof(*bodies));
    rw_broadphase_pair *pairs = malloc((size_t)capacity * sizeof(*pairs));
    jlongArray output = NULL;
    if (!bodies || !pairs) goto done;
    /* Never pin JVM arrays while building the grid, allocating or sorting. */
    enum { CHUNK = 512 };
    for (int start = 0; start < count; start += CHUNK) {
        int n = count - start < CHUNK ? count - start : CHUNK;
        jlong id[CHUNK], target[CHUNK];
        jfloat x[CHUNK], y[CHUNK], r[CHUNK];
        jint layer[CHUNK], source[CHUNK];
#define READ_BATCH(type, array, buf) do { \
    (*env)->Get##type##ArrayRegion(env, array, start, n, buf); \
    if ((*env)->ExceptionCheck(env)) goto done; \
} while (0)
        READ_BATCH(Long, ids, id);
        READ_BATCH(Long, interact, target);
        READ_BATCH(Float, xs, x);
        READ_BATCH(Float, ys, y);
        READ_BATCH(Float, radii, r);
        READ_BATCH(Int, layers, layer);
        READ_BATCH(Int, sources, source);
#undef READ_BATCH
        for (int i = 0; i < n; ++i) {
            bodies[start+i] = (rw_broadphase_body){x[i], y[i], r[i], id[i], target[i],
                                                    layer[i], source[i] ? 1u : 0u};
        }
    }
    int32_t result = rw_broadphase_candidates(bodies, (uint32_t)count, wrap_width, wrap_height,
                                               cell_size, pairs, (uint32_t)capacity);
    while (result == RW_BROADPHASE_CAPACITY && capacity < 4000000) {
        capacity = capacity > 2000000 ? 4000000 : capacity * 2;
        rw_broadphase_pair *larger = realloc(pairs, (size_t)capacity * sizeof(*pairs));
        if (!larger) goto done;
        pairs = larger;
        result = rw_broadphase_candidates(bodies, (uint32_t)count, wrap_width, wrap_height,
                                          cell_size, pairs, (uint32_t)capacity);
    }
    if (result < 0) goto done;
    output = (*env)->NewLongArray(env, result * 2);
    if (output && result) {
        _Static_assert(sizeof(rw_broadphase_pair) == 2 * sizeof(jlong), "pair layout");
        (*env)->SetLongArrayRegion(env, output, 0, result * 2, (const jlong *)pairs);
    }
done:
    free(bodies);
    free(pairs);
    return output;
}
