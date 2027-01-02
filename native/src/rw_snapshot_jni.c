#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#if defined(_M_X64) || defined(__SSE2__)
#include <emmintrin.h>
#endif

JNIEXPORT jint JNICALL Java_io_github_rwpp_api_aoi_rwml_NativeBroadphaseJni_abiVersion(
    JNIEnv *env, jclass klass) {
    (void)env;
    (void)klass;
    return 2;
}

/* Independent network blocks: big-endian 16-bit run length, one fog byte.
 * Stop as soon as the raw payload wins. No allocation while holding cells. */
JNIEXPORT jbyteArray JNICALL Java_io_github_rwpp_api_aoi_rwml_NativeBroadphaseJni_compress(
    JNIEnv *env, jclass klass, jbyteArray cells, jint offset, jint length) {
    (void)klass;
    if (!cells || offset < 0 || length <= 3 || length > 48000 ||
        offset > (*env)->GetArrayLength(env, cells) - length) return NULL;
    jbyte packed[48000];
    jbyte *data = (*env)->GetPrimitiveArrayCritical(env, cells, NULL);
    if (!data) return NULL;
    const jbyte *src = data + offset;
    int used = 0;
    for (int i = 0; i < length;) {
        if (used + 3 >= length) {
            used = 0;
            break;
        }
        int start = i;
        jbyte v = src[i++];
#if defined(_M_X64) || defined(__SSE2__)
        if (i + 16 <= length && src[i] == v) {
            const __m128i key = _mm_set1_epi8(v);
            do {
                __m128i bytes = _mm_loadu_si128((const __m128i *)(src + i));
                if (_mm_movemask_epi8(_mm_cmpeq_epi8(bytes, key)) != 65535) break;
                i += 16;
            } while (i + 16 <= length);
        }
#endif
        while (i < length && src[i] == v) ++i;
        packed[used++] = (jbyte)((i - start) >> 8);
        packed[used++] = (jbyte)(i - start);
        packed[used++] = v;
    }
    (*env)->ReleasePrimitiveArrayCritical(env, cells, data, JNI_ABORT);
    if (!used) return NULL;
    jbyteArray result = (*env)->NewByteArray(env, used);
    if (result) (*env)->SetByteArrayRegion(env, result, 0, used, packed);
    return result;
}

typedef struct {
    jlong id;
    int index;
} entry;

static entry *lookup(entry *table, uint32_t mask, jlong id) {
    uint64_t key = (uint64_t)id;
    key = (key ^ (key >> 33)) * UINT64_C(0xff51afd7ed558ccd);
    uint32_t i = (uint32_t)(key ^ (key >> 33)) & mask;
    while (table[i].index && table[i].id != id) i = (i + 1) & mask;
    return &table[i];
}

/* Negative roots hold component size until the output pass. */
static int root(jint *parents, int i) {
    while (parents[i] >= 0) {
        int p = parents[i];
        if (parents[p] >= 0) parents[i] = parents[p];
        i = p;
    }
    return i;
}

JNIEXPORT jintArray JNICALL Java_io_github_rwpp_api_aoi_rwml_NativeBroadphaseJni_components(
    JNIEnv *env, jclass klass, jlongArray ids, jlongArray edges) {
    (void)klass;
    if (!ids || !edges) return NULL;
    int count = (*env)->GetArrayLength(env, ids);
    int length = (*env)->GetArrayLength(env, edges);
    if ((length & 1) || count > 1048576) return NULL;
    jintArray result = (*env)->NewIntArray(env, count);
    if (!result || !count) return result;
    uint32_t slots = 1;
    while (slots < 2u * (uint32_t)count) slots *= 2;
    entry *table = calloc(slots, sizeof(*table));
    jint *parents = malloc((size_t)count * sizeof(*parents));
    if (!table || !parents) {
        jclass oom = (*env)->FindClass(env, "java/lang/OutOfMemoryError");
        if (oom) (*env)->ThrowNew(env, oom, "combat components");
        goto done;
    }
    /* Stream edges instead of pinning the heap for a full world snapshot. */
    enum { CHUNK = 1024 };
    jlong buf[CHUNK];
    for (int i = 0; i < count;) {
        int n = count - i < CHUNK ? count - i : CHUNK;
        (*env)->GetLongArrayRegion(env, ids, i, n, buf);
        if ((*env)->ExceptionCheck(env)) goto done;
        for (int k = 0; k < n; ++k) {
            *lookup(table, slots - 1, buf[k]) = (entry){buf[k], i + k + 1};
            parents[i + k] = -1;
        }
        i += n;
    }
    for (int i = 0; i < length;) {
        int n = length - i < CHUNK ? length - i : CHUNK;
        (*env)->GetLongArrayRegion(env, edges, i, n, buf);
        if ((*env)->ExceptionCheck(env)) goto done;
        for (int k = 0; k < n; k += 2) {
            int a = lookup(table, slots - 1, buf[k])->index - 1;
            int b = lookup(table, slots - 1, buf[k+1])->index - 1;
            if (a < 0 || b < 0) continue;
            a = root(parents, a);
            b = root(parents, b);
            if (a == b) continue;
            if (parents[a] > parents[b]) { int swap = a; a = b; b = swap; }
            parents[a] += parents[b];
            parents[b] = a;
        }
        i += n;
    }
    for (int i = 0; i < count; ++i) if (parents[i] >= 0) parents[i] = root(parents, i);
    for (int i = 0; i < count; ++i) if (parents[i] < 0) parents[i] = i;
    (*env)->SetIntArrayRegion(env, result, 0, count, parents);
done:
    free(parents);
    free(table);
    return result;
}

/* The engine owns a byte[][]; arraycopy flattens it before one bounded SIMD pass. */
JNIEXPORT void JNICALL Java_io_github_rwpp_api_aoi_rwml_NativeBroadphaseJni_clampFog(
    JNIEnv *env, jclass klass, jbyteArray grid) {
    (void)klass;
    if (!grid) return;
    int count = (*env)->GetArrayLength(env, grid);
    jbyte *cells = (*env)->GetPrimitiveArrayCritical(env, grid, NULL);
    if (!cells) return;
    int i = 0;
#if defined(_M_X64) || defined(__SSE2__)
    for (; i+16 <= count; i+=16) {
        __m128i v = _mm_loadu_si128((const __m128i *)(cells+i));
        v = _mm_andnot_si128(_mm_cmpgt_epi8(_mm_setzero_si128(), v), v);
        _mm_storeu_si128((__m128i *)(cells+i), _mm_min_epu8(v, _mm_set1_epi8(10)));
    }
#endif
    for (; i < count; ++i) cells[i] = cells[i] < 0 ? 0 : cells[i] > 10 ? 10 : cells[i];
    (*env)->ReleasePrimitiveArrayCritical(env, grid, cells, 0);
}
