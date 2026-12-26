/* Bounded, independent prefix search. One vector lane owns one possible start.
 * Verification never scans an unbounded gap while borrowing Java memory. */
#include "no_rmz_rmatch_jni_filters_Kernel.h"
#include <stdint.h>
#include <stddef.h>
#include <string.h>

#define WINDOW no_rmz_rmatch_jni_filters_Kernel_WINDOW
#define CAP no_rmz_rmatch_jni_filters_Kernel_CAPACITY
#define GAP no_rmz_rmatch_jni_filters_Kernel_GAP
#define MAX_WORD 32
_Static_assert(sizeof(jchar)==2 && sizeof(jlong)==8 && sizeof(jint)==4,"JNI widths");

typedef struct { jchar p[MAX_WORD], q[MAX_WORD]; jint n,m,total; } Plan;
typedef struct { jint data[2*CAP]; jint size; } Results;
typedef jint (*Scanner)(const jchar *, jint, jint, const Plan *, Results *);

static inline void append(Results *r, jint start, jint value) {
    r->data[2*r->size]=start;
    r->data[2*r->size+1]=value;
    ++r->size;
}

static inline int whitespace(jchar c) {
    return c==32 || (c>=9 && c<=13);
}

/* limit = total - n - m, allowing one mandatory whitespace unit. */
static inline void check_rest(const jchar *s,jint i,const Plan *p,Results *r) {
    const jint first=i+p->n;
    if (s[first-1]!=p->p[p->n-1] || !whitespace(s[first])) return;
    if (memcmp(s+i,p->p,sizeof(jchar)*(size_t)p->n)!=0) return;
    jint j=first+1;
    while (j<p->total && whitespace(s[j])) {
        if (j-first==GAP) {
            append(r,i,0);  /* Java will complete this candidate after release. */
            return;
        }
        ++j;
    }
    if (j<=p->total-p->m && !memcmp(s+j,p->q,sizeof(jchar)*(size_t)p->m)) append(r,i,j+p->m);
}

static jint tail(const jchar *s,jint at,jint end,const Plan *p,Results *r) {
    while (at<end && r->size<CAP) {
        if (s[at]==p->p[0]) check_rest(s,at,p,r);
        ++at;
    }
    return at;
}

#if defined(__aarch64__) && !defined(__AARCH64EB__)
#include <arm_neon.h>
static inline void visit16(const jchar *s,jint i,const Plan *p,Results *r,
                           uint16x8_t a,uint16x8_t b) {
    uint8x16_t bytes=vcombine_u8(vmovn_u16(a),vmovn_u16(b));
    uint8x8_t packed=vshrn_n_u16(vreinterpretq_u16_u8(bytes),4);
    uint64_t m=vget_lane_u64(vreinterpret_u64_u8(packed),0)&UINT64_C(0x1111111111111111);
    while(m) {
        check_rest(s,i+(__builtin_ctzll(m)>>2),p,r);
        m&=m-1;
    }
}
static jint neon(const jchar *s, jint at, jint end, const Plan *p, Results *r) {
    const uint16x8_t first=vdupq_n_u16(p->p[0]);
    while (end-at>=64 && r->size<=CAP-64) {
        const jchar *t=s+at;
        uint16x8_t a=vceqq_u16(vld1q_u16(t),first), b=vceqq_u16(vld1q_u16(t+8),first);
        uint16x8_t c=vceqq_u16(vld1q_u16(t+16),first), d=vceqq_u16(vld1q_u16(t+24),first);
        uint16x8_t e=vceqq_u16(vld1q_u16(t+32),first), f=vceqq_u16(vld1q_u16(t+40),first);
        uint16x8_t g=vceqq_u16(vld1q_u16(t+48),first), h=vceqq_u16(vld1q_u16(t+56),first);
        uint16x8_t lo=vorrq_u16(vorrq_u16(a,b),vorrq_u16(c,d));
        uint16x8_t hi=vorrq_u16(vorrq_u16(e,f),vorrq_u16(g,h));
        if (__builtin_expect(vmaxvq_u16(vorrq_u16(lo,hi))!=0,0)) {
            visit16(s,at,p,r,a,b);
            visit16(s,at+16,p,r,c,d);
            visit16(s,at+32,p,r,e,f);
            visit16(s,at+48,p,r,g,h);
        }
        at+=64;
    }
    return tail(s,at,end,p,r);
}
#elif defined(__x86_64__)
#include <immintrin.h>
static inline void visit(const jchar *s,jint at,const Plan *p,Results *r,uint32_t m,int shift) {
    while (m) {
        check_rest(s,at+(__builtin_ctz(m)>>shift),p,r);
        m&=m-1;
    }
}
__attribute__((target("avx2")))
static jint avx2(const jchar *s, jint at, jint end, const Plan *p, Results *r) {
    const __m256i first=_mm256_set1_epi16((short)p->p[0]);
    while (end-at>=64 && r->size<=CAP-64) {
        const jchar *t=s+at;
        __m256i a=_mm256_cmpeq_epi16(_mm256_loadu_si256((const __m256i *)t),first);
        __m256i b=_mm256_cmpeq_epi16(_mm256_loadu_si256((const __m256i *)(t+16)),first);
        __m256i c=_mm256_cmpeq_epi16(_mm256_loadu_si256((const __m256i *)(t+32)),first);
        __m256i d=_mm256_cmpeq_epi16(_mm256_loadu_si256((const __m256i *)(t+48)),first);
        __m256i any=_mm256_or_si256(_mm256_or_si256(a,b),_mm256_or_si256(c,d));
        if (__builtin_expect(_mm256_movemask_epi8(any)!=0,0)) {
            visit(s,at,p,r,(uint32_t)_mm256_movemask_epi8(a)&0x55555555u,1);
            visit(s,at+16,p,r,(uint32_t)_mm256_movemask_epi8(b)&0x55555555u,1);
            visit(s,at+32,p,r,(uint32_t)_mm256_movemask_epi8(c)&0x55555555u,1);
            visit(s,at+48,p,r,(uint32_t)_mm256_movemask_epi8(d)&0x55555555u,1);
        }
        at+=64;
    }
    return tail(s,at,end,p,r);
}
__attribute__((target("avx512f,avx512bw")))
static jint avx512(const jchar *s, jint at, jint end, const Plan *p, Results *r) {
    const __m512i first=_mm512_set1_epi16((short)p->p[0]);
    while (end-at>=128 && r->size<=CAP-128) {
        const jchar *t=s+at;
        uint32_t a=_mm512_cmpeq_epi16_mask(_mm512_loadu_si512(t),first);
        uint32_t b=_mm512_cmpeq_epi16_mask(_mm512_loadu_si512(t+32),first);
        uint32_t c=_mm512_cmpeq_epi16_mask(_mm512_loadu_si512(t+64),first);
        uint32_t d=_mm512_cmpeq_epi16_mask(_mm512_loadu_si512(t+96),first);
        if (__builtin_expect((a|b|c|d)!=0,0)) {
            visit(s,at,p,r,a,0);
            visit(s,at+32,p,r,b,0);
            visit(s,at+64,p,r,c,0);
            visit(s,at+96,p,r,d,0);
        }
        at+=128;
    }
    return tail(s,at,end,p,r);
}
#endif
static Scanner choose(void) {
#if defined(__aarch64__) && !defined(__AARCH64EB__)
    return neon;
#elif defined(__x86_64__)
    if (__builtin_cpu_supports("avx512bw") && __builtin_cpu_supports("avx512f")) return avx512;
    if (__builtin_cpu_supports("avx2")) return avx2;
#endif
    return tail;
}

#include "family.h"

JNIEXPORT jint JNICALL Java_no_rmz_rmatch_jni_filters_Kernel_abi(JNIEnv *env,jclass cls) {
    (void)env;
    (void)cls;
    return 2;
}

JNIEXPORT jlong JNICALL Java_no_rmz_rmatch_jni_filters_Kernel_next
  (JNIEnv *env,jclass cls,jstring text,jstring prefix,jstring suffix,jint from,jintArray output) {
    (void)cls;
    if (!text || !prefix || !suffix || !output || from<0
        || (*env)->GetArrayLength(env,output)<2*CAP) return 0;
    Plan p;
    p.total=(*env)->GetStringLength(env,text);
    p.n=(*env)->GetStringLength(env,prefix);
    p.m=(*env)->GetStringLength(env,suffix);
    if (p.n<3 || p.n>MAX_WORD || (!p.m && p.n>6) || p.m>MAX_WORD) return 0;
    const jint limit=p.total-p.n-p.m+(p.m==0);
    if (from>=limit) return 0;
    (*env)->GetStringRegion(env,prefix,0,p.n,p.p);
    if ((*env)->ExceptionCheck(env)) return 0;
    if (p.m) (*env)->GetStringRegion(env,suffix,0,p.m,p.q);
    if ((*env)->ExceptionCheck(env)) return 0;
    Scanner scan=p.m ? choose() : family_choose();
    Results result;
    result.size=0;
    jint next=from;
    /* No callbacks, allocation, other JNI calls, or unbounded loops during
     * a loan. A copy discards this call's unpublished results atomically. */
    for (int part=0; part<32 && next<limit && result.size<CAP; ++part) {
        const jint end=limit-next>WINDOW ? next+WINDOW : limit;
        jboolean copy=JNI_FALSE;
        const jchar *s=(*env)->GetStringCritical(env,text,&copy);
        if (!s) return 0;
        if (!copy) next=scan(s,next,end,&p,&result);
        (*env)->ReleaseStringCritical(env,text,s);
        if (copy) return -1;
    }
    if (result.size) (*env)->SetIntArrayRegion(env,output,0,2*result.size,result.data);
    return ((jlong)next<<32) | result.size;
}
