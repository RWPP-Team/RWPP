#ifndef RW_BROADPHASE_H
#define RW_BROADPHASE_H
#include <stdint.h>
#if defined(_WIN32) && defined(RW_BUILD_SHARED)
#define RW_BROADPHASE_API __declspec(dllexport)
#elif defined(_WIN32) && defined(RW_USE_SHARED)
#define RW_BROADPHASE_API __declspec(dllimport)
#elif defined(__GNUC__)
#define RW_BROADPHASE_API __attribute__((visibility("default")))
#else
#define RW_BROADPHASE_API
#endif
#ifdef __cplusplus
extern "C" {
#endif

typedef struct rw_broadphase_body {
    float x, y, radius;
    int64_t id, interact_id;
    int32_t layer;
    uint32_t source;
} rw_broadphase_body;

typedef struct rw_broadphase_pair {
    int64_t first, second;
} rw_broadphase_pair;

/* IDs must be unique and positive. Wrapped coordinates must be canonical.
 * The cell size must cover twice the maximum radius plus 7. Returns the
 * lexicographically ordered pair count, or a negative RW_BROADPHASE_* error. */
RW_BROADPHASE_API int32_t rw_broadphase_candidates(const rw_broadphase_body *bodies,
    uint32_t count, float wrap_width, float wrap_height, float cell_size,
    rw_broadphase_pair *output, uint32_t capacity);

#define RW_BROADPHASE_INVALID (-10)
#define RW_BROADPHASE_ALLOCATION (-11)
#define RW_BROADPHASE_CAPACITY (-12)
#ifdef __cplusplus
}
#endif
#endif
