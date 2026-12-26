#include <stdint.h>
#include <stddef.h>
#include <string.h>
#if defined(__aarch64__) && !defined(__AARCH64EB__)
#include <arm_neon.h>
#elif defined(__x86_64__)
#include <immintrin.h>
#endif
#include "sets.h"
_Static_assert(sizeof(jchar)==2 && sizeof(jlong)==8 && sizeof(jint)==4,"JNI widths");
