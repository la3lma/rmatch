#include <stdint.h>
#include <stddef.h>
#include <string.h>
#if defined(__aarch64__) && !defined(__AARCH64EB__)
#include <arm_neon.h>
#elif defined(__x86_64__)
#include <immintrin.h>
#endif
#ifdef RMATCH_MIXED_RUNS
#include "no_rmz_rmatch_jni_tuples_ByteTupleFields_RunKernel.h"
#define SCAN_ENTRY Java_no_rmz_rmatch_jni_tuples_ByteTupleFields_00024RunKernel_scan
#else
#include "no_rmz_rmatch_jni_tuples_ByteTupleFields_Kernel.h"
#define SCAN_ENTRY Java_no_rmz_rmatch_jni_tuples_ByteTupleFields_00024Kernel_scan
#endif

/* One row per rule. Positions 1..32 hold the literal or decimal template.
 * The remaining bytes describe the run and the required trailing delimiter. */
enum { BLOCK=8192, NR=16, STRIDE=68, BATCH=1024, LOOK=128 };
/* A 32-byte prefix, 64 digits and a 32-byte suffix fit the lookahead.
 * A 65th digit delegates the rest of the match to Java. */
_Static_assert(LOOK>=32+64+32, "insufficient lookahead");
enum { PLUS=33, SEP=34, WIDTH=35, RIGHT=36, REVERSE=2 };
typedef struct {
    uint8_t plan[NR][STRIDE];
    uint8_t table[4][16];
    uint8_t exact[4][64];
    jint count;
} SetPlan;
typedef struct { jint data[3*BATCH]; jint size; } SetOutput;

// A leading zero denotes an anchored fixed-width decimal tuple. No JNI
// operations are performed while verifying a bounded block of original bytes.
static inline void add_mask(SetPlan *p, int id) {
    unsigned bit=1u<<(id&7);
    for (int j=0;j<4;++j) {
        int item=p->plan[id][1+j];
        int first=item?item:'0', last=item?item:'9';
        for (int v=first;v<=last;++v) {
            p->exact[j][v&63]|=bit;
            p->table[j][v&15]|=bit;
        }
    }
}

static inline int digit(uint8_t c) {
    return (unsigned)(c-'0') <= 9;
}

/* Return length, -1 on mismatch or 0 to finish an unbounded run in Java.
 * Never walk an unbounded digit sequence while borrowing the Java array. */
static inline int length_at(const uint8_t *s, int available, const uint8_t *key) {
    int n=key[0];
    if (available<n) return -1;
    if (!key[1]) {
        for (int j=0;j<n;j++) {
            int c=key[1+j];
            if (c ? s[j]!=c : !digit(s[j])) return -1;
        }
        return n;
    }
#ifdef RMATCH_MIXED_RUNS
    // For a suffix anchor Java checks the preceding run after release.
    if (key[PLUS]==REVERSE) return memcmp(s,key+1,n) ? -1 : 0;
#endif
    if (n==available || !digit(s[n]) || memcmp(s,key+1,n)) return -1;
    int pos=n+1;
    if (key[PLUS]) {
        while (pos<available && digit(s[pos])) {
            if (pos==n+64) return 0;
            pos++;
        }
    }
    if (key[SEP]) {
        if (pos==available || (s[pos]!=' ' && s[pos]!='\r')) return -1;
        return pos+1;
    }
    int width=key[WIDTH];
    if (available-pos<width || memcmp(s+pos,key+RIGHT,width)) return -1;
    return pos+width;
}

static inline void verify_set(const SetPlan *p,const uint8_t *s,jint index,jint remaining,
                              unsigned mask,SetOutput *out) {
    unsigned ids=(mask|(mask<<8)) & ((1u<<p->count)-1u);
    while (ids) {
        int id=__builtin_ctz(ids);
        int n=length_at(s,remaining,p->plan[id]);
        if (n>=0) {
            int at=3*out->size++;
            out->data[at]=index;
            out->data[at+1]=id;
            out->data[at+2]=n;
        }
        ids&=ids-1;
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
    if (size<5*STRIDE || size>NR*STRIDE || size%STRIDE) return 0;
    jchar keys[NR*STRIDE];
    (*env)->GetCharArrayRegion(env,plan,0,size,keys);
    if ((*env)->ExceptionCheck(env)) return 0;
    p->count=size/STRIDE;
    for (int k=0;k<p->count;k++) {
        uint8_t *key=p->plan[k];
        for (int j=0;j<STRIDE;j++) {
            if (keys[k*STRIDE+j]>127) return 0;
            key[j]=(uint8_t)keys[k*STRIDE+j];
        }
        if (key[0]<4 || key[0]>32 || key[WIDTH]>32) return 0;
        add_mask(p,k);
    }
    return 1;
}

JNIEXPORT jlong JNICALL SCAN_ENTRY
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
            jbyte bytes[BLOCK+LOOK];
            (*env)->GetByteArrayRegion(env,text,at,available,bytes);
            if ((*env)->ExceptionCheck(env)) return 0;
            used=scan(&p,(const uint8_t *)bytes,at,starts,available,&out);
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
