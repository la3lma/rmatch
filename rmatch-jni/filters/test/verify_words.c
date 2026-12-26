/* Compile as test/verify_words.c with the same header paths as verify.c. */
#include "../native/structures.c"
#include <stdio.h>
#include <stdlib.h>

static uint32_t rng = UINT32_C(0x49ef5301);
static unsigned cases, calls, resumes, hits;

static uint32_t draw(void) {
    rng ^= rng << 13;
    rng ^= rng >> 17;
    rng ^= rng << 5;
    return rng;
}

static void fail(const char *why, int at, int id) {
    fprintf(stderr, "case %u seed %08x start %d slot %d: %s\n",
            cases, (unsigned)rng, at, id, why);
    exit(EXIT_FAILURE);
}

/* Check the complete set of IDs at every start, without relying on hash
 * order, implementation-specific keys, or the scanner's equality check. */
static void oracle(const WordPlan *p, int count, const jchar *s,
                   int from, int next, int row) {
    int seen[WORDS] = {0};
    for (int at = from; at < next; ++at) {
        while (row < p->used && p->pairs[2*row] == at) {
            int id = p->pairs[2*row+1];
            if (id < 0 || id >= count) fail("bad ID", at, id);
            if (seen[id] == at+1) fail("duplicate", at, id);
            seen[id] = at+1;
            ++row;
            ++hits;
        }
        for (int id = 0; id < count; ++id) {
            const jchar *v = p->data[id];
            int j = 0;
            if (p->total-at >= v[0])
                while (j < v[0] && s[at+j] == v[1+j]) ++j;
            if ((seen[id] == at+1) != (j == v[0]))
                fail(j == v[0] ? "missing" : "false match", at, id);
        }
    }
    if (row != p->used) fail("extra or unordered start", next, -1);
}

static void check(WordPlan *p, int count, const jchar *s, int from, int prefill) {
    ++cases;
    if (!build_words(p, count)) fail("build rejected valid words", from, -1);
    if (p->fanout < 1 || p->fanout > WORD_CAP || p->window < 1 || p->used)
        fail("invalid plan", from, -1);
    const int limit = p->total-3, threshold = WORD_CAP-p->fanout;
    p->used = prefill ? threshold : 0;
    while (from < limit) {
        int old = p->used;
        for (int j = 0; j < 2*WORD_CAP; ++j) p->pairs[j] = -1234-j;
        int end = limit-from > p->window ? from+p->window : limit;
        int next = scan_words(p, s, from, end);
        ++calls;
        if (next <= from || next > end || p->used < old || p->used > WORD_CAP)
            fail("invalid progress or count", from, -1);
        if (next < end) {
            if (p->used <= threshold) fail("unexplained stop", next, -1);
            ++resumes;
        }
        for (int j = 0; j < 2*WORD_CAP; ++j)
            if ((j < 2*old || j >= 2*p->used) && p->pairs[j] != -1234-j)
                fail("overwrote old pairs or unused space", from, j);
        oracle(p, count, s, from, next, old);
        from = next;
        if (p->used > threshold) p->used = 0;
    }
}

/* Exact allocations make reads past the last four-unit key visible to ASan. */
static jchar *input(WordPlan *p, int total, jchar fill) {
    p->total = total;
    jchar *s = malloc((size_t)total * sizeof *s);
    if (!s) abort();
    for (int i = 0; i < total; ++i) s[i] = fill;
    return s;
}

static void place(jchar *s, int at, const jchar *v) {
    for (int j = 0; j < v[0]; ++j) s[at+j] = v[j+1];
}

static void aliases(WordPlan *p) {
    /* All slots have the same four-unit key. Every length from 4 to 32
     * matches the initial run. Remaining words differ only near their ends. */
    const int lengths = WORD_STRIDE-4;
    for (int id = 0; id < WORDS; ++id) {
        jchar *v = p->data[id];
        v[0] = (jchar)(id < lengths ? id+4 : WORD_STRIDE-1);
        for (int j = 1; j <= v[0]; ++j) v[j] = 'a';
        if (id >= lengths) {
            v[v[0]-1] = (jchar)('A'+id/52);
            v[v[0]] = (jchar)(id%52 < 26 ? 'A'+id%52 : 'a'+id%52-26);
        }
    }
    jchar *s = input(p, 601, 'a');
    s[277] = 0xff41;
    s[305] = 0xd800;
    s[306] = 0xdc00;
    place(s, 331, p->data[WORDS-1]);
    place(s, p->total-32, p->data[lengths]);
    check(p, WORDS, s, 0, 0);
    check(p, WORDS, s, 3, 1);
    free(s);
}

static void random_words(WordPlan *p, int count) {
    static const char chars[] = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_";
    for (int id = 0; id < count; ++id) {
        jchar *v = p->data[id];
        v[0] = (jchar)(4 + draw()%(WORD_STRIDE-4));
        for (int j = 1; j <= v[0]; ++j) v[j] = (jchar)chars[draw()%(sizeof chars-1)];
        /* Distinct words even at the shortest length. */
        v[v[0]-1] = (jchar)chars[id/63];
        v[v[0]] = (jchar)chars[id%63];
    }
}

static void varied(WordPlan *p) {
    for (int trial = 0; trial < 48; ++trial) {
        int count = trial == 0 ? WORDS : 128+(int)(draw()%257);
        random_words(p, count);
        int off = trial%32;
        jchar *s = input(p, 350+(int)(draw()%256), 0);
        for (int j = 0; j < p->total; ++j) s[j] = (jchar)draw();
        for (int at = off; at+2*WORD_STRIDE < p->total; at += WORD_STRIDE) {
            const jchar *v = p->data[draw()%count];
            place(s, at, v);
            if (at != off && (draw() & 1)) s[at+draw()%v[0]] ^= 0x100;
        }
        const jchar *last = p->data[count-1];
        place(s, p->total-last[0], last);
        check(p, count, s, off, trial%2);
        free(s);
    }
}

static void tails(WordPlan *p) {
    random_words(p, 128);
    jchar *v = p->data[0];
    for (int j = 1; j < WORD_STRIDE; ++j) v[j] = (jchar)"b_09"[j%4];
    for (int n = 4; n < WORD_STRIDE; ++n) {
        v[0] = (jchar)n;
        int off = n%13;
        jchar *s = input(p, off+n, 0xffff);
        place(s, off, v);
        check(p, 128, s, off, 1);
        s[p->total-1] ^= 0x8000;
        check(p, 128, s, off, 0);
        free(s);
    }
    v[0] = WORD_STRIDE-1;
    jchar *s = input(p, 33001, 0xdfff);
    place(s, 16383, v);
    place(s, 32760, v);
    for (int j = 0; j < v[0]; ++j) {
        int at = j*WORD_STRIDE;
        place(s, at, v);
        s[at+j] ^= 256;
    }
    for (int j = 0; j < v[0]-1; ++j) s[p->total-v[0]+1+j] = v[j+1];
    check(p, 128, s, 0, 0);
    free(s);
    v[0] = 3;
    if (build_words(p, 128)) fail("short word accepted", 0, 0);
    v[0] = WORD_STRIDE;
    if (build_words(p, 128)) fail("oversized word accepted", 0, 0);
}

int main(void) {
    WordPlan *p = calloc(1, sizeof *p);
    if (!p) abort();
    aliases(p);
    varied(p);
    tails(p);
    free(p);
    if (!resumes || hits <= 2*WORD_CAP) fail("missing continuation coverage", 0, -1);
    printf("PASS words cases=%u calls=%u resumptions=%u hits=%u\n",
           cases, calls, resumes, hits);
    return 0;
}
