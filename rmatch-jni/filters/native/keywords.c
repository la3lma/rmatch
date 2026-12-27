#include "no_rmz_rmatch_jni_structures_KeywordMatchers_Native.h"
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#if defined(__x86_64__)
#include <immintrin.h>
#elif defined(__aarch64__) && defined(__ARM_NEON) && defined(__AARCH64EL__)
#include <arm_neon.h>
#define WORD_NEON 1
#endif

enum { WORDS=96, WORD_STRIDE=17, WORD_CAP=6144, WINDOW=8192 };
typedef struct {
    jchar data[WORDS][WORD_STRIDE];
#ifdef WORD_NEON
    uint8_t parts[2][64];
#else
    uint16_t parts[4][64];
#endif
    uint8_t head[4096], next[WORDS];
    uint16_t mask[4096];
    jint pairs[WORD_CAP*2];
    int used, fanout, window, total;
} WordPlan;

// Low six bits select a chain. Its mask admits all third units when
// any two-unit rule shares the bucket. Only exact checks can emit hits.
static inline unsigned pair(const jchar *s) {
    return ((s[0]&63)<<6)|(s[1]&63);
}

static int build_words(WordPlan *p,int count) {
    memset(p->head,0,sizeof p->head);
    memset(p->mask,0,sizeof p->mask);
    memset(p->parts,0,sizeof p->parts);
    int depth[WORDS+1]={0};
    p->fanout=1;
    for(int j=count-1;j>=0;j--) {
        int n=p->data[j][0];
        if(n<2 || n>=WORD_STRIDE)return 0;
        const jchar *w=p->data[j]+1;
        int i=pair(w);
        int link=p->head[i];
        p->next[j]=link;
        p->head[i]=j+1;
        depth[j+1]=depth[link]+1;
        if(depth[j+1]>p->fanout)p->fanout=depth[j+1];
        p->mask[i]|=n==2?65535u:1u<<(w[2]&15);
#ifdef WORD_NEON
        // Two projections of the leading pair. A short literal admits
        // every third unit. Collisions only add exact checks in hit().
        unsigned x=(8*w[0]+w[1])&63, y=(w[0]+8*w[1])&63;
        p->parts[0][x]|=n==2?255u:1u<<(w[2]&7);
        p->parts[1][y]|=n==2?255u:1u<<((w[2]>>2)&7);
#else
        if(n==2){
            p->parts[0][w[0]&63]|=1u<<(w[1]&15);
            p->parts[1][w[1]&63]|=1u<<(w[0]&15);
        }else{
            unsigned h=(w[0]*40503u+w[1]*34283u+w[2])&65535u;
            p->parts[2][h&63]|=1u<<((h>>6)&15);
            p->parts[3][h>>10]|=1u<<((h>>4)&15);
        }
#endif
    }
    p->window=p->fanout>4?32768/p->fanout:WINDOW;
    p->used=0;
    return 1;
}

static inline int tail_equal(const jchar *s,const jchar *word,int n) {
    for(int i=2;i<n;i++)if(s[i]!=word[i])return 0;
    return 1;
}

static inline int hit(WordPlan *p,const jchar *s,int i) {
    unsigned key=pair(s+i);
    int left=p->total-i;
    if(!(p->mask[key] & (1u<<((left>2?s[i+2]:0)&15))))return 1;
    if(p->used>WORD_CAP-p->fanout)return 0;
    for(int node=p->head[key];node;node=p->next[node-1]) {
        const jchar *word=p->data[node-1];
        int n=*word++;
        if(n<=left && word[0]==s[i] && word[1]==s[i+1] &&
           tail_equal(s+i,word,n)) {
            p->pairs[2*p->used]=i;
            p->pairs[2*p->used+1]=node-1;
            ++p->used;
        }
    }
    return 1;
}

static jint word_scalar(WordPlan *p,const jchar *s,jint i,jint end) {
    for(;i<end;i++) if(!hit(p,s,i))break;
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
    for(;end-begin>=33;begin+=32) {
        __m512i a=_mm512_loadu_si512(s+begin);
        __m512i b=_mm512_loadu_si512(s+begin+1);
        __m512i c=_mm512_loadu_si512(s+begin+2);
        __m512i f=_mm512_add_epi16(c,_mm512_add_epi16(
          _mm512_mullo_epi16(a,_mm512_set1_epi16((short)40503)),
          _mm512_mullo_epi16(b,_mm512_set1_epi16((short)34283))));
        // Never read a third unit at the last two-unit start. The scalar
        // tail below also handles two-character matches at end of input.
        uint32_t m=(bucket_hits(p->parts[0],a,b)&bucket_hits(p->parts[1],b,a))
           |(bucket_hits(p->parts[2],f,_mm512_srli_epi16(f,6))
             &bucket_hits(p->parts[3],_mm512_srli_epi16(f,10),_mm512_srli_epi16(f,4)));
        while(m){
            int i=begin+__builtin_ctz(m);
            if(!hit(p,s,i))return i;
            m&=m-1;
        }
    }
    return word_scalar(p,s,begin,end);
}
#elif defined(WORD_NEON)
static inline uint8x16_t low_bytes(const jchar *s) {
    return vcombine_u8(vmovn_u16(vld1q_u16(s)),vmovn_u16(vld1q_u16(s+8)));
}

static inline uint8x16_t admits(uint8x16x4_t table,uint8x16_t a,uint8x16_t b,uint8x16_t c) {
    uint8x16_t key=vandq_u8(vaddq_u8(vshlq_n_u8(a,3),b),vdupq_n_u8(63));
    int8x16_t bit=vreinterpretq_s8_u8(vandq_u8(c,vdupq_n_u8(7)));
    return vtstq_u8(vqtbl4q_u8(table,key),vshlq_u8(vdupq_n_u8(1),bit));
}

static jint word_arm(WordPlan *p,const jchar *s,jint begin,jint end) {
    // end is exclusive for starts, so s[end] is the last readable unit.
    if(end-begin>=31) {
        uint8x16x4_t x=vld1q_u8_x4(p->parts[0]), y=vld1q_u8_x4(p->parts[1]);
        uint8x16_t a=low_bytes(s+begin);
        for(;end-begin>=31;begin+=16) {
            uint8x16_t next=low_bytes(s+begin+16);
            uint8x16_t b=vextq_u8(a,next,1), c=vextq_u8(a,next,2);
            uint8x16_t possible=vandq_u8(admits(x,a,b,c),admits(y,b,a,vshrq_n_u8(c,2)));
            // Keep one bit per nibble and visit candidate starts in order.
            uint8x8_t packed=vshrn_n_u16(vreinterpretq_u16_u8(possible),4);
            uint64_t m=vget_lane_u64(vreinterpret_u64_u8(packed),0) & UINT64_C(0x1111111111111111);
            while(m) {
                int i=begin+__builtin_ctzll(m)/4;
                if(!hit(p,s,i))return i;
                m&=m-1;
            }
            a=next;
        }
    }
    return word_scalar(p,s,begin,end);
}
#endif
static jint scan_words(WordPlan *p,const jchar *s,jint begin,jint end) {
#if defined(__x86_64__)
    if (__builtin_cpu_supports("avx512bw") && __builtin_cpu_supports("avx512f"))
        return word_x86(p,s,begin,end);
#elif defined(WORD_NEON)
    return word_arm(p,s,begin,end);
#endif
    return word_scalar(p,s,begin,end);
}
JNIEXPORT jlong JNICALL Java_no_rmz_rmatch_jni_structures_KeywordMatchers_00024Native_literalsV1
  (JNIEnv *env,jclass cls,jstring text,jcharArray data,jint count,jint from,jintArray output) {
    (void)cls;
    if (!text || !data || !output || from<0 || count<16 || count>WORDS ||
        (*env)->GetArrayLength(env,data)<count*WORD_STRIDE ||
        (*env)->GetArrayLength(env,output)<2*WORD_CAP) return 0;
    jint total=(*env)->GetStringLength(env,text);
    const jint limit=total-1;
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
