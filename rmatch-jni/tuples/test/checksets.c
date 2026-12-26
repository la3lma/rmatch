// Every SIMD path and the scalar fallback must produce the same ordered candidate
// stream as a naive endpoint search, even across batch and block boundaries.
#include "../native/events.c"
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
            if(total-i<len) continue;
            if (!word[0]) {
                int valid=1;
                for(int q0=0;q0<len;q0++){
                    int ch=s[i+q0];
                    valid &= word[q0] ? ch==word[q0] : ch>='0' && ch<='9';
                }
                if(!valid)continue;
            } else if(memcmp(word,s+i,4)||memcmp(word+len-4,s+i+len-4,4))continue;
            assert(q<r.size && r.data[q*2]==i && r.data[2*q+1]==j);
            ++q;
        }
        assert(q==r.size);
        pos+=n;
    }
    ++checks;
}
int main(void){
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
    for(int z=0;z<640;z++){
        int n=z<256 ? z+4 : z<608 ? (int)(rnd()%900)+4 : BLOCK+(z-608);
        int dense=z%9==0;
        SetPlan p={0};
        p.count=4+rnd()%13;
        uint8_t *s=malloc(n);
        assert(s);
        for(int i=0;i<n;++i)s[i]=dense?'a':rnd()%256;
        for(int i=0;i<p.count;++i){
            int len=4+rnd()%29;
            uint8_t *w=p.plan[i]+1;
            w[-1]=(uint8_t)len;
            for(int j=0;j<len;++j)w[j]=dense?'a':'A'+rnd()%26;
            if(!dense && i%4==0) for(int j=0;j<len;j++) w[j]=(j%3==2)?':':0;
            add_mask(&p,i);
            if (n>=len){
                int at=i==p.count-1?n-len:(int)(rnd()%(n-len+1));
                for(int j=0;j<len;j++) s[at+j]=w[j]?w[j]:'0'+rnd()%10;
                if(len>8 && i%3==0)s[at+4]^=16;
            }
        }
        for(int k=0;k<nf;++k)check(f[k],&p,s,n);
        free(s);
    }
    assert(resumes>0);
    printf("PASS native endpoints implementations=%d trials=%d resumes=%d\n",nf,checks,resumes);
}
