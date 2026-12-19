#include "public_match.h"
#include <assert.h>
#include <stdio.h>
#include <string.h>
/* Reproducible test data, never cryptographic randomness. */
static uint64_t next_word(uint64_t *s) {
    *s ^= *s << 13; *s ^= *s >> 7; *s ^= *s << 17; return *s;
}
int main(void) {
    assert(up_public_intersect(NULL, NULL, NULL, 0) == 0);
    assert(up_public_intersect(NULL, NULL, NULL, 1) == -1);
    uint64_t a[64], b[64], out[64], alias[64], seed = UINT64_C(0x123456789abcdef);
    for (size_t words = 1; words <= 64; ++words) {
        for (size_t run = 0; run < 100; ++run) {
            for (size_t i = 0; i < words; ++i) { a[i] = next_word(&seed); b[i] = next_word(&seed); }
            assert(up_public_intersect(a, b, out, words) == 0);
            memcpy(alias, a, words * sizeof(uint64_t));
            assert(up_public_intersect(alias, b, alias, words) == 0);
            for (size_t i = 0; i < words; ++i) {
                assert(out[i] == (a[i] & b[i])); assert(alias[i] == out[i]);
            }
        }
    }
    puts("public matching: 6400 randomized size cases passed; not a PSI protocol");
    return 0;
}
