#include <jni.h>
#include <limits.h>

/* Same reverse Dijkstra ordering as RoomFlowField. Keep the heap compatible
 * with repair(), including -1 for unvisited and -2 for settled cells. */
typedef struct {
    jint *heap, *pos, *dist;
    int size, count;
} frontier;

static inline int earlier(const frontier *q, int a, int b) {
    return q->dist[a] < q->dist[b] || (q->dist[a] == q->dist[b] && a < b);
}

static inline void put(frontier *q, int index, int cell) {
    q->heap[index] = cell;
    q->pos[cell] = index;
}

static inline int push(frontier *q, int cell) {
    int i = q->pos[cell];
    if (i == -1) i = q->size++;
    if ((unsigned)i >= (unsigned)q->size || q->size > q->count) return 0;
    while (i > 0) {
        int p = (i - 1) / 2;
        int prev = q->heap[p];
        if ((unsigned)prev >= (unsigned)q->count) return 0;
        if (!earlier(q, cell, prev)) break;
        put(q, i, prev);
        i = p;
    }
    put(q, i, cell);
    return 1;
}

static inline int pop(frontier *q) {
    int result = q->heap[0], tail = q->heap[--q->size];
    if ((unsigned)result >= (unsigned)q->count || (unsigned)tail >= (unsigned)q->count) return -1;
    q->pos[result] = -2;
    if (q->size) {
        int i = 0;
        while (2*i+1 < q->size) {
            int child = 2*i+1, best = q->heap[child];
            if ((unsigned)best >= (unsigned)q->count) return -1;
            if (child+1 < q->size) {
                int right = q->heap[child+1];
                if ((unsigned)right >= (unsigned)q->count) return -1;
                if (earlier(q, right, best)) { best = right; ++child; }
            }
            if (!earlier(q, best, tail)) break;
            put(q, i, best);
            i = child;
        }
        put(q, i, tail);
    }
    return result;
}

static inline int relax(frontier *q, jint *toward, int i, int n, int cost) {
    if (q->pos[n] == -2 || cost >= q->dist[n]) return 1;
    q->dist[n] = cost;
    toward[n] = i;
    return push(q, n);
}

static int expand(int width, int h, int start, int budget, const jbyte *terrain, const jbyte *buildings,
                  jint *distance, jint *toward, jint *heap, jint *position,
                  jint *first, jint *history, jint *state) {
    frontier q = {heap, position, distance, state[0], width * h};
    int settled = state[1], from = state[2], until = state[3], max_step = state[4];
    if (q.size < 0 || q.size > q.count || settled < 0 || settled > q.count ||
        from < 0 || from > until || until > settled) return -1;
    const int wrap_x = state[5] & 1, wrap_y = state[5] & 2;
    int used = 0;
    while (used < budget && (from < until || q.size) && position[start] != -2) {
        int replay = from < until;
        int i = replay ? history[from++] : pop(&q);
        if ((unsigned)i >= (unsigned)q.count || distance[i] < 0 || distance[i] > INT_MAX - 150) return -1;
        int x = i / h, y = i % h;
        if (!replay) {
            if (settled >= q.count) return -1;
            history[settled++] = i;
            int block = (x >> 4) * ((h+15) >> 4) + (y >> 4);
            if (first[block] == INT_MAX) first[block] = distance[i];
        }
        /* Reuse all four cardinal tests for the wall penalty and diagonals. */
#define OPEN(n) (terrain[n] != -1 && buildings[n] != -1)
        int left = x > 0 && OPEN(i-h), right = x+1 < width && OPEN(i+h);
        int up = y > 0 && OPEN(i-1), down = y+1 < h && OPEN(i+1);
        /* Portals are cardinal only. A diagonal must still have both local sides. */
        int l = x > 0 ? i-h : i+(width-1)*h, r = x+1 < width ? i+h : i-(width-1)*h;
        int u = y > 0 ? i-1 : i+h-1, d = y+1 < h ? i+1 : i-h+1;
        int west = left || (wrap_x && x == 0 && OPEN(l));
        int east = right || (wrap_x && x+1 == width && OPEN(r));
        int north = up || (wrap_y && y == 0 && OPEN(u));
        int south = down || (wrap_y && y+1 == h && OPEN(d));
        int step = (terrain[i] > 0 ? terrain[i] : 0) + ((west && east && north && south) ? 0 : 8);
        if (step+14 > max_step) max_step = step+14;
        int base = distance[i] + step;
#define EDGE(condition, n, weight) do { if ((condition) && !relax(&q, toward, i, n, base + weight)) return -1; } while (0)
        EDGE(left && up && OPEN(i-h-1), i-h-1, 14);
        EDGE(west, l, 10);
        EDGE(left && down && OPEN(i-h+1), i-h+1, 14);
        EDGE(north, u, 10);
        EDGE(south, d, 10);
        EDGE(right && up && OPEN(i+h-1), i+h-1, 14);
        EDGE(east, r, 10);
        EDGE(right && down && OPEN(i+h+1), i+h+1, 14);
#undef EDGE
#undef OPEN
        ++used;
    }
    state[0] = q.size;
    state[1] = settled;
    state[2] = from;
    state[4] = max_step;
    return used;
}

JNIEXPORT jint JNICALL Java_io_github_rwpp_api_aoi_rwml_NativeBroadphaseJni_expand(
    JNIEnv *env, jclass klass, jint width, jint h, jint start, jint budget, jbyteArray terrain,
    jbyteArray buildings, jintArray distance, jintArray toward, jintArray heap, jintArray position,
    jintArray first, jintArray history, jintArray state) {
    (void)klass;
    if (width < 1 || h < 1 || (jlong)width * h > 1000000 ||
        start < 0 || start >= width*h || budget < 1 || budget > 4096) return -1;
    jarray arrays[] = {terrain, buildings, distance, toward, heap, position, first, history, state};
    int n = width*h, blocks = ((width+15) >> 4) * ((h+15) >> 4);
    int minimum[] = {n, n, n, n, n, n, blocks, n, 6};
    void *data[9];
    for (int i = 0; i < 9; ++i)
        if (!arrays[i] || (*env)->GetArrayLength(env, arrays[i]) < minimum[i]) return -1;
    int pinned = 0, result = -1;
    for (; pinned < 9; ++pinned) {
        data[pinned] = (*env)->GetPrimitiveArrayCritical(env, arrays[pinned], NULL);
        if (!data[pinned]) goto done;
    }
    result = expand(width, h, start, budget, data[0], data[1], data[2], data[3],
                    data[4], data[5], data[6], data[7], data[8]);
done:
    while (pinned > 0) {
        --pinned;
        (*env)->ReleasePrimitiveArrayCritical(env, arrays[pinned], data[pinned], pinned < 2 ? JNI_ABORT : 0);
    }
    return result;
}
