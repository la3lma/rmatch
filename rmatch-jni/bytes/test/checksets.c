// Every SIMD path and the scalar fallback must produce the same ordered candidate
// stream as a naive exact search, even across batch and block boundaries.
#include "../native/bytes.c"
#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
typedef jint (*Fn)(const SetPlan*,const uint8_t*,jint,jint,jint,SetOutput*);
static unsigned state=531133;
static unsigned rnd(void){ state=state*1664525+1013904223; return state>>8; }
static int resumes,checks;
static void check(Fn fn,const SetPlan *p,const uint8_t *s,int total){
    int pos=0;
    while (pos<total-3) {
        SetOutput r;
        r.size=0;
        int end=total-pos-3;
        if(end>BLOCK)end=BLOCK;
        int n=fn(p,s+pos,pos,end,total-pos,&r);
        assert(n>0 && n<=end && r.size>=0 && r.size<=BATCH);
        resumes+=(n<end);
        int q=0;
        for(int i=pos;i<pos+n;++i) for(int j=0;j<p->count;++j){
            const uint8_t *word=p->plan[j]+1;
            int len=word[-1];
            if(total-i<len || memcmp(word,s+i,(size_t)len)) continue;
            assert(q<r.size && r.data[q*2]==i && r.data[2*q+1]==j);
            ++q;
        }
        assert(q==r.size);
        pos+=n;
    }
    ++checks;
}
int main(void){
    for(int n=4;n<=32;n++) for(int r=n;r<=40;r++) {
        uint8_t *x=malloc(r),*w=malloc(32);
        assert(x && w);
        memset(x,165,r);memset(w,165,32);
        for(int i=0;i<r;i++){
            x[i]^=128;
            assert(!!same_bytes(x,w,n,r)==(i>=n));
            x[i]^=128;
        }
        assert(same_bytes(x,w,n,r));
        free(x);free(w);
    }
    Fn f[5]={scalar_set};
    int nf=1;
#if defined(__aarch64__) && !defined(__AARCH64EB__)
    f[nf++]=neon_set;
#elif defined(__x86_64__)
    if (__builtin_cpu_supports("ssse3")) f[nf++]=ssse3_set;
    if (__builtin_cpu_supports("avx512f") && __builtin_cpu_supports("avx512bw")) {
        f[nf++]=lanes64;
        if (__builtin_cpu_supports("avx512vbmi")) f[nf++]=permute64;
    }
#endif
    for(int z=0;z<1000;z++){
        int n=z<256 ? z+4 : z<608 ? (int)(rnd()%900)+4 : BLOCK+(z-608);
        int dense=z%9==0;
        SetPlan p={0};
        p.count=4+rnd()%13;
        uint8_t *s=malloc(n);
        assert(s);
        for(int i=0;i<n;++i)s[i]=dense?'a':rnd()%256;
        for(int i=0;i<p.count;++i){
            int len=z>=640 ? 4+z%29 : 4+(int)(rnd()%29);
            uint8_t *w=p.plan[i]+1;
            w[-1]=(uint8_t)len;
            for(int j=0;j<len;++j)w[j]=dense?'a':'A'+rnd()%26;
            if(z>=640 && z%3!=0) {
                memset(w,'a',len);
                w[len-1]=(uint8_t)('A'+i);
            }
            for(int j=0;j<4;++j){
                p.table[j][w[j]&15]|=1u<<(i&7);
                p.exact[j][w[j]&63]|=1u<<(i&7);
            }
            if (n>=len){
                int at=i==p.count-1?n-len:(int)(rnd()%(n-len+1));
                assert(at >= 0 && at <= n-len);
                for (int j=0; j<len; ++j) s[at+j]=w[j];
                if(len>8 && i%3==0)s[at+4]^=16;
            }
        }
        prepare_tail(&p);
        if (z>=640) assert(p.common==4+z%29);
        for(int k=0;k<nf;++k)check(f[k],&p,s,n);
        free(s);
    }
    assert(resumes>0);
    printf("PASS exact matches implementations=%d trials=%d resumes=%d\n",nf,checks,resumes);
}
