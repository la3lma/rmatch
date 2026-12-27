/* Shared by the UTF-16 and explicitly prepared ASCII gap scanners. */
#define WINDOW no_rmz_rmatch_jni_filters_Kernel_WINDOW
#define CAP no_rmz_rmatch_jni_filters_Kernel_CAPACITY
#define GAP no_rmz_rmatch_jni_filters_Kernel_GAP
#define MAX_WORD 32
_Static_assert(sizeof(jchar)==2 && sizeof(jlong)==8 && sizeof(jint)==4,"JNI widths");

typedef struct { GapUnit p[MAX_WORD], q[MAX_WORD]; jint n,m,total; } Plan;
typedef struct { jint data[2*CAP]; jint size; } Results;
typedef jint (*Scanner)(const GapUnit *, jint, jint, const Plan *, Results *);

static inline void append(Results *r, jint start, jint value) {
    r->data[2*r->size]=start;
    r->data[2*r->size+1]=value;
    ++r->size;
}

static inline int whitespace(jchar c) {
    return c==32 || (c>=9 && c<=13);
}

/* limit = total - n - m, allowing one mandatory whitespace unit. */
static inline void check_rest(const GapUnit *s,jint i,const Plan *p,Results *r) {
    const jint first=i+p->n;
    if (s[first-1]!=p->p[p->n-1] || !whitespace(s[first])) return;
    if (memcmp(s+i,p->p,sizeof(GapUnit)*(size_t)p->n)!=0) return;
    jint j=first+1;
    while (j<p->total && whitespace(s[j])) {
        if (j-first==GAP) {
            append(r,i,0);  /* Java will complete this candidate after release. */
            return;
        }
        ++j;
    }
    if (j<=p->total-p->m && !memcmp(s+j,p->q,sizeof(GapUnit)*(size_t)p->m)) append(r,i,j+p->m);
}

static jint tail(const GapUnit *s,jint at,jint end,const Plan *p,Results *r) {
    while (at<end && r->size<CAP) {
        if (s[at]==p->p[0]) check_rest(s,at,p,r);
        ++at;
    }
    return at;
}
