#include "rw_broadphase.h"
#include <math.h>
#include <stdlib.h>
#include <string.h>

typedef struct cell_entry { int64_t x, y; int32_t head; uint32_t used; } cell_entry;
static int pair_compare(const void *left, const void *right) {
    const rw_broadphase_pair *a = left, *b = right;
    if (a->first < b->first) return -1;
    if (a->first > b->first) return 1;
    return a->second < b->second ? -1 : a->second > b->second;
}

static uint64_t mix64(uint64_t value) {
    value ^= value >> 30; value *= UINT64_C(0xbf58476d1ce4e5b9);
    value ^= value >> 27; value *= UINT64_C(0x94d049bb133111eb);
    return value ^ (value >> 31);
}
static uint64_t cell_hash(int64_t x, int64_t y) {
    return mix64((uint64_t)x ^ (mix64((uint64_t)y) + UINT64_C(0x9e3779b97f4a7c15)));
}
static uint32_t next_power_two(uint32_t value) {
    uint32_t result = 1;
    while (result < value && result <= UINT32_MAX / 2u) result <<= 1;
    return result;
}
static int64_t cell_coord(float value, float cell_size) {
    return (int64_t)floorf(value / cell_size);
}
static float wrapped_delta(float delta, float extent) {
    if (!(extent > 0.0f) || !isfinite(extent)) return delta;
    float half = extent * 0.5f;
    if (delta > half) delta -= extent;
    else if (delta < -half) delta += extent;
    return delta;
}
static cell_entry *find_cell(cell_entry *table, uint32_t mask, int64_t x, int64_t y, int create) {
    uint32_t slot = (uint32_t)cell_hash(x, y) & mask;
    for (;;) {
        cell_entry *entry = &table[slot];
        if (!entry->used) {
            if (!create) return NULL;
            entry->used = 1; entry->x = x; entry->y = y; entry->head = -1;
            return entry;
        }
        if (entry->x == x && entry->y == y) return entry;
        slot = (slot + 1u) & mask;
    }
}
/* A wrapped seam can touch the same bucket more than once on small maps.
 * Union the axis buckets before taking their Cartesian product. */
static int axis_cells(float position, float extent, float reach, float size, int64_t cells[9]) {
    int64_t base = cell_coord(position, size);
    cells[0] = base - 1; cells[1] = base; cells[2] = base + 1;
    if (extent <= 0.0f) return 3;
    int n = 3;
    for (int side = 0; side < 2; ++side) {
        if (side == 0 ? position - reach >= 0.0f : position + reach < extent) continue;
        float mirror = side == 0 ? position + extent : position - extent;
        int64_t other = cell_coord(mirror, size);
        for (int d = -1; d <= 1; ++d) {
            int i = 0;
            while (i < n && cells[i] != other + d) ++i;
            if (i == n) cells[n++] = other + d;
        }
    }
    return n;
}

static void sort_row(rw_broadphase_pair *row, uint32_t count) {
    if (count > 24) {
        qsort(row, count, sizeof(*row), pair_compare);
        return;
    }
    for (uint32_t i = 1; i < count; ++i) {
        int64_t value = row[i].second;
        uint32_t j = i;
        while (j && row[j-1].second > value) {
            row[j].second = row[j-1].second;
            --j;
        }
        row[j].second = value;
    }
}

static int body_compare(const void *left, const void *right) {
    const rw_broadphase_body *a = left, *b = right;
    return (a->id > b->id) - (a->id < b->id);
}

int32_t rw_broadphase_candidates(const rw_broadphase_body *bodies,
    uint32_t count, float wrap_width, float wrap_height, float cell_size,
    rw_broadphase_pair *output, uint32_t capacity) {
    if ((!bodies && count) || (!output && capacity) || cell_size < 1.0f ||
        !isfinite(cell_size) || !isfinite(wrap_width) || !isfinite(wrap_height) ||
        wrap_width < 0.0f || wrap_height < 0.0f || count > 1048576u ||
        capacity > INT32_MAX) return RW_BROADPHASE_INVALID;
    if (!count) return 0;
    float max_radius = 0;
    int sorted = 1;
    for (uint32_t i = 0; i < count; ++i) {
        const rw_broadphase_body *b = &bodies[i];
        /* Leave noncanonical wrap positions and extreme coordinates to the JVM. */
        if (b->id <= 0 || !(fabsf(b->x) <= 1.0e9f && fabsf(b->y) <= 1.0e9f) ||
            !(b->radius >= 0.0f && b->radius <= 1.0e9f) || b->layer < 0 ||
            (wrap_width > 0 && (b->x < 0 || b->x >= wrap_width || wrap_width > 1.0e7f)) ||
            (wrap_height > 0 && (b->y < 0 || b->y >= wrap_height || wrap_height > 1.0e7f)))
            return RW_BROADPHASE_INVALID;
        if (b->radius > max_radius) max_radius = b->radius;
        if (i && b->id < bodies[i-1].id) sorted = 0;
    }
    float reach = 2.0f * max_radius + 7.0f;
    if (reach > cell_size) return RW_BROADPHASE_INVALID;

    /* The game sends unique, sorted IDs. Keep unsorted C callers supported. */
    rw_broadphase_body *copy = NULL;
    if (!sorted) {
        copy = malloc(count * sizeof(*copy));
        if (!copy) return RW_BROADPHASE_ALLOCATION;
        memcpy(copy, bodies, count * sizeof(*copy));
        qsort(copy, count, sizeof(*copy), body_compare);
        bodies = copy;
    }
    uint32_t slots = next_power_two(count * 2u);
    cell_entry *cells = calloc(slots, sizeof(*cells));
    int32_t *next = malloc(count * sizeof(*next));
    int32_t result = RW_BROADPHASE_ALLOCATION;
    if (!cells || !next) goto done;
    for (uint32_t i = 0; i < count; ++i) {
        const rw_broadphase_body *b = &bodies[i];
        if (i && b->id == bodies[i-1].id) { result = RW_BROADPHASE_INVALID; goto done; }
        cell_entry *cell = find_cell(cells, slots-1, cell_coord(b->x, cell_size),
                                      cell_coord(b->y, cell_size), 1);
        next[i] = cell->head;
        cell->head = (int32_t)i;
    }
    result = 0;
    for (uint32_t i = 0; i < count; ++i) {
        const rw_broadphase_body *a = &bodies[i];
        int64_t xs[9], ys[9];
        int nx = axis_cells(a->x, wrap_width, reach, cell_size, xs);
        int ny = axis_cells(a->y, wrap_height, reach, cell_size, ys);
        int32_t start = result;
        for (int x = 0; x < nx; ++x) for (int y = 0; y < ny; ++y) {
            cell_entry *cell = find_cell(cells, slots-1, xs[x], ys[y], 0);
            if (!cell) continue;
            /* Chains are descending by ID. Either endpoint may be the scanner,
             * including when a low-ID static obstacle comes first. */
            for (int32_t j = cell->head; j > (int32_t)i; j = next[j]) {
                const rw_broadphase_body *b = &bodies[j];
                if (!(a->source || b->source) || a->layer != b->layer ||
                    a->interact_id == b->id || b->interact_id == a->id) continue;
                float limit = a->radius + b->radius + 7.0f;
                if (fabsf(wrapped_delta(a->x - b->x, wrap_width)) > limit ||
                    fabsf(wrapped_delta(a->y - b->y, wrap_height)) > limit) continue;
                if ((uint32_t)result >= capacity) { result = RW_BROADPHASE_CAPACITY; goto done; }
                output[result++] = (rw_broadphase_pair){a->id, b->id};
            }
        }
        if (result - start > 1) sort_row(output + start, (uint32_t)(result - start));
    }
done:
    free(next);
    free(cells);
    free(copy);
    return result;
}
