/* Shared candidate filters. Each verifier checks the original buffer or a bounded projection. */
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
