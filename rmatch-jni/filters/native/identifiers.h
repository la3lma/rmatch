/* Four UTF-16 units per probe. A hash hit is never sufficient to emit a result. */
#include "no_rmz_rmatch_jni_structures_IdentifierMatchers_Native.h"
#include <stdlib.h>
enum { WORDS = 1024, WORD_STRIDE = 33, WORD_CAP = 4096, HASH_BITS = 12 };
typedef struct {
    jchar data[WORDS][WORD_STRIDE];
#if defined(__x86_64__)
    uint16_t parts[4][64];
#endif
    uint16_t tags[1u<<HASH_BITS];
    uint16_t table[1u<<HASH_BITS], next[WORDS];
    jint pairs[WORD_CAP*2];
    int used, fanout, window, total;
} WordPlan;

/* Callers guarantee four available 16-bit units. Load exactly those
 * units even at the last valid start, without imposing 64-bit alignment. */
static inline uint64_t four(const jchar *p) {
#if defined(__x86_64__)
    return (uint64_t)_mm_cvtsi128_si64(_mm_loadu_si64(p));
#elif defined(__aarch64__) && !defined(__AARCH64EB__)
    return vget_lane_u64(vreinterpret_u64_u16(vld1_u16(p)),0);
#else
    return (uint64_t)p[0] | ((uint64_t)p[1] << 16)
        | ((uint64_t)p[2] << 32) | ((uint64_t)p[3] << 48);
#endif
}
static inline unsigned word_hash(const jchar *key) {
    uint64_t x = four(key);
    return (unsigned)((x*UINT64_C(0x9e3779b97f4a7c15))>>(64-HASH_BITS-4));
}

#if defined(__x86_64__)
enum { P0=0x9e37, P1=0x85eb, P2=0xc2b3, P3=0x27d5 };
static inline unsigned fingerprint(const jchar *s) {
    return ((unsigned)s[0]*P0+(unsigned)s[1]*P1+(unsigned)s[2]*P2+(unsigned)s[3]*P3)&65535u;
}
__attribute__((target("avx512f,avx512bw")))
static inline __m512i fingerprints(const jchar *s) {
    __m512i a=_mm512_mullo_epi16(_mm512_loadu_si512(s),_mm512_set1_epi16((short)P0));
    __m512i b=_mm512_mullo_epi16(_mm512_loadu_si512(s+1),_mm512_set1_epi16((short)P1));
    __m512i c=_mm512_mullo_epi16(_mm512_loadu_si512(s+2),_mm512_set1_epi16((short)P2));
    __m512i d=_mm512_mullo_epi16(_mm512_loadu_si512(s+3),_mm512_set1_epi16((short)P3));
    return _mm512_add_epi16(_mm512_add_epi16(a,b),_mm512_add_epi16(c,d));
}
#endif
static inline int exact_word(const jchar *s,const jchar *v,int n) {
    uint64_t diff=(four(s)^four(v))|(four(s+n-4)^four(v+n-4));
    return !diff && (n<=8 || !memcmp(s+4,v+4,sizeof(*s)*(n-8)));
}
static int build_words(WordPlan *p, jint count) {
#if defined(__x86_64__)
    memset(p->parts,0,sizeof(p->parts));
#endif
    memset(p->tags,0,sizeof(p->tags));
    memset(p->table,0,sizeof(p->table));
    p->fanout=1;
    uint16_t depth[WORDS+1];
    depth[0]=0;
    for (int i=count-1;i>=0;i--) {
        if (p->data[i][0]<4 || p->data[i][0]>=WORD_STRIDE) return 0;
#if defined(__x86_64__)
        unsigned f=fingerprint(p->data[i]+1);
        p->parts[0][f&63]|=1u<<((f>>6)&15);
        p->parts[1][(f>>4)&63]|=1u<<(f>>12);
        p->parts[2][(f>>8)&63]|=1u<<(f&15);
        p->parts[3][f>>10]|=1u<<((f>>4)&15);
#endif
        unsigned hash=word_hash(p->data[i]+1),key=hash>>4;
        p->tags[key]|=1u<<(hash&15);
        int link=p->table[key];
        p->next[i]=(uint16_t)link;
        int n=depth[link]+1;
        depth[i+1]=(uint16_t)n;
        if (n>p->fanout) p->fanout=n;
        p->table[key]=(uint16_t)(i+1);
    }
    p->window=p->fanout>4 ? 65536/p->fanout : WINDOW;
    p->used=0;
    return 1;
}
static inline int word_hit(WordPlan *p,const jchar *s,jint i,unsigned h) {
    int node=p->table[h>>4];
    if (p->used>WORD_CAP-p->fanout) return 0;
    do {
        int slot=node-1;
        const jchar *v=p->data[slot];
        int n=v[0];
        if (n<=p->total-i && exact_word(s+i,v+1,n)) {
            p->pairs[2*p->used]=i;
            p->pairs[2*p->used+1]=slot;
            ++p->used;
        }
        node=p->next[slot];
    } while (node);
    return 1;
}
static jint word_scalar(WordPlan *p,const jchar *s,jint i,jint end) {
    for (;i<end;i++) {
        unsigned h=word_hash(s+i);
        if (__builtin_expect((p->tags[h>>4] & (1u<<(h&15)))!=0,0)) {
            if (!word_hit(p,s,i,h)) return i;
        }
    }
    return i;
}

#if defined(__x86_64__)
__attribute__((target("avx512f,avx512bw")))
static inline uint32_t bucket_hits(const uint16_t *row,__m512i a,__m512i b) {
    __m512i x=_mm512_permutex2var_epi16(_mm512_loadu_si512(row),a,_mm512_loadu_si512(row+32));
    __m512i mask=_mm512_sllv_epi16(_mm512_set1_epi16(1),_mm512_and_si512(b,_mm512_set1_epi16(15)));
    return _mm512_test_epi16_mask(x,mask);
}
__attribute__((target("avx512f,avx512bw")))
static jint word_x86(WordPlan *p,const jchar *s,jint begin,jint end) {
    for (;end-begin>=32;begin+=32) {
        __m512i f=fingerprints(s+begin);
        uint32_t m=bucket_hits(p->parts[0],f,_mm512_srli_epi16(f,6))
                  & bucket_hits(p->parts[1],_mm512_srli_epi16(f,4),_mm512_srli_epi16(f,12))
                  & bucket_hits(p->parts[2],_mm512_srli_epi16(f,8),f)
                  & bucket_hits(p->parts[3],_mm512_srli_epi16(f,10),_mm512_srli_epi16(f,4));
        while (m) {
            int i=begin+__builtin_ctz(m);
            unsigned h=word_hash(s+i);
            if ((p->tags[h>>4] & (1u<<(h&15))) && !word_hit(p,s,i,h)) return i;
            m&=m-1;
        }
    }
    return word_scalar(p,s,begin,end);
}
#endif
static jint scan_words(WordPlan *p,const jchar *s,jint begin,jint end) {
#if defined(__x86_64__)
    if (__builtin_cpu_supports("avx512bw") && __builtin_cpu_supports("avx512f"))
        return word_x86(p,s,begin,end);
#endif
    return word_scalar(p,s,begin,end);
}
JNIEXPORT jlong JNICALL Java_no_rmz_rmatch_jni_structures_IdentifierMatchers_00024Native_literalsV1
  (JNIEnv *env,jclass cls,jstring text,jcharArray data,jint count,jint from,jintArray output) {
    (void)cls;
    if (!text || !data || !output || from<0 || count<128 || count>WORDS ||
        (*env)->GetArrayLength(env,data)<count*WORD_STRIDE ||
        (*env)->GetArrayLength(env,output)<2*WORD_CAP) return 0;
    jint total=(*env)->GetStringLength(env,text);
    const jint limit=total-3;
    if (from>=limit) return 0;
    WordPlan *p=malloc(sizeof(*p));
    if (!p) return -2;
    jlong answer=0;
    p->total=total;
    (*env)->GetCharArrayRegion(env,data,0,count*WORD_STRIDE,p->data[0]);
    if ((*env)->ExceptionCheck(env) || !build_words(p,count)) goto done;
    jint at=from;
    for (int loan=0;loan<32 && at<limit && p->used<=WORD_CAP-p->fanout;loan++) {
        jint end=limit-at>p->window ? at+p->window : limit;
        jboolean copy=JNI_FALSE;
        const jchar *s=(*env)->GetStringCritical(env,text,&copy);
        if (!s) goto done;
        if (!copy) at=scan_words(p,s,at,end);
        (*env)->ReleaseStringCritical(env,text,s);
        if (copy) { answer=-1; goto done; }
    }
    if (p->used) (*env)->SetIntArrayRegion(env,output,0,2*p->used,p->pairs);
    answer=((jlong)at<<32)|p->used;
done:
    free(p);
    return answer;
}
