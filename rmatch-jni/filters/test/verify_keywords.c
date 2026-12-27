// Compare both filters against every literal at every UTF-16 start.
// Each test allocates exactly the visible units, including the two-unit tail.
#include "../native/keywords.c"
#include <assert.h>
#include <stdio.h>

static int resumes, hits;
static void check(WordPlan *p,int length,int vector){
    jchar *s=calloc(length,sizeof *s);
    assert(s);
    p->total=length;
    for(int i=0;i<length;i++)s[i]='a';
    for(int i=0;i+34<length;i+=51) {
        const jchar *word=p->data[(i/51)%WORDS];
        for(int j=0;j<word[0];j++)s[i+j]=word[j+1];
        // An alias of the leading unit must never pass exact verification.
        for(int j=0;j<word[0];j++)s[i+17+j]=word[j+1];
        s[i+17]+=0x100;
        s[i+33]=0xd800;
        s[i+34]=0x161;
    }
    for(int from=0;from<length-1;){
        p->used=0;
        int next=vector?scan_words(p,s,from,length-1):word_scalar(p,s,from,length-1);
        assert(next>from && next<length && p->used<=WORD_CAP);
        if(next<length-1)resumes++;
        int row=0;
        for(int i=from;i<next;i++)for(int id=0;id<WORDS;id++){
            const jchar *word=p->data[id];
            int j=0;
            while(j<word[0] && i+j<length && s[i+j]==word[1+j])j++;
            if(j!=word[0])continue;
            assert(row<p->used && p->pairs[2*row]==i && p->pairs[2*row+1]==id);
            row++;
        }
        assert(row==p->used);
        hits+=row;
        from=next;
    }
    free(s);
}

int main(void){
    WordPlan *p=calloc(1,sizeof *p);
    assert(p);
    for(int i=0;i<WORDS;i++){
        jchar *word=p->data[i];
        word[0]=2+i%15;
        for(int j=1;j<=word[0];j++)word[j]='a';
        if(i>=15)word[word[0]]='0'+i/15;
    }
    if (!build_words(p,WORDS)) abort();
    for(int vector=0;vector<=1;vector++){
        for(int n=2;n<=100;n++)check(p,n,vector);
        check(p,8200,vector);
    }
    assert(resumes>0);
    // Walk all SIMD lanes with sparse starts, dissimilar keys, short
    // literals, and UTF-16 impostors with the same low bytes.
    const char alphabet[]="0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ_abcdefghijklmnopqrstuvwxyz";
    for(int i=0;i<WORDS;i++){
        jchar *word=p->data[i];
        word[0]=2+i%15;
        for(int j=1;j<=word[0];j++)
            word[j]=alphabet[(i*(2*j+1)+i/7+j*j)%(sizeof alphabet-1)];
    }
    if(!build_words(p,WORDS))abort();
    check(p,8193,1);
    free(p);
    printf("PASS native keywords hits=%d resumes=%d\n",hits,resumes);
}
