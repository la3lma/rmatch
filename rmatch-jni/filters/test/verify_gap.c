// Compare every consumed UTF-16 start with an independent gap oracle.
#ifdef PREPARED_GAP
#include "../native/prepared.c"
#else
#include "../native/filters.c"
#endif
#include <assert.h>
#include <stdio.h>
#include <stdlib.h>

static int calls, hits, deferred, resumes;

// Return zero for a continuation even when the eventual suffix will fail.
static int expected(const Plan *p, const GapUnit *s, int at) {
    for (int j=0; j<p->n; ++j)
        if (s[at+j]!=p->p[j]) return -1;
    int first=at+p->n, pos=first;
    while (pos<p->total) {
        switch (s[pos]) {
        case ' ': case '\t': case '\n': case '\r': case '\v': case '\f':
            ++pos;
            continue;
        }
        break;
    }
    if (pos-first>GAP) return 0;
    if (pos==first || p->total-pos<p->m) return -1;
    for (int j=0; j<p->m; ++j)
        if (s[pos+j]!=p->q[j]) return -1;
    return pos+p->m;
}

static void check(Scanner scan, const Plan *p, const GapUnit *s, int from, int prefill) {
    int limit=p->total-p->n-p->m;
    Results r;
    r.size=prefill;
    for (int j=0; j<2*prefill; ++j) r.data[j]=-1;
    while (from<limit) {
        int end=limit-from>WINDOW ? from+WINDOW : limit;
        int row=r.size;
        int next=scan(s,from,end,p,&r);
        ++calls;
        assert(next>from && next<=end && r.size>=row && r.size<=CAP);
        for (int j=0; j<2*row; ++j) assert(r.data[j]==-1);
        for (int i=from; i<next; ++i) {
            int value=expected(p,s,i);
            if (value<0) continue;
            assert(row<r.size && r.data[2*row]==i && r.data[2*row+1]==value);
            ++row;
            ++hits;
            if (!value) ++deferred;
        }
        assert(row==r.size);
        if (next<end) {
            assert(r.size==CAP);
            ++resumes;
        }
        r.size=0;
        from=next;
    }
}

static void place(const Plan *p, GapUnit *s, int at, int width) {
    static const char spaces[]=" \t\r\n\v\f";
    for (int j=0; j<p->n; ++j) s[at++]=p->p[j];
    for (int j=0; j<width; ++j) s[at++]=spaces[j%6];
    for (int j=0; j<p->m; ++j) s[at++]=p->q[j];
}

static void exercise(Scanner scan) {
    Plan p={0};
    for (int j=0; j<MAX_WORD; ++j) {
        p.p[j]='A'+j%26;
        p.q[j]='a'+j%26;
    }
    // Exact allocations put the final suffix directly against the ASan red zone.
    for (int n=3; n<=MAX_WORD; ++n) {
        p.n=n;
        p.m=n%2 ? 1 : MAX_WORD;
        for (int span=1; span<=257; ++span) {
            int from=span%31, at=from+span-1;
            p.total=at+p.n+1+p.m;
            GapUnit *s=calloc(p.total,sizeof *s);
            assert(s);
            place(&p,s,at,1);
            check(scan,&p,s,from,0);
            free(s);
        }
    }
    // Walk every lane. High-byte aliases of each endpoint, the middle,
    // whitespace and suffix must fail the full-width check.
    p.n=8;
    p.m=6;
    p.total=1024;
    GapUnit text[1024];
    for (int lane=0; lane<128; ++lane) {
        memset(text,0,sizeof text);
        int a=7+lane;
        int aliases[]={0,3,7,8,9};
        for (int j=0; j<5; ++j) {
            int pos=a+20*j;
            place(&p,text,pos,1);
#ifdef PREPARED_GAP
            text[pos+aliases[j]]=0xff;
#else
            text[pos+aliases[j]]+=256;
#endif
        }
        place(&p,text,a+128,GAP-1);
        place(&p,text,a+256,GAP);
        place(&p,text,a+384,GAP+1);
        place(&p,text,a+512,GAP+1);
        text[a+512+p.n+GAP+1]='!';
        check(scan,&p,text,7,0);
    }
    // Each suffix is also the following prefix. Force near-full and full
    // batches, plus a hit whose verification crosses a window boundary.
    p.n=p.m=3;
    p.total=WINDOW+4*CAP+11;
    GapUnit *dense=malloc((size_t)p.total*sizeof *dense);
    assert(dense);
    for (int j=0; j<3; ++j) p.p[j]=p.q[j]="abc"[j];
    for (int i=0; i<p.total; ++i) dense[i]="abc "[i%4];
    check(scan,&p,dense,1,CAP-1);
    memset(dense,0,(size_t)p.total*sizeof *dense);
    place(&p,dense,WINDOW,GAP);
    check(scan,&p,dense,1,0);
    free(dense);
}

int main(void) {
    exercise(tail);
#if defined(__aarch64__) && !defined(__AARCH64EB__)
    exercise(neon);
#elif defined(__x86_64__)
#ifndef PREPARED_GAP
    if (__builtin_cpu_supports("avx2")) exercise(avx2);
#endif
    if (__builtin_cpu_supports("avx512f") && __builtin_cpu_supports("avx512bw"))
        exercise(avx512);
#endif
    assert(resumes && deferred && hits>deferred);
    printf("PASS native gap calls=%d hits=%d deferred=%d resumes=%d\n",calls,hits,deferred,resumes);
}
