#include "no_rmz_rmatch_jni_Kernel.h"
#include <stdint.h>
#include <stddef.h>

#define WINDOW no_rmz_rmatch_jni_Kernel_WINDOW
#define CAP no_rmz_rmatch_jni_Kernel_CAPACITY
_Static_assert(sizeof(jchar)==2 && sizeof(jlong)==8 && sizeof(jint)==4,"JNI widths");

typedef struct {
    jint hits[CAP];
    jint size;
} Results;
typedef jint (*Scanner)(const jchar *, jint, jint, jint, Results *);

/* Every vector owns complete starts. The two lookahead units always exist.
 * Requiring room for every lane avoids continuation in the middle of a mask. */
static jint tail(const jchar *s, jint at, jint end, jint word, Results *r) {
    const jchar a=word&255, b=(word>>8)&255, c=(word>>16)&255;
    while (at < end && r->size < CAP) {
        if (s[at]==a && s[at+1]==b && s[at+2]==c) r->hits[r->size++]=at;
        ++at;
    }
    return at;
}

#if defined(__aarch64__)
#include <arm_neon.h>
static inline uint8x8_t pair8(const jchar *s, uint16x8_t a, uint16x8_t b) {
    return vmovn_u16(vandq_u16(vceqq_u16(vld1q_u16(s),a),vceqq_u16(vld1q_u16(s+1),b)));
}
static inline uint8x16_t pair16(const jchar *s, uint16x8_t a, uint16x8_t b) {
    return vcombine_u8(pair8(s,a,b),pair8(s+8,a,b));
}
// A false return leaves the third active block for the dense loop.
static inline int sparse16(const jchar *s, jint at, jint word, Results *r,
                           uint8x16_t lanes, unsigned *active) {
    uint8x8_t packed=vshrn_n_u16(vreinterpretq_u16_u8(lanes),4);
    uint64_t mask=vget_lane_u64(vreinterpret_u64_u8(packed),0)&UINT64_C(0x1111111111111111);
    if (mask && ++*active>2) return 0;
    while (mask) {
        int pos=at+(__builtin_ctzll(mask)>>2);
        if (s[pos+2]==((word>>16)&255)) r->hits[r->size++]=pos;
        mask&=mask-1;
    }
    return 1;
}
static inline uint8x8_t match8(const jchar *s, uint16x8_t a, uint16x8_t b, uint16x8_t c) {
    uint16x8_t x=vceqq_u16(vld1q_u16(s),a);
    uint16x8_t y=vceqq_u16(vld1q_u16(s+1),b);
    uint16x8_t z=vceqq_u16(vld1q_u16(s+2),c);
    return vmovn_u16(vandq_u16(vandq_u16(x,y),z));
}
static jint neon(const jchar *s, jint at, jint end, jint word, Results *r) {
    const uint16x8_t a=vdupq_n_u16(word&255), b=vdupq_n_u16((word>>8)&255),
                     c=vdupq_n_u16((word>>16)&255);
    // Reject 64 empty starts with one reduction. On a hit retain the
    // original order and count of active 16-start blocks.
    unsigned active=0;
    while (end-at>=64 && r->size<=CAP-64) {
        uint8x16_t w=pair16(s+at,a,b), x=pair16(s+at+16,a,b);
        uint8x16_t y=pair16(s+at+32,a,b), z=pair16(s+at+48,a,b);
        if (vmaxvq_u8(vorrq_u8(vorrq_u8(w,x),vorrq_u8(y,z)))) {
            if (!sparse16(s,at,word,r,w,&active)) goto dense;
            if (!sparse16(s,at+16,word,r,x,&active)) { at+=16; goto dense; }
            if (!sparse16(s,at+32,word,r,y,&active)) { at+=32; goto dense; }
            if (!sparse16(s,at+48,word,r,z,&active)) { at+=48; goto dense; }
        }
        at+=64;
    }
    while (end-at>=16 && r->size<=CAP-16) {
        if (!sparse16(s,at,word,r,pair16(s+at,a,b),&active)) break;
        at+=16;
    }
dense:
    while (end-at>=16 && r->size<=CAP-16) {
        uint8x16_t lanes=vcombine_u8(match8(s+at,a,b,c),match8(s+at+8,a,b,c));
        uint8x8_t packed=vshrn_n_u16(vreinterpretq_u16_u8(lanes),4);
        uint64_t mask=vget_lane_u64(vreinterpret_u64_u8(packed),0)&UINT64_C(0x1111111111111111);
        while (mask) {
            r->hits[r->size++]=at+(__builtin_ctzll(mask)>>2);
            mask&=mask-1;
        }
        at+=16;
    }
    return tail(s,at,end,word,r);
}
#elif defined(__x86_64__)
#include <immintrin.h>
__attribute__((target("avx2")))
static jint avx2(const jchar *s, jint at, jint end, jint word, Results *r) {
    const __m256i a=_mm256_set1_epi16(word&255), b=_mm256_set1_epi16((word>>8)&255),
                  c=_mm256_set1_epi16((word>>16)&255);
    while (end-at>=16 && r->size<=CAP-16) {
        const __m256i x=_mm256_cmpeq_epi16(_mm256_loadu_si256((const __m256i *)(s+at)),a);
        const __m256i y=_mm256_cmpeq_epi16(_mm256_loadu_si256((const __m256i *)(s+at+1)),b);
        const __m256i z=_mm256_cmpeq_epi16(_mm256_loadu_si256((const __m256i *)(s+at+2)),c);
        uint32_t m=(uint32_t)_mm256_movemask_epi8(_mm256_and_si256(_mm256_and_si256(x,y),z))&0x55555555u;
        while (m) {
            r->hits[r->size++]=at+(__builtin_ctz(m)>>1);
            m&=m-1;
        }
        at+=16;
    }
    return tail(s,at,end,word,r);
}
__attribute__((target("avx512f,avx512bw")))
static jint avx512(const jchar *s, jint at, jint end, jint word, Results *r) {
    const __m512i a=_mm512_set1_epi16(word&255), b=_mm512_set1_epi16((word>>8)&255),
                  c=_mm512_set1_epi16((word>>16)&255);
    while (end-at>=32 && r->size<=CAP-32) {
        uint32_t m=_mm512_cmpeq_epi16_mask(_mm512_loadu_si512(s+at),a)
                  &_mm512_cmpeq_epi16_mask(_mm512_loadu_si512(s+at+1),b)
                  &_mm512_cmpeq_epi16_mask(_mm512_loadu_si512(s+at+2),c);
        while (m) {
            r->hits[r->size++]=at+__builtin_ctz(m);
            m&=m-1;
        }
        at+=32;
    }
    return tail(s,at,end,word,r);
}
// Compare 64 low bytes at once. Only full UTF-16 comparisons emit hits.
__attribute__((target("avx512f,avx512bw,avx512vbmi")))
static jint sparse64(const jchar *s, jint at, jint end, jint word, Results *r) {
    static const uint8_t indices[64]={
        0,2,4,6,8,10,12,14,16,18,20,22,24,26,28,30,
        32,34,36,38,40,42,44,46,48,50,52,54,56,58,60,62,
        64,66,68,70,72,74,76,78,80,82,84,86,88,90,92,94,
        96,98,100,102,104,106,108,110,112,114,116,118,120,122,124,126
    };
    const __m512i select=_mm512_loadu_si512(indices);
    const __m512i a=_mm512_set1_epi8(word&255), b=_mm512_set1_epi8((word>>8)&255);
    // Four 64-unit loads (two registers each) cover 252 pair starts.
    // The last unit of each group is reused by the following group.
    unsigned active=0;
    while (end-at>=252 && r->size<=CAP-252) {
        uint64_t hit[4];
        for (int k=0;k<4;k++) {
            const jchar *v=s+at+63*k;
            __m512i x=_mm512_permutex2var_epi8(_mm512_loadu_si512(v),select,_mm512_loadu_si512(v+32));
            __mmask64 l=_mm512_cmpeq_epi8_mask(x,a);
            __mmask64 h=_mm512_cmpeq_epi8_mask(x,b);
            hit[k]=_kand_mask64(l,_kshiftri_mask64(h,1));
        }
        if (hit[0]|hit[1]|hit[2]|hit[3]) {
            if (++active>1) break;
            for (int k=0;k<4;k++) {
                uint64_t m=hit[k];
                while (m) {
                    int pos=at+63*k+__builtin_ctzll(m);
                    if(s[pos]==(word&255) && s[pos+1]==((word>>8)&255)
                            && s[pos+2]==((word>>16)&255)) r->hits[r->size++]=pos;
                    m&=m-1;
                }
            }
        }
        at+=252;
    }
    return avx512(s,at,end,word,r);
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

JNIEXPORT jint JNICALL Java_no_rmz_rmatch_jni_Kernel_abi(JNIEnv *env, jclass cls) {
    (void)env;
    (void)cls;
    return 1;
}

#if defined(__x86_64__) || (defined(__aarch64__) && !defined(__AARCH64EB__))
// Enter only after a full window with no callbacks. No result has been
// published, so Java can replay from the original offset if the VM copies.
__attribute__((noinline))
static jlong skip_empty(JNIEnv *env,jstring text,jint word,jint next,jint limit,
                        jintArray output,Scanner scan,Results *r) {
#if defined(__x86_64__)
    if (scan==avx512 && __builtin_cpu_supports("avx512vbmi")) scan=sparse64;
#endif
    for (int loan=1;loan<64 && next<limit;loan++) {
        const jint end=limit-next>WINDOW ? next+WINDOW : limit;
        jboolean copy=JNI_FALSE;
        const jchar *s=(*env)->GetStringCritical(env,text,&copy);
        if (!s) return 0;
        if (!copy) next=scan(s,next,end,word,r);
        (*env)->ReleaseStringCritical(env,text,s);
        if (copy) return -1;
        if (r->size) {
            (*env)->SetIntArrayRegion(env,output,0,r->size,r->hits);
            break;
        }
    }
    return ((jlong)next<<32) | r->size;
}
#endif

JNIEXPORT jlong JNICALL Java_no_rmz_rmatch_jni_Kernel_next
  (JNIEnv *env, jclass cls, jstring text, jint word, jint from, jintArray output) {
    (void)cls;
    if (!text || !output || from<0 || (*env)->GetArrayLength(env,output)<CAP) return 0;
    const jint limit=(*env)->GetStringLength(env,text)-2;
    if (from>=limit) return 0;
    const jint end=limit-from>WINDOW ? from+WINDOW : limit;
    Scanner scan=choose();
    Results result;
    result.size=0;
    jboolean copy=JNI_FALSE;
    const jchar *s=(*env)->GetStringCritical(env,text,&copy);
    if (!s) return 0;
    jint next=copy ? from : scan(s,from,end,word,&result);
    (*env)->ReleaseStringCritical(env,text,s);
    if (copy) return -1;
    if (result.size) (*env)->SetIntArrayRegion(env,output,0,result.size,result.hits);
#if defined(__x86_64__) || (defined(__aarch64__) && !defined(__AARCH64EB__))
    else if (next<limit) return skip_empty(env,text,word,next,limit,output,scan,&result);
#endif
    return ((jlong)next<<32) | result.size;
}
