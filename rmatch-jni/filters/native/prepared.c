/* Prepared ASCII screening, one byte at each original UTF-16 position. */
#include "no_rmz_rmatch_jni_filters_Kernel.h"
#include "no_rmz_rmatch_jni_filters_PreparedGapMatchers_Native.h"
#include <stdint.h>
#include <stddef.h>
#include <string.h>

typedef uint8_t GapUnit;
#include "gap.h"

#if defined(__aarch64__) && !defined(__AARCH64EB__)
#include <arm_neon.h>
static inline void visit(const GapUnit *s,jint at,const Plan *p,Results *r,uint8x16_t hits) {
    uint8x8_t packed=vshrn_n_u16(vreinterpretq_u16_u8(hits),4);
    uint64_t m=vget_lane_u64(vreinterpret_u64_u8(packed),0)&UINT64_C(0x1111111111111111);
    while(m) {
        check_rest(s,at+(__builtin_ctzll(m)>>2),p,r);
        m&=m-1;
    }
}

static jint neon(const GapUnit *s,jint at,jint end,const Plan *p,Results *r) {
    uint8x16_t first=vdupq_n_u8(p->p[0]);
    while (end-at>=64 && r->size<=CAP-64) {
        uint8x16_t a=vceqq_u8(vld1q_u8(s+at),first);
        uint8x16_t b=vceqq_u8(vld1q_u8(s+at+16),first);
        uint8x16_t c=vceqq_u8(vld1q_u8(s+at+32),first);
        uint8x16_t d=vceqq_u8(vld1q_u8(s+at+48),first);
        if (vmaxvq_u8(vorrq_u8(vorrq_u8(a,b),vorrq_u8(c,d)))) {
            visit(s,at,p,r,a);
            visit(s,at+16,p,r,b);
            visit(s,at+32,p,r,c);
            visit(s,at+48,p,r,d);
        }
        at+=64;
    }
    return tail(s,at,end,p,r);
}
#elif defined(__x86_64__)
#include <immintrin.h>
__attribute__((target("avx512f,avx512bw")))
static jint avx512(const GapUnit *s,jint at,jint end,const Plan *p,Results *r) {
    const __m512i first=_mm512_set1_epi8((char)p->p[0]);
    while (end-at>=256 && r->size<=CAP-256) {
        uint64_t hits[4];
        for (int j=0; j<4; ++j)
            hits[j]=_mm512_cmpeq_epi8_mask(_mm512_loadu_si512(s+at+64*j),first);
        if (hits[0]|hits[1]|hits[2]|hits[3]) {
            for (int j=0; j<4; ++j) {
                for (uint64_t m=hits[j]; m; m&=m-1)
                    check_rest(s,at+64*j+__builtin_ctzll(m),p,r);
            }
        }
        at+=256;
    }
    return tail(s,at,end,p,r);
}
#endif

static Scanner choose(void) {
#if defined(__aarch64__) && !defined(__AARCH64EB__)
    return neon;
#elif defined(__x86_64__)
    if (__builtin_cpu_supports("avx512f") && __builtin_cpu_supports("avx512bw")) return avx512;
#endif
    return tail;
}

/* No critical loans during conversion. Saturate non-ASCII units so a
 * high byte can never turn a different unit into a literal or a space. */
JNIEXPORT void JNICALL Java_no_rmz_rmatch_jni_filters_PreparedGapMatchers_00024Native_packV1
  (JNIEnv *env,jclass cls,jstring text,jbyteArray units) {
    (void)cls;
    enum { CHUNK=2048 };
    jchar block[CHUNK];
    jbyte bytes[CHUNK];
    jint length=(*env)->GetStringLength(env,text);
    for (jint at=0; at<length;) {
        jint count=length-at>CHUNK ? CHUNK : length-at;
        (*env)->GetStringRegion(env,text,at,count,block);
        if ((*env)->ExceptionCheck(env)) return;
        for (jint i=0; i<count; ++i)
            bytes[i]=block[i]<128 ? (jbyte)block[i] : (jbyte)-1;
        (*env)->SetByteArrayRegion(env,units,at,count,bytes);
        if ((*env)->ExceptionCheck(env)) return;
        at+=count;
    }
}

JNIEXPORT jlong JNICALL Java_no_rmz_rmatch_jni_filters_PreparedGapMatchers_00024Native_nextV1
  (JNIEnv *env,jclass cls,jbyteArray text,jbyteArray prefix,jbyteArray suffix,jint from,jintArray output) {
    (void)cls;
    if (!text || !prefix || !suffix || !output || from<0
        || (*env)->GetArrayLength(env,output)<2*CAP) return 0;
    Plan p;
    p.total=(*env)->GetArrayLength(env,text);
    p.n=(*env)->GetArrayLength(env,prefix);
    p.m=(*env)->GetArrayLength(env,suffix);
    if (p.n<3 || p.n>MAX_WORD || p.m<1 || p.m>MAX_WORD) return 0;
    const jint limit=p.total-p.n-p.m;
    if (from>=limit) return 0;
    (*env)->GetByteArrayRegion(env,prefix,0,p.n,(jbyte *)p.p);
    if ((*env)->ExceptionCheck(env)) return 0;
    (*env)->GetByteArrayRegion(env,suffix,0,p.m,(jbyte *)p.q);
    if ((*env)->ExceptionCheck(env)) return 0;
    Scanner scan=choose();
    Results result;
    result.size=0;
    jint next=from;
    for (int part=0; part<32 && next<limit && result.size<CAP; ++part) {
        jint end=limit-next>WINDOW ? next+WINDOW : limit;
        jboolean copied=JNI_FALSE;
        const GapUnit *s=(*env)->GetPrimitiveArrayCritical(env,text,&copied);
        if (!s) return 0;
        if (!copied) next=scan(s,next,end,&p,&result);
        (*env)->ReleasePrimitiveArrayCritical(env,text,(void *)s,JNI_ABORT);
        if (copied) return -1; /* Discard unpublished results. Resume in Java. */
    }
    if (result.size) (*env)->SetIntArrayRegion(env,output,0,2*result.size,result.data);
    return ((jlong)next<<32) | result.size;
}
