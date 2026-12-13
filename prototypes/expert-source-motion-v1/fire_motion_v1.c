/* Pointify fire-tip motion v1. This offline ABI is not a Recipe V2 effect. */
#include <stddef.h>
#include <stdint.h>
#include <string.h>

enum { EDGE = 18, N = EDGE * EDGE, BYTES = N * 4, FRAME_COUNT = 6 };
static const int phase[FRAME_COUNT] = {0, 1, 2, 0, -1, -2};
static const int delays_cs[FRAME_COUNT] = {11, 8, 10, 12, 8, 10};

/* Exact canonical subject labels from the pinned recipe vocabulary and no aliases. */
int pointify_fire_v1_subject(const char *subject, size_t length) {
    if (!subject) return 0;
    if (length == 4 && memcmp(subject, "fire", 4) == 0) return 1;
    if (length == 5 && memcmp(subject, "flame", 5) == 0) return 2;
    return 0;
}

int pointify_fire_v1_delays(int *out, size_t n) {
    if (!out || n != FRAME_COUNT) return 0;
    memcpy(out, delays_cs, sizeof(delays_cs));
    return FRAME_COUNT;
}

static int interior(int x, int y) {
    return x >= 1 && x <= 16 && y >= 1 && y <= 16;
}

static int connected(const uint8_t *rgba) {
    int queue[N], tail = 0, count = 0;
    uint8_t seen[N] = {0};
    for (int i = 0; i < N; i++) {
        if (rgba[i * 4 + 3]) {
            if (!count) {
                queue[tail++] = i;
                seen[i] = 1;
            }
            count++;
        }
    }
    for (int head = 0; head < tail; head++) {
        int p = queue[head], x = p % EDGE, y = p / EDGE;
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (!interior(x + dx, y + dy)) continue;
                int j = p + dy * EDGE + dx;
                if (rgba[j * 4 + 3] && !seen[j]) {
                    seen[j] = 1;
                    queue[tail++] = j;
                }
            }
        }
    }
    return tail > 0 && tail == count;
}

static int near_fixed(const uint8_t *rgba, const uint8_t *mask, int x, int y) {
    for (int dy = -1; dy <= 1; dy++) {
        for (int dx = -1; dx <= 1; dx++) {
            if (!interior(x + dx, y + dy)) continue;
            int i = (y + dy) * EDGE + x + dx;
            if (rgba[i * 4 + 3] && !mask[i]) return 1;
        }
    }
    return 0;
}

/* Caller supplies exact vetted fire recipe eligibility; geometry alone does not classify art.
 * Output must be separate from source. A declined call leaves output untouched. */
int pointify_fire_v1(const uint8_t *src, size_t source_len, int eligible,
                     int hot_x, int hot_y, uint8_t *out, size_t output_len) {
    if (!src || !out || source_len != BYTES || output_len != FRAME_COUNT * BYTES ||
        (eligible != 1 && eligible != 2) || !interior(hot_x, hot_y)) return 0;
    uint8_t frames[FRAME_COUNT][BYTES], mask[N] = {0};
    int weights[EDGE] = {0}, weighted = 0, qualified = 0, center = 0, movable = 0;
    for (int y = 0; y < EDGE; y++) {
        int row = 0;
        for (int x = 0; x < EDGE; x++) {
            const uint8_t *p = src + (y * EDGE + x) * 4;
            if (p[3] != 0 && (p[3] != 255 || !interior(x, y))) return 0;
            if (y >= 11 && y <= 15 && p[3] == 255 &&
                p[0] >= 190 && p[1] >= 110 && p[2] < 140) {
                row++; weights[x]++; weighted++;
            }
        }
        if (row >= 6) qualified++;
    }
    if (qualified < 3 || !connected(src)) return 0;
    for (int acc = 0; center < EDGE; center++) {
        acc += weights[center];
        if (acc > weighted / 2) break;
    }
    for (int y = 1; y <= 8; y++) {
        for (int x = 1; x <= 16; x++) {
            int i = y * EDGE + x;
            if (x >= center - 3 && x <= center + 2 && src[i * 4 + 3]) {
                mask[i] = 1;
                movable++;
            }
        }
    }
    int hotspot = hot_y * EDGE + hot_x;
    if (movable < 4 || mask[hotspot] || !near_fixed(src, mask, center, 9)) return 0;

    for (int f = 0; f < FRAME_COUNT; f++) {
        memcpy(frames[f], src, BYTES);
        uint8_t pending[N] = {0};
        for (int x = 1; x <= 16; x++) {
            for (int y = 1; y <= 8; y++) {
                int i = y * EDGE + x;
                if (!mask[i]) continue;
                memset(frames[f] + i * 4, 0, 4);
            }
        }
        for (int x = 1; x <= 16; x++) {
            for (int y = 1; y <= 8; y++) {
                int i = y * EDGE + x;
                if (!mask[i]) continue;
                int phase_abs = phase[f] < 0 ? -phase[f] : phase[f];
                int rise = 9 - y;
                int shift = (phase_abs * rise + 3) / 7;
                int x2 = x + (phase[f] < 0 ? -shift : shift);
                int y2 = y + (phase[f] == 2 ? (rise + 3) / 8 : 0);
                if (!interior(x2, y2)) return 0;
                int j = y2 * EDGE + x2;
                if (src[j * 4 + 3] && !mask[j]) continue;
                if (j == hotspot) return 0;
                pending[j] = 1;
                memcpy(frames[f] + j * 4, src + i * 4, 4);
            }
        }
        int visible = 0, attached = 0;
        for (int j = 0; j < N; j++) {
            if (pending[j]) {
                visible++;
                attached |= near_fixed(src, mask, j % EDGE, j / EDGE);
            }
        }
        if (visible < 3 || visible < (movable + 1) / 2 || !attached ||
            !connected(frames[f])) return 0;
    }
    if (memcmp(frames[0], src, BYTES) != 0) return 0;
    int unique = 1;
    for (int i = 1; i < FRAME_COUNT; i++) {
        int seen = 0;
        for (int j = 0; j < i; j++) seen |= memcmp(frames[i], frames[j], BYTES) == 0;
        if (!seen) unique++;
    }
    if (unique < 3) return 0;
    memcpy(out, frames, sizeof(frames));
    return FRAME_COUNT;
}

