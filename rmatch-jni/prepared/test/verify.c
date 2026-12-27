/* Standalone differential oracle for scalar, host SIMD and JNI batch handling. */
#include "../native/prepared.c"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define CHECK(ok) do { if (!(ok)) { fprintf(stderr,"failure at line %d: %s\n",__LINE__,#ok); abort(); } } while (0)

static int cases, batches, continuations;

/* Use explicit uppercase and lowercase alternatives rather than bit folding. */
static int expected(const uint8_t *s,const Plan *p) {
    int bits=0;
    for (int i=0; i<p->n; ++i) {
        if (s[i]==p->key[i]) continue;
        if (!p->fold || s[i]!=p->key[i]-'a'+'A') return -1;
        bits+=1<<i;
    }
    return bits;
}

static void verify(Scanner scan,const Plan *p,const uint8_t *s,int n,int at) {
    const int limit=n-p->n+1;
    ++cases;
    while (at<limit) {
        const int end=limit-at>WINDOW ? at+WINDOW : limit;
        struct { uint64_t head; Results r; uint64_t tail; } f;
        const uint64_t guard=UINT64_C(0x7ce1ee6745af9328);
        f.head=f.tail=guard;
        f.r.size=0;
        int next=scan(s,at,end,p,&f.r);
        ++batches;
        CHECK(f.head==guard && f.tail==guard);
        CHECK(next>at && next<=end && f.r.size>=0 && f.r.size<=CAP);
        if (next<end) {
            CHECK(f.r.size==CAP);
            ++continuations;
        }
        int seen=0;
        for (int i=at; i<next; ++i) {
            int bits=expected(s+i,p);
            if (bits<0) continue;
            CHECK(seen<f.r.size);
            if (p->fold) CHECK(f.r.data[2*seen]==i && f.r.data[2*seen+1]==bits);
            else CHECK(f.r.data[seen]==i);
            ++seen;
        }
        CHECK(seen==f.r.size);
        at=next;
    }
}

static uint32_t seed;
static uint32_t draw(void) {
    seed^=seed<<13;
    seed^=seed>>17;
    seed^=seed<<5;
    return seed;
}

static void exercise(Scanner scan) {
    seed=UINT32_C(0x693f2ab9);
    const char *words[]={"aB7","aaa","aba","aab","aaa","abba","sherl","abcdef"};
    const int sizes[]={1,16,62,63,64,128,248,252,CAP,CAP*2,WINDOW,WINDOW*2};
    for (int k=0; k<8; ++k) {
        Plan p={{0},(jint)strlen(words[k]),k>=4};
        memcpy(p.key,words[k],p.n);
        CHECK(valid(&p));
        for (size_t j=0; j<sizeof sizes/sizeof sizes[0]; ++j) {
            for (int d=-1; d<=1; ++d) {
                int off=(int)(draw()%31);
                int n=off+sizes[j]+d+p.n-1;
                uint8_t *s=malloc((size_t)n);
                CHECK(s);
                memset(s,'a',(size_t)n);
                verify(scan,&p,s,n,off);
                for (int i=0; i<n; ++i) s[i]=(i&1) ? 'b' : 'a';
                verify(scan,&p,s,n,off);
                for (int i=0; i<n; ++i) {
                    int c=p.key[i%p.n];
                    s[i]=(uint8_t)(p.fold && (draw()&1) ? c-32 : c);
                }
                verify(scan,&p,s,n,off);
                free(s);
            }
        }
        /* All offsets, case slots, exact-end matches and high-byte aliases.
         * Allocate only the required bytes so ASan catches tail overreads. */
        for (int lane=0; lane<256; ++lane) {
            int off=(lane*13)%64, n=off+1008+p.n-1;
            uint8_t *s=malloc((size_t)n);
            CHECK(s);
            memset(s,255,(size_t)n);
            for (int i=0; i<p.n; ++i) {
                s[off+lane+i]=(uint8_t)(p.key[i]-(p.fold && (lane&(1<<i)) ? 32 : 0));
                s[n-p.n+i]=(uint8_t)p.key[i];
            }
            verify(scan,&p,s,n,off);
            s[off+lane+lane%p.n]=255;
            verify(scan,&p,s,n,off);
            free(s);
        }
        /* Two failed third characters, then exact hits straddling vector
         * boundaries and the switch to full three-byte comparisons. */
        for (int j=0; j<64; ++j) {
            int n=1100+(int)(draw()%4000);
            uint8_t *s=malloc((size_t)n);
            CHECK(s);
            for (int i=0; i<n; ++i) {
                uint32_t x=draw();
                s[i]=(x&1) ? (uint8_t)p.key[(x>>1)%p.n] : (uint8_t)(x>>16);
            }
            memset(s,255,800);
            memcpy(s+15,p.key,2);
            memcpy(s+315,p.key,2);
            memcpy(s+630+j,p.key,p.n);
            verify(scan,&p,s,n,0);
            free(s);
        }
    }
}

/* Mock JNI to cover late copies and release order even when the JVM always
 * grants direct access. All other JNI operations must occur outside a loan. */
enum { N=33*WINDOW+5 };
static uint8_t units[N];
static jbyte key[6]={'a','b','a'};
static int held, loans, copy_at, writes, output_size=2*CAP;
static jint results[2*CAP];
#define INPUT ((jbyteArray)(void *)units)
#define KEY ((jbyteArray)(void *)key)
#define OUTPUT ((jintArray)(void *)results)

static jsize JNICALL length(JNIEnv *e,jarray a) {
    (void)e;
    CHECK(!held);
    if (a==INPUT) return N;
    if (a==KEY) return 3;
    CHECK(a==OUTPUT);
    return output_size;
}
static jsize JNICALL text_length(JNIEnv *e,jstring s) {
    (void)e; (void)s;
    CHECK(!held);
    return N;
}
static void JNICALL chars(JNIEnv *e,jstring s,jsize at,jsize n,jchar *p) {
    (void)e; (void)s;
    CHECK(!held && at>=0 && n>0 && n<=2048 && at<=N-n);
    for (int i=0; i<n; ++i) p[i]=(jchar)(at+i);
}
static void JNICALL set_bytes(JNIEnv *e,jbyteArray a,jsize at,jsize n,const jbyte *p) {
    (void)e;
    CHECK(!held && a==INPUT && at>=0 && n>0 && n<=2048 && at<=N-n);
    memcpy(units+at,p,(size_t)n);
}
static void JNICALL get_bytes(JNIEnv *e,jbyteArray a,jsize at,jsize n,jbyte *p) {
    (void)e;
    CHECK(!held && a==KEY && at==0 && n==3);
    memcpy(p,key,3);
}
static void *JNICALL pin(JNIEnv *e,jarray a,jboolean *copied) {
    (void)e;
    CHECK(!held && a==INPUT);
    held=1;
    *copied=++loans==copy_at;
    return units;
}
static void JNICALL unpin(JNIEnv *e,jarray a,void *p,jint mode) {
    (void)e;
    CHECK(held && a==INPUT && p==units && mode==JNI_ABORT);
    held=0;
}
static jboolean JNICALL pending(JNIEnv *e) {
    (void)e;
    CHECK(!held);
    return JNI_FALSE;
}
static void JNICALL publish(JNIEnv *e,jintArray a,jsize at,jsize n,const jint *p) {
    (void)e;
    CHECK(!held && a==OUTPUT && at==0 && n>0 && n<=output_size);
    memcpy(results,p,(size_t)n*sizeof *p);
    ++writes;
}

static void check_jni(void) {
    static const struct JNINativeInterface_ table={
        .GetArrayLength=length,.GetStringLength=text_length,.GetStringRegion=chars,
        .SetByteArrayRegion=set_bytes,.GetByteArrayRegion=get_bytes,.ExceptionCheck=pending,
        .GetPrimitiveArrayCritical=pin,.ReleasePrimitiveArrayCritical=unpin,.SetIntArrayRegion=publish
    };
    JNIEnv env=&table;
    Java_no_rmz_rmatch_jni_prepared_Kernel_packV1(&env,NULL,(jstring)(void *)units,INPUT);
    for (int i=0; i<N; ++i) {
        int unit=(jchar)i;
        CHECK(units[i]==(unit<128 ? unit : 255));
    }
    memset(units,255,N);
    memcpy(units+WINDOW-1,"AbA",3);
    memcpy(units+32*WINDOW-1,"aBA",3);
    memcpy(units+N-3,"aba",3);
#define NEXT(start) Java_no_rmz_rmatch_jni_prepared_Kernel_nextV1(&env,NULL,INPUT,KEY,JNI_TRUE,start,OUTPUT)
    CHECK(NEXT(-1)==-2 && NEXT(N-2)==-2);
    key[0]='A';
    CHECK(NEXT(0)==-2);
    key[0]='a';
    output_size--;
    CHECK(NEXT(0)==-2 && !loans);
    output_size++;
    for (int fault=1; fault<=32; ++fault) {
        loans=0;
        copy_at=fault;
        CHECK(NEXT(0)==-1);
        CHECK(!held && !writes && loans==fault);
    }
    copy_at=loans=0;
    CHECK(NEXT(0)==(((jlong)32*WINDOW<<32)|2));
    CHECK(!held && loans==32 && writes==1);
    CHECK(results[0]==WINDOW-1 && results[1]==5 && results[2]==32*WINDOW-1 && results[3]==6);
    copy_at=34;
    CHECK(NEXT(32*WINDOW)==-1 && !held && loans==34 && writes==1);
    CHECK(NEXT(32*WINDOW)==(((jlong)(N-2)<<32)|1));
    CHECK(!held && writes==2 && results[0]==N-3 && !results[1]);
#undef NEXT
#define EXACT(start) Java_no_rmz_rmatch_jni_prepared_Kernel_nextV1(&env,NULL,INPUT,KEY,JNI_FALSE,start,OUTPUT)
    output_size=CAP-1;
    CHECK(EXACT(0)==-2);
    output_size=CAP;
    memset(units,'a',N);
    memcpy(key,"aaa",3);
    CHECK(EXACT(1)==(((jlong)(CAP+1)<<32)|CAP));
    for (int i=0; i<CAP; ++i) CHECK(results[i]==i+1);
    CHECK(EXACT(N-3)==(((jlong)(N-2)<<32)|1) && results[0]==N-3);
    CHECK(!held && writes==4);
#undef EXACT
}

int main(void) {
    CHECK(!valid(&(Plan){{'a','b','c','d'},4,0}));
    CHECK(!valid(&(Plan){{'a','b','_'},3,0}));
    CHECK(!valid(&(Plan){{'a','b','9'},3,1}));
    CHECK(!valid(&(Plan){{'a','b',-1},3,1}));
    CHECK(!valid(&(Plan){{'a','b','c'},7,1}));
    exercise(scalar);
    if (choose()!=scalar) exercise(choose());
    check_jni();
    CHECK(continuations>0);
    printf("PASS prepared SIMD=%d cases=%d batches=%d continuations=%d\n",
           choose()!=scalar,cases,batches,continuations);
    return 0;
}
