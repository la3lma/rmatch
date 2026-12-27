// Compare bounded scans with a full-input oracle at every consumed offset.
#include "../native/fields.c"
#include <assert.h>
#include <stdio.h>
#include <stdlib.h>

static int brute(const uint8_t *k,const uint8_t *s,int left){
    int i=0;
    for(;i<k[0];i++){
        int c=k[i+1];
        if(i>=left || (c ? s[i]!=c : s[i]<'0'||s[i]>'9'))return -1;
    }
    if(!k[1])return i;
#ifdef RMATCH_MIXED_RUNS
    if(k[PLUS]==REVERSE)return 0; // confirmed suffix, Java checks the left side
#endif
    while(i<left && s[i]>='0' && s[i]<='9'){
        i++;
        if(!k[PLUS])break;
    }
    if(i==k[0])return -1;
    if(i-k[0]>64)return 0; // deferred even when the suffix will fail
    if(k[SEP])return i<left && (s[i]==' '||s[i]=='\r') ? i+1 : -1;
    for(int j=0;j<k[WIDTH];j++,i++)
        if(i>=left || s[i]!=k[RIGHT+j])return -1;
    return i;
}

static int resumes,checks;
static void check(Scan fn,const SetPlan *p,const uint8_t *s,int total){
    for(int pos=0;pos<total-3;){
        int end=total-pos-3, avail=total-pos;
        if(end>BLOCK)end=BLOCK;
        if(avail>BLOCK+LOOK)avail=BLOCK+LOOK;
        uint8_t *buf=malloc(avail); // exact red zone after borrowed bytes
        assert(buf);
        for (int i=0;i<avail;i++) buf[i]=s[pos+i];
        SetOutput out;
        out.size=0;
        int n=fn(p,buf,pos,end,avail,&out);
        free(buf);
        assert(n>0 && n<=end && out.size>=0 && out.size<=BATCH);
        resumes+=(n<end);
        int q=0;
        for(int i=pos;i<pos+n;i++)for(int j=0;j<p->count;j++){
            int len=brute(p->plan[j],s+i,total-i);
            if(len<0)continue;
            assert(q<out.size && out.data[3*q]==i && out.data[3*q+1]==j
                   && out.data[3*q+2]==len);
            q++;
        }
        assert(q==out.size);
        pos+=n;
    }
    checks++;
}

static void exercise(Scan fn){
    uint8_t s[BLOCK+300];
    SetPlan p={0};
    p.count=NR;
    for(int j=0;j<NR;j++){
        p.plan[j][0]=4;
        add_mask(&p,j);
    }
    memset(s,'9',512);
    int before=resumes;
    check(fn,&p,s,512);
    assert(resumes>before);

    memset(&p,0,sizeof p);
    p.count=NR;
    for(int j=0;j<NR;j++){
        uint8_t *k=p.plan[j];
        k[0]=j==15 ? 32 : 4;
        if(j==0)k[3]=':';
        else {
            memset(k+1,'a',k[0]);
            k[PLUS]=j&1;
#ifdef RMATCH_MIXED_RUNS
            if(j==14)k[PLUS]=REVERSE;
#endif
            k[SEP]=(j%4==1 || j%4==2);
            k[WIDTH]=j==15 ? 32 : j%3;
            memset(k+RIGHT,'!',k[WIDTH]);
        }
        add_mask(&p,j);
    }
#ifdef RMATCH_MIXED_RUNS
    memset(s,'a',sizeof s);
    before=resumes;
    check(fn,&p,s,sizeof s);
    assert(resumes>before);
#endif
    memset(s,0xf1,sizeof s);
    const uint8_t sample[]="aaab4 aa aaaa1\r12:3aaaa9 aaaa34!!";
    _Static_assert(15+sizeof sample<=sizeof s, "sample must fit");
    for (size_t i=0;i<sizeof sample-1;i++) s[15+i]=sample[i];
    memset(s+63,'a',32);
    memset(s+95,'0',64);
    memset(s+159,'!',32);
    for(int n=4;n<=195;n++)check(fn,&p,s,n);
    memset(s+BLOCK-1,'a',32);
    int runs[]={1,63,64,65,200};
    for(int j=0;j<5;j++){
        memset(s+BLOCK+31,'7',runs[j]);
        memset(s+BLOCK+31+runs[j],'!',32);
        check(fn,&p,s,sizeof s);
    }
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
    printf("PASS native fields implementations=%d trials=%d resumes=%d\n",nf,checks,resumes);
}
