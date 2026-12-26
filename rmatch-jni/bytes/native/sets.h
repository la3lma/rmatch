#include "no_rmz_rmatch_jni_bytes_ByteLiteralSets_SetsKernel.h"
enum { BLOCK=8192, NR=16, STRIDE=33, BATCH=1024 };
typedef struct {
    uint8_t plan[NR][STRIDE];
    uint8_t table[4][16];
    uint8_t exact[4][64];
    jint count;
    jint common;
    uint16_t tail[256];
} SetPlan;
typedef struct { jint data[2*BATCH]; jint size; } SetOutput;

// Keys are padded to 32 bytes. Never over-read the input. For long keys two
// overlapping vectors cover the full literal, including any interior bytes.
static inline int same_bytes(const uint8_t *s,const uint8_t *w,int n,int remaining) {
#if !defined(RMATCH_EXACT_MEMCMP) && defined(__aarch64__) && !defined(__AARCH64EB__)
    if (remaining>=16) {
        uint8x16_t diff=veorq_u8(vld1q_u8(s),vld1q_u8(w));
        if (n<16) {
            const uint8x16_t lane={0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15};
            diff=vandq_u8(diff,vcltq_u8(lane,vdupq_n_u8((uint8_t)n)));
        } else if (n>16) {
            diff=vorrq_u8(diff,veorq_u8(vld1q_u8(s+n-16),vld1q_u8(w+n-16)));
        }
        return vmaxvq_u8(diff)==0;
    }
#elif !defined(RMATCH_EXACT_MEMCMP) && defined(__x86_64__)
    if (remaining>=16) {
        __m128i a=_mm_loadu_si128((const __m128i*)s);
        __m128i b=_mm_loadu_si128((const __m128i*)w);
        __m128i eq=_mm_cmpeq_epi8(a,b);
        if (n<=16) {
            unsigned mask=(1u<<n)-1u;
            return ((unsigned)_mm_movemask_epi8(eq)&mask)==mask;
        }
        a=_mm_loadu_si128((const __m128i*)(s+n-16));
        b=_mm_loadu_si128((const __m128i*)(w+n-16));
        return _mm_movemask_epi8(_mm_and_si128(eq,_mm_cmpeq_epi8(a,b)))==65535;
    }
#else
    (void)remaining;
#endif
    return memcmp(s,w,(size_t)n)==0;
}

// For equal widths, one final byte can reject whole groups of colliding
// prefix buckets. This is only a filter. Every surviving key is fully checked.
static void prepare_tail(SetPlan *p) {
    int n=p->plan[0][0];
    for (int j=1;j<p->count;j++) if (p->plan[j][0]!=n) return;
    p->common=n;
    for (int j=0;j<p->count;j++) p->tail[p->plan[j][n]]|=(uint16_t)(1u<<j);
}

static inline void verify_set(const SetPlan *p,const uint8_t *s,jint index,jint remaining,
                              unsigned mask,SetOutput *out) {
    unsigned ids=(mask|(mask<<8)) & ((1u<<p->count)-1u);
    if (p->common) {
        if (remaining<p->common) return;
        ids&=p->tail[s[p->common-1]];
    }
    while (ids) {
        int id=__builtin_ctz(ids);
        const uint8_t *key=p->plan[id];
        jint len=key[0];
        if (len<=remaining && same_bytes(s,key+1,len,remaining)) {
            out->data[2*out->size]=index;
            out->data[2*out->size+1]=id;
            out->size++;
        }
        ids&=ids-1;
    }
}

static jint scalar_set(const SetPlan *p,const uint8_t *s,jint from,jint end,jint available,SetOutput *out) {
    jint i=0;
    for (;i<end && out->size<=BATCH-p->count;++i) {
        unsigned bits=p->table[0][s[i]&15] & p->table[1][s[i+1]&15]
                    & p->table[2][s[i+2]&15] & p->table[3][s[i+3]&15];
        if (bits) verify_set(p,s+i,from+i,available-i,bits,out);
    }
    return i;
}

#if defined(__aarch64__) && !defined(__AARCH64EB__)
static inline uint8x16_t indices(const uint8_t *s) {
    return vandq_u8(vld1q_u8(s),vdupq_n_u8(15));
}
static jint neon_set(const SetPlan *p,const uint8_t *s,jint from,jint end,jint available,SetOutput *out) {
    uint8x16_t a=vld1q_u8(p->table[0]),b=vld1q_u8(p->table[1]);
    uint8x16_t c=vld1q_u8(p->table[2]),d=vld1q_u8(p->table[3]);
    jint i=0;
    if (end>=32) {
        uint8x16_t x=indices(s);
        for (;end-i>=32;i+=16) {
            uint8x16_t y=indices(s+i+16);
            uint8x16_t low=vandq_u8(vqtbl1q_u8(a,x),vqtbl1q_u8(b,vextq_u8(x,y,1)));
            uint8x16_t high=vandq_u8(vqtbl1q_u8(c,vextq_u8(x,y,2)),vqtbl1q_u8(d,vextq_u8(x,y,3)));
            x=y;
            uint8x16_t bits=vandq_u8(low,high);
            if (vmaxvq_u8(bits)) {
                uint8_t slots[16];
                vst1q_u8(slots,bits);
                uint8x16_t ok=vcgtq_u8(bits,vdupq_n_u8(0));
                uint8x8_t compact=vshrn_n_u16(vreinterpretq_u16_u8(ok),4);
                uint64_t m=vget_lane_u64(vreinterpret_u64_u8(compact),0)&UINT64_C(0x1111111111111111);
                while (m) {
                    jint j=__builtin_ctzll(m)>>2;
                    if (out->size>BATCH-p->count) return i+j;
                    verify_set(p,s+i+j,from+i+j,available-i-j,slots[j],out);
                    m&=m-1;
                }
            }
        }
    }
    return i+scalar_set(p,s+i,from+i,end-i,available-i,out);
}
#elif defined(__x86_64__)
static inline __m128i indices(const uint8_t *s) {
    return _mm_and_si128(_mm_loadu_si128((const __m128i*)s),_mm_set1_epi8(15));
}
__attribute__((target("ssse3")))
static jint ssse3_set(const SetPlan *p,const uint8_t *s,jint from,jint end,jint available,SetOutput *out) {
    __m128i a=_mm_loadu_si128((const __m128i*)p->table[0]),b=_mm_loadu_si128((const __m128i*)p->table[1]);
    __m128i c=_mm_loadu_si128((const __m128i*)p->table[2]),d=_mm_loadu_si128((const __m128i*)p->table[3]);
    jint i=0;
    if (end>=32) {
        __m128i x=indices(s);
        for (;end-i>=32;i+=16) {
            __m128i y=indices(s+i+16);
            __m128i lo=_mm_and_si128(_mm_shuffle_epi8(a,x),_mm_shuffle_epi8(b,_mm_alignr_epi8(y,x,1)));
            __m128i hi=_mm_and_si128(_mm_shuffle_epi8(c,_mm_alignr_epi8(y,x,2)),_mm_shuffle_epi8(d,_mm_alignr_epi8(y,x,3)));
            x=y;
            __m128i bits=_mm_and_si128(lo,hi);
            unsigned m=(unsigned)_mm_movemask_epi8(_mm_cmpeq_epi8(bits,_mm_setzero_si128()))^65535u;
            if (m) {
                uint8_t slots[16];
                _mm_storeu_si128((__m128i*)slots,bits);
                while (m) {
                    jint j=__builtin_ctz(m);
                    if (out->size>BATCH-p->count) return i+j;
                    verify_set(p,s+i+j,from+i+j,available-i-j,slots[j],out);
                    m&=m-1;
                }
            }
        }
    }
    return i+scalar_set(p,s+i,from+i,end-i,available-i,out);
}
#endif


#if defined(__x86_64__)
// Four aligned-by-start shuffles. A candidate at the last lane can read three
// units into the lookahead, which is present even for a partial final block.
__attribute__((target("avx512f,avx512bw")))
static jint lanes64(const SetPlan *p,const uint8_t *s,jint from,jint end,jint available,SetOutput *out) {
    __m512i a=_mm512_broadcast_i32x4(_mm_loadu_si128((const __m128i*)p->table[0]));
    __m512i b=_mm512_broadcast_i32x4(_mm_loadu_si128((const __m128i*)p->table[1]));
    __m512i c=_mm512_broadcast_i32x4(_mm_loadu_si128((const __m128i*)p->table[2]));
    __m512i d=_mm512_broadcast_i32x4(_mm_loadu_si128((const __m128i*)p->table[3]));
    const __m512i nibble=_mm512_set1_epi8(15);
    jint i=0;
    for (;end-i>=64;i+=64) {
        __m512i first=_mm512_shuffle_epi8(a,_mm512_and_si512(_mm512_loadu_si512(s+i),nibble));
        __m512i second=_mm512_shuffle_epi8(b,_mm512_and_si512(_mm512_loadu_si512(s+i+1),nibble));
        __m512i third=_mm512_shuffle_epi8(c,_mm512_and_si512(_mm512_loadu_si512(s+i+2),nibble));
        __m512i fourth=_mm512_shuffle_epi8(d,_mm512_and_si512(_mm512_loadu_si512(s+i+3),nibble));
        __m512i bits=_mm512_and_si512(_mm512_and_si512(first,second),_mm512_and_si512(third,fourth));
        uint64_t m=_mm512_test_epi8_mask(bits,bits);
        if (m) {
            // Keep the spill explicitly aligned, including on sanitizer fake stacks.
            _Alignas(64) uint8_t slots[64];
            _mm512_storeu_si512(slots,bits);
            while (m) {
                jint j=__builtin_ctzll(m);
                if (out->size>BATCH-p->count) return i+j;
                verify_set(p,s+i+j,from+i+j,available-i-j,slots[j],out);
                m&=m-1;
            }
        }
    }
    return i+scalar_set(p,s+i,from+i,end-i,available-i,out);
}
#endif


#if defined(__x86_64__)
// Four aligned-by-start shuffles. A candidate at the last lane can read three
// units into the lookahead, which is present even for a partial final block.
__attribute__((target("avx512f,avx512bw,avx512vbmi")))
static jint permute64(const SetPlan *p,const uint8_t *s,jint from,jint end,jint available,SetOutput *out) {
    __m512i a=_mm512_loadu_si512(p->exact[0]);
    __m512i b=_mm512_loadu_si512(p->exact[1]);
    __m512i c=_mm512_loadu_si512(p->exact[2]);
    __m512i d=_mm512_loadu_si512(p->exact[3]);

    jint i=0;
    for (;end-i>=64;i+=64) {
        __m512i first=_mm512_permutexvar_epi8(_mm512_loadu_si512(s+i),a);
        __m512i second=_mm512_permutexvar_epi8(_mm512_loadu_si512(s+i+1),b);
        __m512i third=_mm512_permutexvar_epi8(_mm512_loadu_si512(s+i+2),c);
        __m512i fourth=_mm512_permutexvar_epi8(_mm512_loadu_si512(s+i+3),d);
        __m512i bits=_mm512_and_si512(_mm512_and_si512(first,second),_mm512_and_si512(third,fourth));
        uint64_t m=_mm512_test_epi8_mask(bits,bits);
        if (m) {
            // Keep the spill explicitly aligned, including on sanitizer fake stacks.
            _Alignas(64) uint8_t slots[64];
            _mm512_storeu_si512(slots,bits);
            while (m) {
                jint j=__builtin_ctzll(m);
                if (out->size>BATCH-p->count) return i+j;
                verify_set(p,s+i+j,from+i+j,available-i-j,slots[j],out);
                m&=m-1;
            }
        }
    }
    return i+scalar_set(p,s+i,from+i,end-i,available-i,out);
}
#endif

typedef jint (*ScanFn)(const SetPlan*,const uint8_t*,jint,jint,jint,SetOutput*);

static jint scan_region(JNIEnv *env,jbyteArray text,jint at,jint starts,jint available,
                        const SetPlan *p,ScanFn scan,SetOutput *out) {
    jbyte window[BLOCK+STRIDE-2];
    (*env)->GetByteArrayRegion(env,text,at,available,window);
    if ((*env)->ExceptionCheck(env)) return 0;
    return scan(p,(const uint8_t*)window,at,starts,available,out);
}

JNIEXPORT jlong JNICALL Java_no_rmz_rmatch_jni_bytes_ByteLiteralSets_00024SetsKernel_scanExact
  (JNIEnv *env,jclass cls,jbyteArray text,jint total,jint stop,jcharArray plan,jint count,jint from,jintArray output,jboolean regions) {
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
        for (int j=0;j<4;j++) p.exact[j][p.plan[k][1+j]&63]|=1u<<(k&7);
        for (int j=0;j<4;j++) p.table[j][p.plan[k][1+j]&15]|=1u<<(k&7);
    }
    prepare_tail(&p);
    SetOutput out;
    out.size=0;
    jboolean copied=JNI_FALSE;
    jint at=from;
    ScanFn scan=scalar_set;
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
        if (regions) {
            jint n=scan_region(env,text,at,starts,available,&p,scan,&out);
            if (n<=0) return 0;
            at+=n;
            continue;
        }
        // Borrow the input array only for bounded, nonblocking work.
        // No JNI calls, callbacks, Java output writes or CPU dispatch during the loan.
        jboolean isCopy=JNI_FALSE;
        const uint8_t *base=(*env)->GetPrimitiveArrayCritical(env,text,&isCopy);
        if (!base) return 0;
        jint consumed=scan(&p,base+at,at,starts,available,&out);
        (*env)->ReleasePrimitiveArrayCritical(env,text,(void *)base,JNI_ABORT);
        at+=consumed;
        if (isCopy) { copied=JNI_TRUE; regions=JNI_TRUE; }
    }
    if (out.size) (*env)->SetIntArrayRegion(env,output,0,2*out.size,out.data);
    return (copied ? INT64_MIN : 0) | ((jlong)at<<32) | out.size;
}
