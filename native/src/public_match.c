#include "public_match.h"
#if defined(__ARM_NEON)
#include <arm_neon.h>
#endif
int up_public_intersect(const uint64_t *a, const uint64_t *b, uint64_t *out, size_t words) {
    size_t i = 0;
    if (words == 0) return 0;
    if (a == NULL || b == NULL || out == NULL || words > SIZE_MAX / sizeof(uint64_t)) return -1;
#if defined(__ARM_NEON)
    for (; i + 2 <= words; i += 2) {
        const uint64x2_t left = vld1q_u64(a + i);
        const uint64x2_t right = vld1q_u64(b + i);
        vst1q_u64(out + i, vandq_u64(left, right));
    }
#endif
    for (; i < words; ++i) out[i] = a[i] & b[i];
    return 0;
}
