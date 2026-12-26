/* Differential test for every supported native implementation. Use the same
 * generated and JNI include paths as build.sh. No running JVM is required. */
#include "../native/wide.c"
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static uint32_t seed;
static int cases, batches, full, events;
static const char *kernel;

static uint32_t rnd(void) {
    seed ^= seed << 13;
    seed ^= seed >> 17;
    seed ^= seed << 5;
    return seed;
}

static void fail(const char *message, jint from, jint end, jint where) {
    fprintf(stderr, "%s case %d range [%d,%d) at %d: %s\n",
            kernel, cases, (int)from, (int)end, (int)where, message);
    exit(1);
}

/* Exact allocations make overreads at the last legal start visible to ASan. */
static jchar *input(jint n) {
    jchar *s = malloc((size_t)n * sizeof *s);
    if (!s) abort();
    return s;
}

static void plant(jchar *s, jint capacity, jint i, const jchar *word, jint len) {
    if (i < 0 || len < 0 || len > capacity || i > capacity - len) abort();
    for (jint j = 0; j < len; ++j) s[i + j] = word[j];
}

static void verify(Scanner run, const jchar *s, jint n, jint from,
                   const jchar *word, jint len) {
    const jint limit = n - len + 1;
    cases++;
    while (from < limit) {
        const jint end = limit - from > WINDOW ? from + WINDOW : limit;
        struct { uint64_t left; Results data; uint64_t right; } frame;
        const uint64_t guard = UINT64_C(0xdeadbeefcab01234);
        frame.left = frame.right = guard;
        frame.data.size = 0;
        for (int i = 0; i < CAP; i++) frame.data.hits[i] = -1;
        jint next = run(s, from, end, word, len, &frame.data);
        batches++;
        if (frame.left != guard || frame.right != guard)
            fail("results buffer overrun", from, end, next);
        if (next <= from || next > end || frame.data.size < 0 || frame.data.size > CAP)
            fail("invalid progress", from, end, next);
        if (next != end && frame.data.size != CAP)
            fail("premature return", from, end, next);
        int count = 0;
        for (jint i = from; i < next; i++) {
            jint k = 0;
            while (k < len && s[i + k] == word[k]) k++;
            if (k == len) {
                if (count >= frame.data.size || frame.data.hits[count] != i)
                    fail("missing or unordered hit", from, end, i);
                count++;
            }
        }
        if (count != frame.data.size) fail("unexpected extra hit", from, end, next);
        events += count;
        if (next < end) full++;
        from = next;
    }
}

static void lanes(Scanner run) {
    /* A match in every lane of a 128-start block, all cursor residues modulo
     * 64 bytes, a high-byte impostor, and a hit at the last legal start. */
    const jchar word[] = {0x590f, 0x6d1b, 0x514b, 0x00b7, 0x798f, 0x5c14, 0x6469, 0x65af};
    for (jint off = 0; off < 32; off++) {
        for (jint lane = 0; lane < 128; lane++) {
            jint n = off + 192 + lane + 8;
            jchar *s = input(n);
            for (jint i = 0; i < n; i++) s[i] = 0xdfff;
            plant(s, n, off + lane, word, 8);
            plant(s, n, off + 143, word, 8);
            s[off + 143 + lane % 8] ^= 0x0100;
            plant(s, n, n - 8, word, 8);
            verify(run, s, n, off, word, 8);
            free(s);
        }
    }
}

static void edges(Scanner run) {
    const jint widths[] = {4, 7, 8, 9, 16, 31, 32};
    const jint starts[] = {4, 8, 16, 32, 64, 128, CAP, 2 * CAP, WINDOW, 2 * WINDOW};
    for (size_t w = 0; w < sizeof widths / sizeof widths[0]; w++) {
        jint len = widths[w];
        jchar *word = input(len);
        for (size_t j = 0; j < sizeof starts / sizeof starts[0]; j++) {
            for (jint delta = -3; delta <= 3; delta++) {
                jint n = starts[j] + delta + len - 1;
                jchar *s = input(n);
                for (jint i = 0; i < n; i++) s[i] = 0x4e00;
                for (jint k = 0; k < len; k++) word[k] = 0x4e00;
                /* Every start matches. Then both endpoints match at every
                 * start but verification must reject the interior mismatch. */
                verify(run, s, n, 0, word, len);
                word[len - 2] ^= 0x100;
                verify(run, s, n, 0, word, len);
                /* Alternating overlaps including a nonzero resume cursor. */
                for (jint i = 1; i < n; i += 2) s[i] = 0x4e01;
                for (jint k = 0; k < len; k++) word[k] = s[k];
                verify(run, s, n, n > len ? 1 : 0, word, len);
                free(s);
            }
        }
        free(word);
    }
}

static void mixed(Scanner run) {
    for (jint len = 4; len <= 32; len++) {
        jchar *word = input(len);
        for (int trial = 0; trial < 32; trial++) {
            /* Arbitrary UTF-16, including isolated surrogate halves and zero. */
            for (jint k = 0; k < len; k++) word[k] = (jchar)rnd();
            word[trial % len] = (trial & 1) ? 0xd800 : 0;
            jint off = (jint)(rnd() % 47);
            jint n = off + len + (jint)(rnd() % 8192);
            jchar *s = input(n);
            for (jint i = 0; i < n; i++)
                s[i] = (trial & 2) ? word[0] : (jchar)rnd();
            for (jint i = off; i <= n - len; i += len + (jint)(rnd() % 11)) {
                plant(s, n, i, word, len);
                if (rnd() & 1) s[i + rnd() % len] ^= 0x8000;
            }
            verify(run, s, n, off, word, len);
            free(s);
        }
        /* Sparse matches on either side of a loan boundary, including the
         * last start whose verification needs all len - 1 lookahead units. */
        jint n = 2 * WINDOW + len + 47;
        jchar *s = input(n);
        for (jint i = 0; i < n; i++) s[i] = 0xffff;
        for (jint k = 0; k < len; k++) word[k] = (jchar)(0x5400 + k);
        plant(s, n, 0, word, len);
        plant(s, n, WINDOW - 1, word, len);
        plant(s, n, 2 * WINDOW, word, len);
        plant(s, n, n - len, word, len);
        verify(run, s, n, 0, word, len);
        free(s);
        free(word);
    }
}

static void check(const char *name, Scanner run) {
    kernel = name;
    seed = UINT32_C(0x9e3779b9);
    cases = batches = full = events = 0;
    lanes(run);
    edges(run);
    mixed(run);
    if (!full || !events) fail("insufficient exercise", 0, 0, 0);
    printf("PASS %s cases=%d batches=%d continuations=%d hits=%d\n",
           kernel, cases, batches, full, events);
}

int main(void) {
    check("tail", tail);
#if defined(__aarch64__) && !defined(__AARCH64EB__)
    check("neon", neon);
#elif defined(__x86_64__)
    if (__builtin_cpu_supports("avx2")) check("avx2", avx2);
    if (__builtin_cpu_supports("avx512f") && __builtin_cpu_supports("avx512bw"))
        check("avx512", avx512);
#endif
    return 0;
}
