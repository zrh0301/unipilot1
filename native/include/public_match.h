#ifndef UNIPILOT_PUBLIC_MATCH_H
#define UNIPILOT_PUBLIC_MATCH_H
#include <stddef.h>
#include <stdint.h>
/* Local public-candidate filtering. NOT PSI or a cryptographic primitive. */
int up_public_intersect(const uint64_t *a, const uint64_t *b, uint64_t *out, size_t words);
#endif
