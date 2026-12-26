// All eight rules share the same four digits. A match can start up to 28
// bytes before its anchor. Copy just the bounded region into sanitizer memory.
#include "../native/anchored.c"
#include <assert.h>
#include <stdio.h>
#include <stdlib.h>

static int checks, resumes;
static void check(Scan fn,const SetPlan *p,const uint8_t *s,int total){
    for(int pos=0;pos<total-3;){
        int end=total-pos-3, avail=total-pos;
        if(end>BLOCK)end=BLOCK;
        if(avail>BLOCK+LOOK)avail=BLOCK+LOOK;
        int back=pos>BACK ? BACK : pos;
        uint8_t *buf=malloc(avail+back);
        assert(buf);
        for(int i=0;i<avail+back;i++)buf[i]=s[pos-back+i];
        SetOutput out;
        out.size=0;
        int n=fn(p,buf+back,pos,end,avail,&out);
        free(buf);
        assert(n>0 && n<=end && out.size>=0 && out.size<=BATCH);
        resumes+=(n<end);
        int q=0;
        for(int i=pos;i<pos+n;i++){
            int digits=0;
            while(digits<4 && s[i+digits]>='0' && s[i+digits]<='9')digits++;
            if(digits!=4)continue;
            for(int j=0;j<NR;j++){
                int offset=4*j;
                if(i<offset)continue;
                int k=0;
                while(k<offset && s[i-k-1]=='7')k++;
                if(k!=offset)continue;
                assert(q<out.size && out.data[3*q]==i-offset && out.data[3*q+1]==j
                       && out.data[3*q+2]==offset+4);
                q++;
            }
        }
        assert(q==out.size);
        pos+=n;
    }
    checks++;
}

static void exercise(Scan fn){
    SetPlan p={0};
    p.count=NR;
    p.members[0]=255;
    for(int j=0;j<NR;j++){
        int n=4*j;
        p.plan[j][WIDTH]=n+4;
        p.plan[j][OFFSET]=n;
        for(int k=0;k<n+4;k++)p.plan[j][FIRST+k]=k<n?'7':128;
    }
    add_mask(&p,0);
    uint8_t s[BLOCK+200];
    memset(s,'7',sizeof s);
    for(int n=4;n<200;n++)check(fn,&p,s,n);
    assert(resumes>0);
    memset(s,0xf7,BLOCK-64);
    s[BLOCK+7]='X';
    for(int n=0;n<100;n++)check(fn,&p,s,BLOCK+n);
}
int main(void){
    Scan f[5]={scalar_set};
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
    for (int i=0;i<nf;i++) exercise(f[i]);
    printf("PASS native anchors implementations=%d trials=%d resumes=%d\n",nf,checks,resumes);
}
