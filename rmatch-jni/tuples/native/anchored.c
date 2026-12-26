#include <stdint.h>
#include <stddef.h>
#include <string.h>
#if defined(__aarch64__) && !defined(__AARCH64EB__)
#include <arm_neon.h>
#elif defined(__x86_64__)
#include <immintrin.h>
#endif
#include "no_rmz_rmatch_jni_tuples_ByteAnchoredFields_Kernel.h"

enum { BLOCK=8192, NR=8, STRIDE=36, BATCH=1024, LOOK=96, BACK=32 };
enum { WIDTH=0, OFFSET=1, GROUP=2, FIRST=3, RUN=35 };
typedef struct {
    jchar plan[NR][STRIDE];
    uint8_t table[4][16], exact[4][64], members[NR];
    jint count;
} SetPlan;
typedef struct { jint data[3*BATCH]; jint size; } SetOutput;

static inline int accepts(unsigned key,unsigned c) {
    if (key<128) return key==c;
    if (key==128) return c-'0'<10;
    if (key==129) return c-'0'<10 || c-'A'<6;
    if (key==130) return c-'0'<10 || (c|32u)-'a'<6;
    if (key==131) return c-'A'<26;
    return ((key>>7)&127)==c || (key&127)==c;
}

static void add_mask(SetPlan *p,int id) {
    const jchar *key=p->plan[id];
    for (int j=0;j<4;++j) {
        unsigned token=key[FIRST+key[OFFSET]+j];
        for (unsigned c=0;c<128;++c) if (accepts(token,c)) {
            p->exact[j][c&63]|=1u<<id;
            p->table[j][c&15]|=1u<<id;
        }
    }
}

static inline int suffix(const jchar *key,const uint8_t *s,int left) {
    int n=key[WIDTH]-key[OFFSET];
    if (n>left) return -1;
    const jchar *a=key+FIRST+key[OFFSET];
    int fixed=key[RUN] ? n-2 : n;
    for (int i=0;i<fixed;++i) if (!accepts(a[i],s[i])) return -1;
    if (!key[RUN]) return n;
    int pos=fixed;
    while (pos<left && accepts(a[fixed],s[pos])) {
        if (pos==fixed+64) return 0;
        ++pos;
    }
    return pos>fixed && pos<left && s[pos]==a[fixed+1] ? pos+1 : -1;
}

static inline int prefix(const jchar *key,const uint8_t *s,int length) {
    for (int j=0;j<length;++j) if (!accepts(key[FIRST+j],s[j])) return 0;
    return 1;
}

// An anchor represents a whole group. Check the shared suffix once, then
// emit every independently matching left extension, including shorter rules.
static inline void verify_set(const SetPlan *p,const uint8_t *s,jint index,jint remaining,
                              unsigned mask,SetOutput *out) {
    while (mask) {
        int group=__builtin_ctz(mask);
        mask&=mask-1;
        int n=suffix(p->plan[group],s,remaining);
        if (n<0) continue;
        unsigned members=p->members[group];
        while (members) {
            int id=__builtin_ctz(members);
            members&=members-1;
            const jchar *key=p->plan[id];
            int offset=key[OFFSET];
            if (index<offset || !prefix(key,s-offset,offset)) continue;
            int at=3*out->size++;
            out->data[at]=index-offset;
            out->data[at+1]=id;
            out->data[at+2]=n ? n+offset : 0;
        }
    }
}

#include "lanes.h"

typedef jint (*Scan)(const SetPlan*,const uint8_t*,jint,jint,jint,SetOutput*);
static Scan select_scan(void) {
#if defined(__aarch64__) && !defined(__AARCH64EB__)
    return neon_set;
#elif defined(__x86_64__)
    if (__builtin_cpu_supports("avx512f") && __builtin_cpu_supports("avx512bw"))
        return __builtin_cpu_supports("avx512vbmi") ? permute64 : lanes64;
    if (__builtin_cpu_supports("ssse3")) return ssse3_set;
#endif
    return scalar_set;
}

static int decode(JNIEnv *env, jcharArray plan, SetPlan *p) {
    int size=(*env)->GetArrayLength(env,plan);
    if (size<4*STRIDE || size>NR*STRIDE || size%STRIDE) return 0;
    (*env)->GetCharArrayRegion(env,plan,0,size,(jchar *)p->plan);
    if ((*env)->ExceptionCheck(env)) return 0;
    p->count=size/STRIDE;
    for (int k=0;k<p->count;k++) {
        const jchar *key=p->plan[k];
        int group=key[GROUP];
        if (group>k || key[WIDTH]>32 || key[RUN]>1 ||
            key[OFFSET]+4+2*key[RUN]>key[WIDTH]) return 0;
        if (group==k) add_mask(p,k);
        p->members[group]|=1u<<k;
    }
    return 1;
}

JNIEXPORT jlong JNICALL Java_no_rmz_rmatch_jni_tuples_ByteAnchoredFields_00024Kernel_scan
  (JNIEnv *env,jclass cls,jbyteArray text,jcharArray plan,jint from,jintArray output,jboolean regions) {
    (void)cls;
    if (!text || !plan || !output || from<0 || (*env)->GetArrayLength(env,output)<3*BATCH) return 0;
    int total=(*env)->GetArrayLength(env,text);
    if (from>=total-3) return 0;
    SetPlan p={0};
    if (!decode(env,plan,&p)) return 0;
    Scan scan=select_scan();
    SetOutput out;
    out.size=0;
    jboolean copied=JNI_FALSE;
    int at=from;
    for (int block=0;block<64 && at<total-3 && out.size<=BATCH-p.count;block++) {
        int left=total-at;
        int starts=left-3>BLOCK ? BLOCK : left-3;
        int available=left>BLOCK+LOOK ? BLOCK+LOOK : left;
        int used;
        if (regions) {
            jbyte bytes[BACK+BLOCK+LOOK];
            int back=at>BACK ? BACK : at;
            (*env)->GetByteArrayRegion(env,text,at-back,available+back,bytes);
            if ((*env)->ExceptionCheck(env)) return 0;
            used=scan(&p,(const uint8_t *)bytes+back,at,starts,available,&out);
        } else {
            const uint8_t *base=(*env)->GetPrimitiveArrayCritical(env,text,&copied);
            if (!base) return 0;
            used=scan(&p,base+at,at,starts,available,&out);
            (*env)->ReleasePrimitiveArrayCritical(env,text,(void *)base,JNI_ABORT);
            if (copied) regions=JNI_TRUE;
        }
        if (used<=0 || used>starts) return 0;
        at+=used;
    }
    if (out.size) (*env)->SetIntArrayRegion(env,output,0,3*out.size,out.data);
    return (copied ? INT64_MIN : 0) | ((jlong)at<<32) | out.size;
}
