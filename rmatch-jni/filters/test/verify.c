/* Standalone native differential checks. No JVM or Java matcher needed. */
#include "../native/structures.c"
#include <stdio.h>
#include <stdlib.h>

static uint32_t seed;
static unsigned trials, calls, continued, emitted, deferred, selected;
static int dispatch;

static uint32_t draw(void) {
    seed ^= seed << 13;
    seed ^= seed >> 17;
    seed ^= seed << 5;
    return seed;
}

static void fail(const char *what, jint at, jint id) {
    fprintf(stderr, "%s trial %u seed %08x at %d slot %d: %s\n",
            dispatch ? "choose" : "scalar", trials, (unsigned)seed,
            (int)at, (int)id, what);
    exit(EXIT_FAILURE);
}

/* Independent specification. No compiled buckets, class table or SIMD. */
static int member(jchar c, int mask) {
    return ((mask & 1) && c >= 'a' && c <= 'z')
        || ((mask & 2) && c >= 'A' && c <= 'Z')
        || ((mask & 4) && c >= '0' && c <= '9')
        || ((mask & 8) && c == '_');
}

static jint oracle(const Entry *v, const jchar *s, jint at, jint total) {
    for (int j = 0; j < v->n; ++j)
        if (at == total || s[at++] != v->prefix[j]) return -1;
    if (v->first == 0) return at;
    if (at == total || !member(s[at], v->first)) return -1;
    const jint begin = at++;
    while (at < total && member(s[at], v->rest)) {
        ++at;
        if (at - begin > 96) return 0; /* Java must resolve even missing suffixes. */
    }
    for (int j = 0; j < v->m; ++j)
        if (at == total || s[at++] != v->suffix[j]) return -1;
    return at;
}

static void check(Plan *p, const jchar *s, jint from, jint used) {
    ++trials;
    if (!compile(p)) fail("valid plan rejected", from, -1);
    if (p->window<=0 || p->window>WINDOW) fail("oversized scan", from, -1);
    for (int r=0;r<p->count;r++) {
        int depth=1;
        for (int j=p->next[r];j;j=p->next[j-1]) {
            if (++depth>p->count) fail("cycle", from, r);
        }
        if (depth*p->window>65536) fail("oversized critical section",from,r);
    }
    Scanner run = dispatch ? choose(p) : scalar;
    if (run != scalar) ++selected;
    const jint limit = p->total - 2;
    struct { uint64_t left; Results out; uint64_t right; } frame;
    const uint64_t guard = UINT64_C(0x47bf008af100dece);
    while (from < limit) {
        const jint stop = limit-from > p->window ? from+p->window : limit;
        frame.left = frame.right = guard;
        frame.out.used = used;
        for (jint j = 0; j < CAP*3; ++j) frame.out.items[j] = -1000-j;
        const jint next = run(p, s, from, stop, &frame.out);
        ++calls;
        if (frame.left != guard || frame.right != guard)
            fail("corrupt canary", from, -1);
        if (next <= from || next > stop || frame.out.used < used || frame.out.used > CAP)
            fail("bad progress or count", from, -1);
        if (next < stop) {
            if (frame.out.used <= CAP-p->count) fail("premature stop", next, -1);
            ++continued;
        }
        for (int j = 0; j < 3*CAP; ++j)
            if ((j < 3*used || j >= 3*frame.out.used) && frame.out.items[j] != -1000-j)
                fail("write outside result range", from, j);
        /* Exact set per start. Two-unit buckets may precede wildcard slots. */
        jint row = used;
        for (jint i = from; i < next; ++i) {
            uint64_t seen = 0;
            while (row < frame.out.used && frame.out.items[row*3] == i) {
                const jint *r = frame.out.items + 3*row++;
                jint id = r[2];
                if (id < 0 || id >= p->count) fail("invalid slot", i, id);
                uint64_t bit = UINT64_C(1) << id;
                if (seen & bit) fail("duplicate result", i, id);
                seen |= bit;
                if (r[1] < 0 || r[1] != oracle(&p->rules[id], s, i, p->total))
                    fail("wrong end or continuation", i, id);
                ++emitted;
                if (r[1] == 0) ++deferred;
            }
            for (jint id = 0; id < p->count; ++id)
                if (!(seen & (UINT64_C(1) << id)) && oracle(&p->rules[id], s, i, p->total) >= 0)
                    fail("missing result", i, id);
        }
        if (row != frame.out.used) fail("extra or unordered start", next, -1);
        used = frame.out.used > CAP-p->count ? 0 : frame.out.used;
        from = next;
    }
}

/* Allocate exactly the number of code units available, including short tails. */
static jchar *text_for(Plan *p, jint total, jchar fill) {
    p->total = total;
    jchar *s = malloc((size_t)total * sizeof *s);
    if (!s) abort();
    for (jint i = 0; i < total; ++i) s[i] = fill;
    return s;
}

static Entry *rule(Plan *p, const char *prefix, int first, int rest, const char *suffix) {
    Entry *v = &p->rules[p->count++];
    v->first = (jchar)first;
    v->rest = (jchar)rest;
    v->n = 0;
    while (prefix[v->n]) {
        if (v->n >= sizeof v->prefix / sizeof v->prefix[0]) abort();
        v->prefix[v->n] = (jchar)prefix[v->n];
        ++v->n;
    }
    v->m = 0;
    while (suffix[v->m]) {
        if (v->m >= sizeof v->suffix / sizeof v->suffix[0]) abort();
        v->suffix[v->m] = (jchar)suffix[v->m];
        ++v->m;
    }
    return v;
}

static jint plant(jchar *s, jint at, const Entry *v, jint length) {
    for (int j = 0; j < v->n; ++j) s[at++] = v->prefix[j];
    if (v->first) {
        for (jint j = 0; j < length; ++j) {
            int mask = j ? v->rest : v->first;
            s[at++] = (mask & 1) ? 'a' : 'A';
        }
        for (int j = 0; j < v->m; ++j) s[at++] = v->suffix[j];
    }
    return at;
}

static void lanes(void) {
    Plan p = {0};
    rule(&p, ".", 9, 13, "()");
    rule(&p, "::", 9, 13, "(");
    rule(&p, "fn ", 11, 15, "(");
    rule(&p, "let ", 9, 13, " =");
    rule(&p, "let mut ", 9, 13, " =");
    rule(&p, "assert!(", 0, 0, "");
    rule(&p, "pub static ", 10, 14, ":");
    rule(&p, "std::", 9, 13, "::");
    rule(&p, "impl ", 11, 15, " for ");
    rule(&p, "trait ", 3, 15, " ");
    rule(&p, ".a", 3, 15, "()");
    rule(&p, ".", 11, 15, "()");
    rule(&p, ".", 9, 13, "(");
    for (jint off = 0; off < 32; ++off) {
        for (jint lane = 0; lane < 128; ++lane) {
            const Entry *v = p.rules + off % p.count;
            jint width = v->n + v->m + (v->first ? 3 : 0);
            jchar *s = text_for(&p, off+256+lane+width, 0xd800);
            plant(s, off+lane, v, 3);
            plant(s, off+155, v, 3);
            s[off+155+lane%width] ^= (lane & 1) ? 0x80 : 0x100;
            plant(s, p.total-width, v, 3);
            check(&p, s, off, (lane & 1) ? CAP-p.count : 0);
            free(s);
        }
    }
    for (jint size = 3; size < 260; ++size) {
        jchar *s = text_for(&p, size, 0xff41);
        s[size-3] = '.'; s[size-2] = 'a'; s[size-1] = '(';
        check(&p, s, 0, 0);
        free(s);
    }
}

static void lengths(void) {
    static const jchar masks[] = {9, 10, 3, 11, 13, 14, 15};
    for (int n = 1; n <= 32; ++n) {
        for (int m = 0; m <= 8; ++m) {
            if (!m && n < 3) continue;
            Plan p = {0};
            Entry *v = rule(&p, "x", m ? masks[n%7] : 0, m ? masks[m%7] : 0, "");
            v->n = (jchar)n;
            v->m = (jchar)m;
            for (int j = 0; j < n; ++j) v->prefix[j] = (jchar)("xY7:"[j%4]);
            for (int j = 0; j < m; ++j) v->suffix[j] = (jchar)(":ab!"[j%4]);
            const jint runs[] = {0, 1, 2, 95, 96, 97, 98};
            for (int k = 0; k < (m ? 7 : 1); ++k) {
                jint len = runs[k];
                jint off = (jint)(draw()%80);
                jchar *s = text_for(&p, off+n+m+len, 0xffff);
                plant(s, off, v, len);
                check(&p, s, 0, 0);
                s[p.total-1] ^= 0x100;
                check(&p, s, 0, 0);
                free(s);
            }
        }
    }
}

static void random_plans(void) {
    static const char letters[] = "aA0_.:!() ";
    static const jchar masks[] = {9, 10, 3, 11, 13, 14, 15};
    for (int trial = 0; trial < 384; ++trial) {
        Plan p = {0};
        p.count = 1 + (jint)(draw()%MAX);
        for (int id = 0; id < p.count; ++id) {
            Entry *v = p.rules+id;
            v->n = (jchar)(1+draw()%32);
            if (v->n < 3 || (draw() & 1)) {
                v->first = masks[draw()%7];
                v->rest = masks[draw()%7];
                v->m = (jchar)(1+draw()%8);
                v->suffix[0] = ':';
                for (int j = 1; j < v->m; ++j) v->suffix[j] = (jchar)letters[draw()%10];
            }
            for (int j = 0; j < v->n; ++j) v->prefix[j] = (jchar)letters[draw()%10];
        }
        jchar *s = text_for(&p, 512+(jint)(draw()%1024), 0);
        for (jint j = 0; j < p.total; ++j)
            s[j] = draw()%4 ? (jchar)letters[draw()%10] : (jchar)draw();
        jint off = (jint)(draw()%64);
        for (jint i = off; i+146 < p.total;) {
            Entry *v = p.rules + draw()%p.count;
            jint end = plant(s, i, v, (jint)(draw()%106));
            if (draw()%3 == 0) s[i+draw()%(end-i)] ^= 0x8000;
            i = end + (jint)(draw()%9);
        }
        check(&p, s, off, CAP-p.count);
        free(s);
    }
}

static void hostile(void) {
    Plan p = {0};
    rule(&p, ".", 9, 13, ":");
    rule(&p, "::", 9, 13, "(");
    rule(&p, "a", 9, 13, "!");
    jchar *s = text_for(&p, 2*WINDOW+500, 0xdfff);
    plant(s, 0, p.rules, WINDOW+13);
    plant(s, 2*WINDOW-1, p.rules+1, 96);
    plant(s, p.total-100, p.rules, 98);
    s[p.total-1] = 'a';
    check(&p, s, 0, CAP-p.count);
    free(s);
    /* Shared pair, 64 possible actions at one start, advancing by one. */
    p.count = 0;
    while (p.count < MAX) rule(&p, "aaa", 0, 0, "");
    jchar *repeated = text_for(&p, 2*CAP+19, 'a');
    check(&p, repeated, 0, CAP-p.count);
    check(&p, repeated, 5, CAP-p.count-1);
    free(repeated);
    p.count = 0;
    rule(&p, ".", 11, 15, ":");
    jchar *delimited = text_for(&p, WINDOW+43, '.');
    for (jint i = 0; i+3 <= p.total; i+=3) {
        delimited[i+1] = '_'; delimited[i+2] = ':';
    }
    check(&p, delimited, 0, CAP-1);
    free(delimited);
}

int main(void) {
    for (dispatch = 0; dispatch <= 1; ++dispatch) {
        seed = UINT32_C(0xae704b33);
        trials = calls = continued = emitted = deferred = selected = 0;
        lanes();
        lengths();
        random_plans();
        hostile();
        if (!emitted || !deferred || !continued) fail("missing coverage", 0, -1);
        printf("PASS %s cases=%u non_scalar=%u calls=%u continuations=%u emitted=%u deferred=%u\n",
               dispatch ? "choose" : "scalar", trials, selected, calls, continued, emitted, deferred);
    }
    return 0;
}
