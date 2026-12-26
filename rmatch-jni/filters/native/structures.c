/* Bounded UTF-16 start windows. No managed reference survives a call. */
#include "no_rmz_rmatch_jni_structures_StructureMatchers_Native.h"
#include <stdint.h>
#include <string.h>

enum { MAX=64, STRIDE=44, CAP=1024, WINDOW=16384, LONG_RUN=96 };
typedef struct {
    jchar n,m,first,rest;
    jchar prefix[32],suffix[8];
} Entry;
_Static_assert(sizeof(Entry)==STRIDE*sizeof(jchar) && sizeof(jchar)==2,"layout");
typedef struct {
    Entry rules[MAX];
    uint8_t head[128*128], next[MAX], kind[128];
    uint16_t bits[4][32];
    jchar one;
    int several;
    jint total, count, window;
} Plan;
typedef struct { jint items[CAP*3]; jint used; } Results;

/* The low 7 bits only reject starts. Always compare the full UTF-16 prefix. */
static inline int pair_index(const jchar *s) {
    return (s[0]&127)*128+(s[1]&127);
}
static inline void add_bits(Plan *p,const Entry *v,unsigned slot);
static int compile(Plan *p) {
    memset(p->bits,0,sizeof(p->bits));
    p->one=0;
    p->several=0;
    memset(p->head,0,sizeof(p->head));
    memset(p->kind,0,sizeof(p->kind));
    for (int i='a';i<='z';i++) p->kind[i]=1;
    for (int i='A';i<='Z';i++) p->kind[i]=2;
    for (int i='0';i<='9';i++) p->kind[i]=4;
    p->kind['_']=8;
    for (int i=p->count-1;i>=0;i--) {
        const Entry *v=p->rules+i;
        if (v->n<1 || v->n>32 || v->m>8 || (v->first ? !v->m : v->n<3)) return 0;
        add_bits(p,v,(unsigned)i);
        if (v->n==1) {
            uint8_t *row=p->head+(v->prefix[0]&127)*128;
            p->next[i]=row[0];
            memset(row,i+1,128);
        }
    }
    for (int i=p->count-1;i>=0;i--) {
        const Entry *v=p->rules+i;
        if (v->n>1) {
            int key=pair_index(v->prefix);
            p->next[i]=p->head[key];
            p->head[key]=(uint8_t)(i+1);
        }
    }
    /* Bound both starts and candidate checks between VM release points.
     * Chains only point backward in insertion order. Compute their lengths
     * directly so a common prefix cannot multiply the window by 64. */
    int fanout=1;
    for (int i=0;i<p->count;i++) {
        int n=1;
        for (int j=p->next[i];j;j=p->next[j-1]) ++n;
        if (n>fanout) fanout=n;
    }
    p->window=fanout>4 ? 65536/fanout : WINDOW;
    return 1;
}

static inline int accepts(const Plan *p,jchar c,jchar mask) {
    return c<128 && (p->kind[c]&mask);
}
static inline int verify(const Plan *p,const Entry *v,const jchar *s,jint i) {
    if (p->total-i<v->n || memcmp(s+i,v->prefix,sizeof(jchar)*v->n)) return -1;
    jint at=i+v->n;
    if (!v->first) return at;
    if (at>=p->total || !accepts(p,s[at],v->first)) return -1;
    jint word=at++;
    while (at<p->total && accepts(p,s[at],v->rest)) {
        if (at-word>=LONG_RUN) return 0; /* complete in Java after releasing the string */
        ++at;
    }
    if (p->total-at<v->m || memcmp(s+at,v->suffix,sizeof(jchar)*v->m)) return -1;
    return at+v->m;
}
static inline void candidates(const Plan *p,const jchar *s,jint i,int node,Results *out) {
    do {
        int id=node-1;
        int end=verify(p,p->rules+id,s,i);
        if (end>=0) {
            jint *r=out->items+3*out->used++;
            r[0]=i; r[1]=end; r[2]=id;
        }
        node=p->next[id];
    } while (node);
}
static jint scalar(const Plan *p,const jchar *s,jint i,jint limit,Results *out) {
    for (;i<limit;i++) {
        int key=p->head[pair_index(s+i)];
        if (__builtin_expect(key!=0,0)) {
            if (out->used>CAP-p->count) break; /* never split actions at one start */
            candidates(p,s,i,key,out);
        }
    }
    return i;
}

/* Bits identify buckets of compatible expressions. Each table is indexed by
 * the low five bits of one UTF-16 unit. Collisions add work but never report a
 * match without full-width verification. One-unit anchors use a separate test. */
typedef jint (*Scanner)(const Plan*,const jchar*,jint,jint,Results*);
static inline void add_bits(Plan *p,const Entry *v,unsigned slot) {
    if (v->n==1) {
        if (p->one && p->one!=v->prefix[0]) p->several=1;
        p->one=v->prefix[0];
        return;
    }
    uint16_t bit=(uint16_t)(1u<<(slot%16));
    for (int j=0;j<4;j++) {
        if (v->n>j) p->bits[j][v->prefix[j]&31u]|=bit;
        else for (int x=0;x<32;x++) p->bits[j][x]|=bit;
    }
}

#if defined(__x86_64__)
#include <immintrin.h>
__attribute__((target("avx512f,avx512bw")))
static jint x86_scan(const Plan *p,const jchar *s,jint i,jint end,Results *out) {
    const __m512i a=_mm512_loadu_si512(p->bits[0]), b=_mm512_loadu_si512(p->bits[1]);
    const __m512i c=_mm512_loadu_si512(p->bits[2]), d=_mm512_loadu_si512(p->bits[3]);
    const __m512i one=_mm512_set1_epi16((short)p->one);
    for (;end-i>=33;i+=32) {
        __m512i x=_mm512_loadu_si512(s+i);
        __m512i ab=_mm512_and_si512(_mm512_permutexvar_epi16(x,a),
                                    _mm512_permutexvar_epi16(_mm512_loadu_si512(s+i+1),b));
        __m512i cd=_mm512_and_si512(_mm512_permutexvar_epi16(_mm512_loadu_si512(s+i+2),c),
                                    _mm512_permutexvar_epi16(_mm512_loadu_si512(s+i+3),d));
        uint32_t m=_mm512_test_epi16_mask(ab,cd)|_mm512_cmpeq_epi16_mask(x,one);
        while (m) {
            int start=i+__builtin_ctz(m);
            if (out->used>CAP-p->count) return start;
            int node=p->head[pair_index(s+start)];
            if (node) candidates(p,s,start,node,out);
            m&=m-1;
        }
    }
    return scalar(p,s,i,end,out);
}
#elif defined(__aarch64__) && !defined(__AARCH64EB__)
#include <arm_neon.h>
static inline uint8x16_t bytes(const jchar *s) {
    return vuzp1q_u8(vreinterpretq_u8_u16(vld1q_u16(s)),vreinterpretq_u8_u16(vld1q_u16(s+8)));
}
static inline uint8x16x2_t fold_bits(const uint16_t *b) {
    uint8x16x2_t lo=vld2q_u8((const uint8_t*)b),hi=vld2q_u8((const uint8_t*)(b+16));
    uint8x16x2_t z={{vorrq_u8(lo.val[0],lo.val[1]),vorrq_u8(hi.val[0],hi.val[1])}};
    return z;
}
static jint arm_scan(const Plan *p,const jchar *s,jint i,jint end,Results *out) {
    const uint8x16x2_t a=fold_bits(p->bits[0]), b=fold_bits(p->bits[1]);
    const uint8x16x2_t c=fold_bits(p->bits[2]), d=fold_bits(p->bits[3]);
    const uint8x16_t one=vdupq_n_u8((uint8_t)p->one);
    const uint8x16_t keep=vdupq_n_u8(31);
    if (end-i>=32) {
        uint8x16_t x=bytes(s+i);
        for (;end-i>=32;i+=16) {
            uint8x16_t y=bytes(s+i+16),u=vandq_u8(x,keep),v=vandq_u8(y,keep);
            uint8x16_t ab=vandq_u8(vqtbl2q_u8(a,u),vqtbl2q_u8(b,vextq_u8(u,v,1)));
            uint8x16_t cd=vandq_u8(vqtbl2q_u8(c,vextq_u8(u,v,2)),vqtbl2q_u8(d,vextq_u8(u,v,3)));
            uint8x16_t valid=vorrq_u8(vtstq_u8(ab,cd),vceqq_u8(x,one));
            x=y;
            if (!vmaxvq_u8(valid)) continue;
            uint8x8_t compact=vshrn_n_u16(vreinterpretq_u16_u8(valid),4);
            uint64_t m=vget_lane_u64(vreinterpret_u64_u8(compact),0)&UINT64_C(0x1111111111111111);
            while (m) {
                int start=i+(__builtin_ctzll(m)>>2);
                if (out->used>CAP-p->count) return start;
                int node=p->head[pair_index(s+start)];
                if (node) candidates(p,s,start,node,out);
                m&=m-1;
            }
        }
    }
    return scalar(p,s,i,end,out);
}
#endif
static Scanner choose(const Plan *p) {
    if (p->several) return scalar;
#if defined(__x86_64__)
    if (__builtin_cpu_supports("avx512bw") && __builtin_cpu_supports("avx512f")) return x86_scan;
#elif defined(__aarch64__) && !defined(__AARCH64EB__)
    return arm_scan;
#endif
    return scalar;
}

JNIEXPORT jlong JNICALL Java_no_rmz_rmatch_jni_structures_StructureMatchers_00024Native_batchV1
  (JNIEnv *env,jclass cls,jstring text,jcharArray data,jint count,jint from,jintArray output) {
    (void)cls;
    if (!text || !data || !output || from<0 || count<=0 || count>MAX ||
        (*env)->GetArrayLength(env,data)<count*STRIDE ||
        (*env)->GetArrayLength(env,output)<3*CAP) return 0;
    Plan p;
    p.total=(*env)->GetStringLength(env,text);
    p.count=count;
    const jint limit=p.total-2;
    if (from>=limit) return 0;
    (*env)->GetCharArrayRegion(env,data,0,count*STRIDE,(jchar*)p.rules);
    if ((*env)->ExceptionCheck(env) || !compile(&p)) return 0;
    Scanner scan=choose(&p);
    Results out;
    out.used=0;
    jint at=from;
    for (int loan=0;loan<32 && at<limit && out.used<=CAP-count;loan++) {
        jint end=limit-at>p.window ? at+p.window : limit;
        jboolean copy=JNI_FALSE;
        const jchar *s=(*env)->GetStringCritical(env,text,&copy);
        if (!s) return 0;
        if (!copy) at=scan(&p,s,at,end,&out);
        (*env)->ReleaseStringCritical(env,text,s);
        if (copy) return -1;
    }
    if (out.used) (*env)->SetIntArrayRegion(env,output,0,3*out.used,out.items);
    return ((jlong)at<<32)|out.used;
}
#include "identifiers.h"
