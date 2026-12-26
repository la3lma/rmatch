package no.rmz.rmatch.jni.tuples;
import java.util.concurrent.atomic.AtomicLong;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;

/** One numeric tuple among four to fifteen literal-anchored fields. */
public final class TupleFields {
  private TupleFields() {}
  private static final AtomicLong SCANS=new AtomicLong();
  public static long nativeScans() { return SCANS.get(); }
  static void scanned() { SCANS.incrementAndGet(); }

  public static long copyCount() { return FieldSets.copyCount(); }
  static final class SetsKernel {
    static { System.loadLibrary("rmatch_tuples"); }
    static native long scanBytes(byte[] text, int total, int stop, char[] plan, int count, int from, int[] results);
  }

  /** Opt into JNI for this matcher only. Unsupported searches use the ordinary matcher. */
  public static Matcher newSingleMatcher() {
    Matcher ordinary=RMatch.newSingleMatcher();
    return "fastpath".equalsIgnoreCase(System.getProperty("rmatch.engine","fastpath"))
        ? new FieldSets.Single(ordinary) : ordinary;
  }

  static Plan parse(String s) {
    if (s==null || s.length()<17 || s.length()>35) return null;
    int[] sizes=new int[4];
    int groups=0, length=0;
    char sep=0;
    for (int i=0; ; ) {
      if (groups==4 || i+8>s.length() || !s.startsWith("[0-9]{",i) || s.charAt(i+7)!='}') return null;
      int width=s.charAt(i+6)-'0';
      if (width<1 || width>4) return null;
      sizes[groups++]=width;
      length+=width;
      i+=8;
      if (i==s.length()) break;
      char c=s.charAt(i++);
      if (":/-".indexOf(c)<0 || (sep!=0 && sep!=c)) return null;
      sep=c;
      ++length;
    }
    return groups>=2?new Plan(sizes,groups,sep,length):null;
  }

  record Plan(int[] widths,int groups,char sep,int length) {
    void emit(String text,Buffer input,Action action) {
      int lead=widths[0], last=text.length()-length;
      for (int i=text.indexOf(sep,lead); i>=0 && i-lead<=last; i=text.indexOf(sep,i+1)) {
        if (groups>=3 && text.charAt(i+1+widths[1])!=sep) continue;
        int start=i-lead;
        if (matches(text,start)) action.performMatch(input,start,start+length);
      }
    }
    // Zero marks a mandatory ASCII digit. Ordinary anchors never contain NUL.
    void addTo(char[] table, int at) {
      table[at++]=(char)length;
      for (int k=0;k<groups;k++) {
        if (k!=0) table[at++]=sep;
        for (int j=0;j<widths[k];j++) table[at++]=0;
      }
    }
    void candidate(String text, Buffer input, Action action, int at) {
      if (matches(text,at)) action.performMatch(input,at,at+length);
    }
    private boolean matches(String text,int i) {
      for (int k=0;k<groups;++k) {
        if (k!=0 && text.charAt(i++)!=sep) return false;
        int stop=i+widths[k];
        while (i<stop) {
          char c=text.charAt(i++);
          if (c<'0'||c>'9') return false;
        }
      }
      return true;
    }
  }
}
