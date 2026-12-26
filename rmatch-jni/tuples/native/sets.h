/* Small literal-set experiment. Read low bytes in bounded regions. A lane denotes a start, a bit denotes a bucket.
 * Four lookup keys can only reject. Check both endpoints here and the entire UTF-16 literal in Java. */
#include "no_rmz_rmatch_jni_tuples_TupleFields_SetsKernel.h"
enum { BLOCK=8192, NR=16, STRIDE=33, BATCH=1024 };
typedef struct {
    uint8_t plan[NR][STRIDE];
    uint8_t table[4][16];
    uint8_t exact[4][64];
    jint count;
} SetPlan;
typedef struct { jint data[2*BATCH]; jint size; } SetOutput;

// A leading zero denotes an anchored fixed-width decimal tuple. No JNI
// operations are performed while verifying these bounded projected units.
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
static inline int candidate(const uint8_t *s,const uint8_t *key,int len) {
    if (key[1]) return !memcmp(s,key+1,4) && !memcmp(s+len-4,key+len-3,4);
    for (int j=0;j<len;++j) {
        if (key[1+j]) { if (s[j]!=key[1+j]) return 0; }
        else if ((unsigned)(s[j]-'0')>9u) return 0;
    }
    return 1;
}

static inline void verify_set(const SetPlan *p,const uint8_t *s,jint index,jint remaining,
                              unsigned mask,SetOutput *out) {
    unsigned ids=(mask|(mask<<8)) & ((1u<<p->count)-1u);
    while (ids) {
        int id=__builtin_ctz(ids);
        const uint8_t *key=p->plan[id];
        jint len=key[0];
        if (len<=remaining && candidate(s,key,len)) {
            out->data[2*out->size]=index;
            out->data[2*out->size+1]=id;
            out->size++;
        }
        ids&=ids-1;
    }
}

#include "lanes.h"

JNIEXPORT jlong JNICALL Java_no_rmz_rmatch_jni_tuples_TupleFields_00024SetsKernel_scanBytes
  (JNIEnv *env,jclass cls,jbyteArray text,jint total,jint stop,jcharArray plan,jint count,jint from,jintArray output) {
    (void)cls;
    if (!plan || !output || !text || count<4 || count>NR || from<0
        || (*env)->GetArrayLength(env,plan)<count*STRIDE
        || (*env)->GetArrayLength(env,output)<2*BATCH) return 0;
    if (total<4 || total>(*env)->GetArrayLength(env,text) || stop>total-3 || from>=stop) return 0;
    SetPlan p={0};
    p.count=count;
    jchar keys[NR*STRIDE];
    (*env)->GetCharArrayRegion(env,plan,0,count*STRIDE,keys);
    if ((*env)->ExceptionCheck(env)) return 0;
    for (int k=0;k<count;k++) {
        for (int j=0; j<STRIDE; ++j) {
            if(keys[k*STRIDE+j]>127) return 0;
            p.plan[k][j]=(uint8_t)keys[k*STRIDE+j];
        }
        if (p.plan[k][0]<4 || p.plan[k][0]>=STRIDE) return 0;
        add_mask(&p,k);
    }
    SetOutput out;
    out.size=0;
    jboolean copied=JNI_FALSE;
    jint at=from;
    jint (*scan)(const SetPlan*,const uint8_t*,jint,jint,jint,SetOutput*)=scalar_set;
#if defined(__aarch64__) && !defined(__AARCH64EB__)
    scan=neon_set;
#elif defined(__x86_64__)
    if (__builtin_cpu_supports("avx512f") && __builtin_cpu_supports("avx512bw")) scan=__builtin_cpu_supports("avx512vbmi") ? permute64 : lanes64;
    else if (__builtin_cpu_supports("ssse3")) scan=ssse3_set;
#endif
    for (int part=0;part<64 && at<stop && out.size<=BATCH-count;part++) {
        jint left=total-at;
        jint starts=stop-at>BLOCK ? BLOCK : stop-at;
        jint available=left>BLOCK+STRIDE-2 ? BLOCK+STRIDE-2 : left;
        // Hold a private array only for bounded, nonblocking work.
        // No JNI calls, callbacks, Java output writes or CPU dispatch during the loan.
        jboolean isCopy=JNI_FALSE;
        const uint8_t *base=(*env)->GetPrimitiveArrayCritical(env,text,&isCopy);
        if (!base) return 0;
        jint consumed=scan(&p,base+at,at,starts,available,&out);
        (*env)->ReleasePrimitiveArrayCritical(env,text,(void *)base,JNI_ABORT);
        at+=consumed;
        if (isCopy) { copied=JNI_TRUE; break; }
    }
    if (out.size) (*env)->SetIntArrayRegion(env,output,0,2*out.size,out.data);
    return (copied ? INT64_MIN : 0) | ((jlong)at<<32) | out.size;
}
