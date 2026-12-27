/* Standalone correctness test. Compile with the JNI and generated header
 * include paths used by library/build.sh. No JVM or library loading needed. */
#include "../native/triples.c"
#include <stdio.h>
#include <stdlib.h>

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

static jchar *input(jint n) {
    /* Exact length also makes overreads visible in sanitizer builds. */
    jchar *s = malloc((size_t)n * sizeof *s);
    if (!s) abort();
    return s;
}

static void plant(jchar *s, jint i, const char *word) {
    for (int k = 0; k < 3; k++) s[i+k] = (jchar)word[k];
}

static void verify(Scanner run, const jchar *s, jint n, jint from, const char *word) {
    const jint packed = word[0] | (word[1] << 8) | (word[2] << 16);
    const jint limit = n - 2;
    cases++;
    while (from < limit) {
        const jint end = limit-from > WINDOW ? from + WINDOW : limit;
        struct { uint64_t left; Results data; uint64_t right; } frame;
        const uint64_t guard = UINT64_C(0xdeadbeefcab01234);
        frame.left = frame.right = guard;
        frame.data.size = 0;
        for (int i = 0; i < CAP; i++) frame.data.hits[i] = -1;
        jint next = run(s, from, end, packed, &frame.data);
        batches++;
        if (frame.left != guard || frame.right != guard)
            fail("results buffer overrun", from, end, next);
        if (next <= from || next > end || frame.data.size < 0 || frame.data.size > CAP)
            fail("invalid progress", from, end, next);
        if (next != end && frame.data.size != CAP) fail("premature return", from, end, next);
        int count = 0;
        for (jint i = from; i < next; i++) {
            if (s[i] == word[0] && s[i+1] == word[1] && s[i+2] == word[2]) {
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

static void check(const char *name, Scanner run) {
    kernel = name;
    seed = UINT32_C(0x9e3779b9);
    cases = batches = full = events = 0;

    /* Every lane, every possible alignment modulo 64 bytes, every residue
     * against the last legal start and all three high-byte aliases. */
    for (int off = 0; off < 32; off++) {
        for (int lane = 0; lane < 32; lane++) {
            jint n = off + 64 + lane + 3;
            jchar *s = input(n);
            for (jint i = 0; i < n; i++) s[i] = 0xdfff;
            plant(s, off + lane, "tH7");
            plant(s, n - 3, "tH7");
            for (int k = 0; k < 3; k++) {
                plant(s, off + 32 + 5*k, "tH7");
                s[off + 32 + 5*k + k] |= 0x100;
            }
            verify(run, s, n, off, "tH7");
            free(s);
        }
    }

    /* Exhaust dense lanes at capacity, continuation and exact end boundaries. */
    const jint edges[] = {3, 8, 16, 32, 64, CAP, CAP*2, WINDOW, WINDOW*2};
    for (size_t k = 0; k < sizeof edges / sizeof edges[0]; k++) {
        for (int delta = -3; delta <= 3; delta++) {
            jint n = edges[k] + 2 + delta;
            jchar *s = input(n);
            for (jint i = 0; i < n; i++) s[i] = 'a';
            verify(run, s, n, 0, "aaa");
            verify(run, s, n, 0, "aab");
            for (jint i = 1; i < n; i += 2) s[i] = 'b';
            verify(run, s, n, 0, "aba");
            free(s);
        }
    }

    /* Nonzero cursors, mixtures of real hits, arbitrary UTF-16 (including
     * unpaired surrogates), and false matches with identical low bytes. */
    const char *words[] = {"the", "aba", "aaa", "B7Z", "aei", "zZZ"};
    for (int j = 0; j < 512; j++) {
        const char *word = words[rnd() % 6];
        jint off = (jint)(rnd() % 47);
        jint n = off + 3 + (jint)(rnd() % 8192);
        jchar *s = input(n);
        for (jint i = 0; i < n; i++) {
            uint32_t v = rnd();
            s[i] = (v & 1) ? (jchar)word[(v >> 1) % 3] : (jchar)(v >> 16);
        }
        for (jint i = off; i + 2 < n; i += 3 + (jint)(rnd() % 9)) {
            plant(s, i, word);
            if (rnd() & 1) s[i + rnd()%3] ^= 0x8000;
        }
        verify(run, s, n, off, word);
        free(s);
    }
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
    if (__builtin_cpu_supports("avx512vbmi") && __builtin_cpu_supports("avx512bw") && __builtin_cpu_supports("avx512f"))
        check("sparse64", sparse64);
#endif
    return 0;
}
