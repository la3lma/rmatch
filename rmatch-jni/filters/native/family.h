/* A complete family has 2^n distinct spellings. The folded suffix pair
 * is only a filter. Full-width verification identifies the exact action. */
#define FILTER_CASE_FAMILY 1
static inline void family_check_rest(const jchar *s,jint i,const Plan *p,Results *r) {
    jint bits=0;
    for (jint j=0;j<p->n;++j) {
        unsigned c=s[i+j];
        if ((c|32u)!=p->p[j]) return;
        if (!(c&32u)) bits|=1<<j;
    }
    append(r,i,bits);
}

static jint family_tail(const jchar *s,jint at,jint end,const Plan *p,Results *r) {
    while (at<end && r->size<CAP) {
        if ((s[at]|32u)==p->p[0]) family_check_rest(s,at,p,r);
        ++at;
    }
    return at;
}

#if defined(__aarch64__) && !defined(__AARCH64EB__)
#include <arm_neon.h>
/* Only the low byte is used to reject. Full UTF-16 is compared on every candidate. */
static inline uint8x16_t narrow(const jchar *p) {
    uint8x16_t bytes=vuzp1q_u8(vreinterpretq_u8_u16(vld1q_u16(p)),vreinterpretq_u8_u16(vld1q_u16(p+8)));
    return vorrq_u8(bytes,vdupq_n_u8(32));
}
static inline void family_visit16(const jchar *s,jint i,const Plan *p,Results *r,uint8x16_t bytes) {
    uint8x8_t packed=vshrn_n_u16(vreinterpretq_u16_u8(bytes),4);
    uint64_t m=vget_lane_u64(vreinterpret_u64_u8(packed),0)&UINT64_C(0x1111111111111111);
    while(m) {
        family_check_rest(s,i+(__builtin_ctzll(m)>>2),p,r);
        m&=m-1;
    }
}
static jint family_neon(const jchar *s,jint at,jint end,const Plan *p,Results *r) {
    const uint8x16_t first=vdupq_n_u8((uint8_t)p->p[p->n-2]);
    const uint8x16_t second=vdupq_n_u8((uint8_t)p->p[p->n-1]);
    while (end-at>=80 && r->size<=CAP-64) {
        const jchar *t=s+at+p->n-2;
        uint8x16_t u=narrow(t), v=narrow(t+16), w=narrow(t+32), x=narrow(t+48), y=narrow(t+64);
        uint8x16_t a=vandq_u8(vceqq_u8(u,first),vceqq_u8(vextq_u8(u,v,1),second));
        uint8x16_t b=vandq_u8(vceqq_u8(v,first),vceqq_u8(vextq_u8(v,w,1),second));
        uint8x16_t c=vandq_u8(vceqq_u8(w,first),vceqq_u8(vextq_u8(w,x,1),second));
        uint8x16_t d=vandq_u8(vceqq_u8(x,first),vceqq_u8(vextq_u8(x,y,1),second));
        if (__builtin_expect(vmaxvq_u8(vorrq_u8(vorrq_u8(a,b),vorrq_u8(c,d)))!=0,0)) {
            family_visit16(s,at,p,r,a);
            family_visit16(s,at+16,p,r,b);
            family_visit16(s,at+32,p,r,c);
            family_visit16(s,at+48,p,r,d);
        }
        at+=64;
    }
    return family_tail(s,at,end,p,r);
}
#elif defined(__x86_64__)
#include <immintrin.h>
static inline void family_visit(const jchar *s,jint at,const Plan *p,Results *r,uint32_t m,int shift) {
    while (m) {
        family_check_rest(s,at+(__builtin_ctz(m)>>shift),p,r);
        m&=m-1;
    }
}
__attribute__((target("avx2")))
static jint family_avx2(const jchar *s, jint at, jint end, const Plan *p, Results *r) {
    const __m256i first=_mm256_set1_epi16((short)p->p[p->n-2]);
    const __m256i second=_mm256_set1_epi16((short)p->p[p->n-1]);
    const __m256i bit=_mm256_set1_epi16(32);
    while (end-at>=64 && r->size<=CAP-64) {
        const jchar *t=s+at+p->n-2;
        __m256i a=_mm256_and_si256(
            _mm256_cmpeq_epi16(_mm256_or_si256(_mm256_loadu_si256((const __m256i *)(t+0)),bit),first),
            _mm256_cmpeq_epi16(_mm256_or_si256(_mm256_loadu_si256((const __m256i *)(t+0+1)),bit),second));
        __m256i b=_mm256_and_si256(
            _mm256_cmpeq_epi16(_mm256_or_si256(_mm256_loadu_si256((const __m256i *)(t+16)),bit),first),
            _mm256_cmpeq_epi16(_mm256_or_si256(_mm256_loadu_si256((const __m256i *)(t+16+1)),bit),second));
        __m256i c=_mm256_and_si256(
            _mm256_cmpeq_epi16(_mm256_or_si256(_mm256_loadu_si256((const __m256i *)(t+32)),bit),first),
            _mm256_cmpeq_epi16(_mm256_or_si256(_mm256_loadu_si256((const __m256i *)(t+32+1)),bit),second));
        __m256i d=_mm256_and_si256(
            _mm256_cmpeq_epi16(_mm256_or_si256(_mm256_loadu_si256((const __m256i *)(t+48)),bit),first),
            _mm256_cmpeq_epi16(_mm256_or_si256(_mm256_loadu_si256((const __m256i *)(t+48+1)),bit),second));
        __m256i any=_mm256_or_si256(_mm256_or_si256(a,b),_mm256_or_si256(c,d));
        if (__builtin_expect(_mm256_movemask_epi8(any)!=0,0)) {
            family_visit(s,at,p,r,(uint32_t)_mm256_movemask_epi8(a)&0x55555555u,1);
            family_visit(s,at+16,p,r,(uint32_t)_mm256_movemask_epi8(b)&0x55555555u,1);
            family_visit(s,at+32,p,r,(uint32_t)_mm256_movemask_epi8(c)&0x55555555u,1);
            family_visit(s,at+48,p,r,(uint32_t)_mm256_movemask_epi8(d)&0x55555555u,1);
        }
        at+=64;
    }
    return family_tail(s,at,end,p,r);
}
__attribute__((target("avx512f,avx512bw")))
static jint family_avx512(const jchar *s, jint at, jint end, const Plan *p, Results *r) {
    const __m512i first=_mm512_set1_epi16((short)p->p[p->n-2]);
    const __m512i second=_mm512_set1_epi16((short)p->p[p->n-1]);
    const __m512i bit=_mm512_set1_epi16(32);
    while (end-at>=128 && r->size<=CAP-128) {
        const jchar *t=s+at+p->n-2;
        uint32_t a=_mm512_cmpeq_epi16_mask(_mm512_or_si512(_mm512_loadu_si512(t+0),bit),first)
                  & _mm512_cmpeq_epi16_mask(_mm512_or_si512(_mm512_loadu_si512(t+0+1),bit),second);
        uint32_t b=_mm512_cmpeq_epi16_mask(_mm512_or_si512(_mm512_loadu_si512(t+32),bit),first)
                  & _mm512_cmpeq_epi16_mask(_mm512_or_si512(_mm512_loadu_si512(t+32+1),bit),second);
        uint32_t c=_mm512_cmpeq_epi16_mask(_mm512_or_si512(_mm512_loadu_si512(t+64),bit),first)
                  & _mm512_cmpeq_epi16_mask(_mm512_or_si512(_mm512_loadu_si512(t+64+1),bit),second);
        uint32_t d=_mm512_cmpeq_epi16_mask(_mm512_or_si512(_mm512_loadu_si512(t+96),bit),first)
                  & _mm512_cmpeq_epi16_mask(_mm512_or_si512(_mm512_loadu_si512(t+96+1),bit),second);
        if (__builtin_expect((a|b|c|d)!=0,0)) {
            family_visit(s,at,p,r,a,0);
            family_visit(s,at+32,p,r,b,0);
            family_visit(s,at+64,p,r,c,0);
            family_visit(s,at+96,p,r,d,0);
        }
        at+=128;
    }
    return family_tail(s,at,end,p,r);
}

/* Each 64-unit block covers 63 adjacent suffix pairs. Reuse its final
 * unit in the next block so a pair can straddle any vector boundary.
 * A low-byte match is tentative. Only the full UTF-16 check emits it. */
__attribute__((target("avx512f,avx512bw,avx512vbmi")))
static jint family_packed(const jchar *s, jint at, jint end, const Plan *p, Results *r) {
    static const uint8_t indices[64]={
        0,2,4,6,8,10,12,14,16,18,20,22,24,26,28,30,
        32,34,36,38,40,42,44,46,48,50,52,54,56,58,60,62,
        64,66,68,70,72,74,76,78,80,82,84,86,88,90,92,94,
        96,98,100,102,104,106,108,110,112,114,116,118,120,122,124,126
    };
    const __m512i select=_mm512_loadu_si512(indices);
    const __m512i first=_mm512_set1_epi8((char)p->p[p->n-2]);
    const __m512i second=_mm512_set1_epi8((char)p->p[p->n-1]);
    const __m512i bit=_mm512_set1_epi8(32);
    while (end-at>=252 && r->size<=CAP-252) {
        uint64_t hit[4];
        for (int k=0;k<4;k++) {
            const jchar *v=s+at+63*k+p->n-2;
            __m512i x=_mm512_permutex2var_epi8(_mm512_loadu_si512(v),select,_mm512_loadu_si512(v+32));
            x=_mm512_or_si512(x,bit);
            __mmask64 a=_mm512_cmpeq_epi8_mask(x,first);
            __mmask64 b=_mm512_cmpeq_epi8_mask(x,second);
            hit[k]=_kand_mask64(a,_kshiftri_mask64(b,1));
        }
        if (hit[0]|hit[1]|hit[2]|hit[3]) {
            for (int k=0;k<4;k++) {
                uint64_t mask=hit[k];
                while (mask) {
                    family_check_rest(s,at+63*k+__builtin_ctzll(mask),p,r);
                    mask&=mask-1;
                }
            }
        }
        at+=252;
    }
    return family_avx512(s,at,end,p,r);
}
#endif
static Scanner family_choose(void) {
#if defined(__aarch64__) && !defined(__AARCH64EB__)
    return family_neon;
#elif defined(__x86_64__)
    if (__builtin_cpu_supports("avx512bw") && __builtin_cpu_supports("avx512f")) {
        if (__builtin_cpu_supports("avx512vbmi")) return family_packed;
        return family_avx512;
    }
    if (__builtin_cpu_supports("avx2")) return family_avx2;
#endif
    return family_tail;
}
