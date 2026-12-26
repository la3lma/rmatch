#include "no_rmz_rmatch_jni_wide_Kernel.h"
#include <stdint.h>
#include <stddef.h>

#define WINDOW no_rmz_rmatch_jni_wide_Kernel_WINDOW
#define CAP no_rmz_rmatch_jni_wide_Kernel_CAPACITY
#define MAX_WORD 32
_Static_assert(sizeof(jchar)==2 && sizeof(jlong)==8 && sizeof(jint)==4,"JNI widths");
typedef struct { jint hits[CAP]; jint size; } Results;
typedef jint (*Scanner)(const jchar *, jint, jint, const jchar *, jint, Results *);

/* At a surviving start we already know unit zero. Reject common prefixes cheaply.
 * The start limit guarantees that the entire literal fits, including at the tail. */
static inline void check_rest(const jchar *s, jint i, const jchar *p, jint n, Results *r) {
    if (s[i+n-1]!=p[n-1]) return;
    for (jint j=1; j<n-1; ++j) if (s[i+j]!=p[j]) return;
    r->hits[r->size++]=i;
}
static jint tail(const jchar *s, jint at, jint end, const jchar *p, jint n, Results *r) {
    while (at<end && r->size<CAP) {
        if (s[at]==p[0]) check_rest(s,at,p,n,r);
        ++at;
    }
    return at;
}

#if defined(__aarch64__) && !defined(__AARCH64EB__)
#include <arm_neon.h>
static inline void visit16(const jchar *s,jint i,const jchar *p,jint n,Results *r,
                           uint16x8_t a,uint16x8_t b) {
    uint8x16_t bytes=vcombine_u8(vmovn_u16(a),vmovn_u16(b));
    uint8x8_t packed=vshrn_n_u16(vreinterpretq_u16_u8(bytes),4);
    uint64_t m=vget_lane_u64(vreinterpret_u64_u8(packed),0)&UINT64_C(0x1111111111111111);
    while(m) {
        check_rest(s,i+(__builtin_ctzll(m)>>2),p,n,r);
        m&=m-1;
    }
}
static jint neon(const jchar *s, jint at, jint end, const jchar *p, jint n, Results *r) {
    const uint16x8_t first=vdupq_n_u16(p[0]);
    while (end-at>=64 && r->size<=CAP-64) {
        const jchar *t=s+at;
        uint16x8_t a=vceqq_u16(vld1q_u16(t),first), b=vceqq_u16(vld1q_u16(t+8),first);
        uint16x8_t c=vceqq_u16(vld1q_u16(t+16),first), d=vceqq_u16(vld1q_u16(t+24),first);
        uint16x8_t e=vceqq_u16(vld1q_u16(t+32),first), f=vceqq_u16(vld1q_u16(t+40),first);
        uint16x8_t g=vceqq_u16(vld1q_u16(t+48),first), h=vceqq_u16(vld1q_u16(t+56),first);
        uint16x8_t lo=vorrq_u16(vorrq_u16(a,b),vorrq_u16(c,d));
        uint16x8_t hi=vorrq_u16(vorrq_u16(e,f),vorrq_u16(g,h));
        if (__builtin_expect(vmaxvq_u16(vorrq_u16(lo,hi))!=0,0)) {
            visit16(s,at,p,n,r,a,b);
            visit16(s,at+16,p,n,r,c,d);
            visit16(s,at+32,p,n,r,e,f);
            visit16(s,at+48,p,n,r,g,h);
        }
        at+=64;
    }
    return tail(s,at,end,p,n,r);
}
#elif defined(__x86_64__)
#include <immintrin.h>
static inline void visit(const jchar *s,jint at,const jchar *p,jint n,Results *r,uint32_t m,int shift) {
    while (m) {
        check_rest(s,at+(__builtin_ctz(m)>>shift),p,n,r);
        m&=m-1;
    }
}
__attribute__((target("avx2")))
static jint avx2(const jchar *s, jint at, jint end, const jchar *p, jint n, Results *r) {
    const __m256i first=_mm256_set1_epi16((short)p[0]);
    while (end-at>=64 && r->size<=CAP-64) {
        const jchar *t=s+at;
        __m256i a=_mm256_cmpeq_epi16(_mm256_loadu_si256((const __m256i *)t),first);
        __m256i b=_mm256_cmpeq_epi16(_mm256_loadu_si256((const __m256i *)(t+16)),first);
        __m256i c=_mm256_cmpeq_epi16(_mm256_loadu_si256((const __m256i *)(t+32)),first);
        __m256i d=_mm256_cmpeq_epi16(_mm256_loadu_si256((const __m256i *)(t+48)),first);
        __m256i any=_mm256_or_si256(_mm256_or_si256(a,b),_mm256_or_si256(c,d));
        if (__builtin_expect(_mm256_movemask_epi8(any)!=0,0)) {
            visit(s,at,p,n,r,(uint32_t)_mm256_movemask_epi8(a)&0x55555555u,1);
            visit(s,at+16,p,n,r,(uint32_t)_mm256_movemask_epi8(b)&0x55555555u,1);
            visit(s,at+32,p,n,r,(uint32_t)_mm256_movemask_epi8(c)&0x55555555u,1);
            visit(s,at+48,p,n,r,(uint32_t)_mm256_movemask_epi8(d)&0x55555555u,1);
        }
        at+=64;
    }
    return tail(s,at,end,p,n,r);
}
__attribute__((target("avx512f,avx512bw")))
static jint avx512(const jchar *s, jint at, jint end, const jchar *p, jint n, Results *r) {
    const __m512i first=_mm512_set1_epi16((short)p[0]);
    while (end-at>=128 && r->size<=CAP-128) {
        const jchar *t=s+at;
        uint32_t a=_mm512_cmpeq_epi16_mask(_mm512_loadu_si512(t),first);
        uint32_t b=_mm512_cmpeq_epi16_mask(_mm512_loadu_si512(t+32),first);
        uint32_t c=_mm512_cmpeq_epi16_mask(_mm512_loadu_si512(t+64),first);
        uint32_t d=_mm512_cmpeq_epi16_mask(_mm512_loadu_si512(t+96),first);
        if (__builtin_expect((a|b|c|d)!=0,0)) {
            visit(s,at,p,n,r,a,0);
            visit(s,at+32,p,n,r,b,0);
            visit(s,at+64,p,n,r,c,0);
            visit(s,at+96,p,n,r,d,0);
        }
        at+=128;
    }
    return tail(s,at,end,p,n,r);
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

JNIEXPORT jint JNICALL Java_no_rmz_rmatch_jni_wide_Kernel_abi(JNIEnv *env, jclass cls) {
    (void)env;
    (void)cls;
    return 1;
}
JNIEXPORT jlong JNICALL Java_no_rmz_rmatch_jni_wide_Kernel_next
  (JNIEnv *env,jclass cls,jstring text,jstring word,jint from,jintArray output) {
    (void)cls;
    if (!text || !word || !output || from<0 || (*env)->GetArrayLength(env,output)<CAP) return 0;
    const jint n=(*env)->GetStringLength(env,word);
    if (n<4 || n>MAX_WORD) return 0;
    const jint limit=(*env)->GetStringLength(env,text)-n+1;
    if (from>=limit) return 0;
    jchar p[MAX_WORD];
    (*env)->GetStringRegion(env,word,0,n,p);
    if ((*env)->ExceptionCheck(env)) return 0;
    Scanner scan=choose();
    Results result;
    result.size=0;
    /* Amortize Java transitions on sparse scans. Each loan is still bounded.
     * Never hold a critical string across a JNI call or Java callback.
     * A VM copy discards this unpublished batch. Java resumes at from. */
    jint next=from;
    for (int part=0; part<32 && next<limit && result.size<CAP; ++part) {
        const jint end=limit-next>WINDOW ? next+WINDOW : limit;
        jboolean copy=JNI_FALSE;
        const jchar *s=(*env)->GetStringCritical(env,text,&copy);
        if (!s) return 0;
        if (!copy) next=scan(s,next,end,p,n,&result);
        (*env)->ReleaseStringCritical(env,text,s);
        if (copy) return -1;
    }
    if (result.size) (*env)->SetIntArrayRegion(env,output,0,result.size,result.hits);
    return ((jlong)next<<32) | result.size;
}
