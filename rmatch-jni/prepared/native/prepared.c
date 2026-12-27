/* Exact ASCII searches over a private, position-preserving UTF-16 projection. */
#include "no_rmz_rmatch_jni_prepared_Kernel.h"
#include <stddef.h>
#include <stdint.h>

#define WINDOW no_rmz_rmatch_jni_prepared_Kernel_WINDOW
#define CAP no_rmz_rmatch_jni_prepared_Kernel_CAPACITY
_Static_assert(sizeof(jchar)==2 && sizeof(jbyte)==1 && sizeof(jint)==4 && sizeof(jlong)==8,
               "unexpected JNI widths");
_Static_assert(CAP>=252 && WINDOW>0, "invalid kernel limits");

typedef struct {
    jbyte key[6];
    jint n;
    int fold;
} Plan;

typedef struct {
    /* Exact triples need one start each. Families also need a spelling ID. */
    jint data[2*CAP];
    jint size;
} Results;

typedef jint (*Scanner)(const uint8_t *,jint,jint,const Plan *,Results *);

static int valid(const Plan *p) {
    if (p->n<3 || p->n>(p->fold ? 6 : 3)) return 0;
    for (int i=0; i<p->n; ++i) {
        int c=p->key[i];
        if (c>='a' && c<='z') continue;
        if (p->fold || !((c>='A' && c<='Z') || (c>='0' && c<='9'))) return 0;
    }
    return 1;
}

static inline void emit_spelling(Results *r,jint at,jint bits) {
    r->data[2*r->size]=at;
    r->data[2*r->size+1]=bits;
    ++r->size;
}

static inline void family(const uint8_t *s,jint at,const Plan *p,Results *r) {
    int bits=0;
    for (int i=0; i<p->n; ++i) {
        int c=s[at+i];
        if ((c|32)!=p->key[i]) return;
        if (!(c&32)) bits|=1<<i;
    }
    emit_spelling(r,at,bits);
}

static jint scalar(const uint8_t *s,jint at,jint end,const Plan *p,Results *r) {
    while (at<end && r->size<CAP) {
        if (p->fold) {
            if ((s[at]|32)==p->key[0]) family(s,at,p,r);
        } else if (s[at]==p->key[0] && s[at+1]==p->key[1] && s[at+2]==p->key[2]) {
            r->data[r->size++]=at;
        }
        ++at;
    }
    return at;
}

#if defined(__x86_64__) || (defined(__aarch64__) && !defined(__AARCH64EB__))
/* Emit hits in order, stopping just after the start that fills the batch.
 * On the third group with a candidate, retry that group in dense mode.
 * Unpublished hits from earlier groups remain in the local batch. */
enum Mode { PAIR, TRIPLE, FOLDED };
static inline void visit(const uint8_t *s,jint at,const Plan *p,Results *r,enum Mode mode) {
    if (mode==FOLDED) family(s,at,p,r);
    else if (mode==TRIPLE || s[at+2]==p->key[2]) r->data[r->size++]=at;
}

#if defined(__aarch64__)
#include <arm_neon.h>
#define PREPARED_TARGET
static inline __attribute__((always_inline))
jint groups(const uint8_t *s,jint at,jint end,const Plan *p,Results *r,enum Mode mode) {
    const int off=mode==FOLDED ? p->n-2 : 0;
    const uint8x16_t a=vdupq_n_u8(p->key[off]), b=vdupq_n_u8(p->key[off+1]);
    const uint8x16_t c=vdupq_n_u8(p->key[2]), bit=vdupq_n_u8(32);
    unsigned active=0;
    while (end-at>=64) {
        const uint8_t *v=s+at+off;
        uint8x16_t x[4],hit[4];
        for (int k=0; k<4; ++k) {
            x[k]=vld1q_u8(v+16*k);
            if (mode==FOLDED) x[k]=vorrq_u8(x[k],bit);
        }
        /* Only one lookahead unit is valid for a suffix pair. Load the
         * final shifted vector directly instead of reading past the end. */
        for (int k=0; k<4; ++k) {
            uint8x16_t y=k<3 ? vextq_u8(x[k],x[k+1],1) : vld1q_u8(v+49);
            if (mode==FOLDED && k==3) y=vorrq_u8(y,bit);
            hit[k]=vandq_u8(vceqq_u8(x[k],a),vceqq_u8(y,b));
            if (mode==TRIPLE) {
                uint8x16_t z=k<3 ? vextq_u8(x[k],x[k+1],2) : vld1q_u8(v+50);
                hit[k]=vandq_u8(hit[k],vceqq_u8(z,c));
            }
        }
        if (vmaxvq_u8(vorrq_u8(vorrq_u8(hit[0],hit[1]),vorrq_u8(hit[2],hit[3])))) {
            if (mode==PAIR && ++active>2) break;
            for (int k=0; k<4; ++k) {
                uint8x8_t packed=vshrn_n_u16(vreinterpretq_u16_u8(hit[k]),4);
                uint64_t mask=vget_lane_u64(vreinterpret_u64_u8(packed),0)&UINT64_C(0x1111111111111111);
                for (; mask; mask&=mask-1) {
                    jint pos=at+16*k+(__builtin_ctzll(mask)>>2);
                    visit(s,pos,p,r,mode);
                    if (r->size==CAP) return pos+1;
                }
            }
        }
        at+=64;
    }
    return at;
}
#else
#include <immintrin.h>
#define PREPARED_TARGET __attribute__((target("avx512f,avx512bw")))
static inline PREPARED_TARGET __attribute__((always_inline))
jint groups(const uint8_t *s,jint at,jint end,const Plan *p,Results *r,enum Mode mode) {
    const int off=mode==FOLDED ? p->n-2 : 0;
    /* Each vector owns 63 pair starts or 62 triple starts. Reuse its last
     * one or two bytes in the next vector to cover straddling matches. */
    const int stride=mode==TRIPLE ? 62 : 63;
    const __m512i a=_mm512_set1_epi8(p->key[off]), b=_mm512_set1_epi8(p->key[off+1]);
    const __m512i c=_mm512_set1_epi8(p->key[2]), bit=_mm512_set1_epi8(32);
    unsigned active=0;
    while (end-at>=4*stride) {
        uint64_t hit[4];
        for (int k=0; k<4; ++k) {
            __m512i x=_mm512_loadu_si512(s+at+off+k*stride);
            if (mode==FOLDED) x=_mm512_or_si512(x,bit);
            __mmask64 m=_kand_mask64(_mm512_cmpeq_epi8_mask(x,a),
                                     _kshiftri_mask64(_mm512_cmpeq_epi8_mask(x,b),1));
            if (mode==TRIPLE)
                m=_kand_mask64(m,_kshiftri_mask64(_mm512_cmpeq_epi8_mask(x,c),2));
            hit[k]=m;
        }
        if (hit[0]|hit[1]|hit[2]|hit[3]) {
            if (mode==PAIR && ++active>2) break;
            for (int k=0; k<4; ++k)
                for (uint64_t m=hit[k]; m; m&=m-1) {
                    jint pos=at+k*stride+__builtin_ctzll(m);
                    visit(s,pos,p,r,mode);
                    if (r->size==CAP) return pos+1;
                }
        }
        at+=4*stride;
    }
    return at;
}
#endif

static PREPARED_TARGET jint vectors(const uint8_t *s,jint at,jint end,const Plan *p,Results *r) {
    if (p->fold) at=groups(s,at,end,p,r,FOLDED);
    else {
        at=groups(s,at,end,p,r,PAIR);
        if (r->size<CAP) at=groups(s,at,end,p,r,TRIPLE);
    }
    return scalar(s,at,end,p,r);
}
#endif

static Scanner choose(void) {
#if defined(__aarch64__) && !defined(__AARCH64EB__)
    return vectors;
#elif defined(__x86_64__)
    if (__builtin_cpu_supports("avx512f") && __builtin_cpu_supports("avx512bw")) return vectors;
#endif
    return scalar;
}

JNIEXPORT void JNICALL Java_no_rmz_rmatch_jni_prepared_Kernel_packV1
  (JNIEnv *env,jclass cls,jstring text,jbyteArray units) {
    (void)cls;
    enum { CHUNK=2048 };
    jchar block[CHUNK];
    jbyte bytes[CHUNK];
    if (!text || !units) return;
    const jint n=(*env)->GetStringLength(env,text);
    if (n!=(*env)->GetArrayLength(env,units)) return;
    for (jint at=0; at<n;) {
        jint count=n-at>CHUNK ? CHUNK : n-at;
        (*env)->GetStringRegion(env,text,at,count,block);
        if ((*env)->ExceptionCheck(env)) return;
        for (jint i=0; i<count; ++i)
            bytes[i]=block[i]<128 ? (jbyte)block[i] : (jbyte)-1;
        (*env)->SetByteArrayRegion(env,units,at,count,bytes);
        if ((*env)->ExceptionCheck(env)) return;
        at+=count;
    }
}

JNIEXPORT jlong JNICALL Java_no_rmz_rmatch_jni_prepared_Kernel_nextV1
  (JNIEnv *env,jclass cls,jbyteArray units,jbyteArray key,jboolean fold,jint from,jintArray out) {
    (void)cls;
    if (!units || !key || !out || from<0 || fold>JNI_TRUE
        || (*env)->GetArrayLength(env,out)<(fold ? 2*CAP : CAP)) return -2;
    Plan p;
    p.n=(*env)->GetArrayLength(env,key);
    p.fold=fold;
    if (p.n<3 || p.n>(fold ? 6 : 3)) return -2;
    const jint limit=(*env)->GetArrayLength(env,units)-p.n+1;
    if (from>=limit) return -2;
    (*env)->GetByteArrayRegion(env,key,0,p.n,p.key);
    if ((*env)->ExceptionCheck(env) || !valid(&p)) return -2;
    Scanner scan=choose();
    Results r;
    r.size=0;
    jint at=from;
    for (int part=0; part<32 && at<limit && r.size<CAP; ++part) {
        const jint end=limit-at>WINDOW ? at+WINDOW : limit;
        jboolean copied=JNI_FALSE;
        void *loan=(*env)->GetPrimitiveArrayCritical(env,units,&copied);
        if (!loan) return -2;
        if (!copied) at=scan(loan,at,end,&p,&r);
        (*env)->ReleasePrimitiveArrayCritical(env,units,loan,JNI_ABORT);
        if (copied) return -1;
    }
    if (r.size) (*env)->SetIntArrayRegion(env,out,0,fold ? 2*r.size : r.size,r.data);
    return ((jlong)at<<32) | r.size;
}
