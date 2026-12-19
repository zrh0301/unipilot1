#include <jni.h>
#include <string.h>
#include "public_match.h"
_Static_assert(sizeof(jlong) == sizeof(uint64_t), "JNI requires 64-bit words");
JNIEXPORT jlongArray JNICALL Java_cn_unipilot_core_PublicCandidateMatcher_nativeIntersect
  (JNIEnv *env, jclass type, jlongArray left, jlongArray right) {
    (void)type;
    if (left == NULL || right == NULL) return NULL;
    const jsize n = (*env)->GetArrayLength(env, left);
    if (n != (*env)->GetArrayLength(env, right) || n > 64) return NULL;
    jlongArray result = (*env)->NewLongArray(env, n);
    if (result == NULL || n == 0) return result;
    jlong java_left[64], java_right[64], java_out[64];
    uint64_t a[64], b[64], out[64];
    const size_t bytes = (size_t)n * sizeof(uint64_t);
    (*env)->GetLongArrayRegion(env, left, 0, n, java_left);
    if ((*env)->ExceptionCheck(env)) return NULL;
    (*env)->GetLongArrayRegion(env, right, 0, n, java_right);
    if ((*env)->ExceptionCheck(env)) return NULL;
    /* memcpy preserves the bit pattern across signed JNI words without aliasing assumptions. */
    memcpy(a, java_left, bytes);
    memcpy(b, java_right, bytes);
    if (up_public_intersect(a, b, out, (size_t)n) != 0) return NULL;
    memcpy(java_out, out, bytes);
    (*env)->SetLongArrayRegion(env, result, 0, n, java_out);
    return (*env)->ExceptionCheck(env) ? NULL : result;
}
