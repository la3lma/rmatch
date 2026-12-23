import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Locale;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;

/**
 * Java 21 standalone public-API comparison. Allocation deltas cover this thread only.
 * Inputs and timing arrays are built before registration and are outside all timed regions.
 */
public final class LogControl {
  private static final ThreadMXBean MX =
      ManagementFactory.getThreadMXBean() instanceof ThreadMXBean bean ? bean : null;
  private static final long THREAD = Thread.currentThread().threadId();
  private static final boolean ALLOC = MX != null && MX.isThreadAllocatedMemorySupported()
      && MX.isThreadAllocatedMemoryEnabled();
  private static final int N = 3 * 65_536;
  private static final String[] WORDS = {
      "Bxaa", "Cyaa", "Dzaa", "Ezaa", "Fzzq", "Gzzq", "Hzzq", "Izzq", "Jzzq", "Kzzq"};
  private static long bytes() {return ALLOC ? MX.getThreadAllocatedBytes(THREAD) : -1;}

  // Ten distinct initials, stride 3. Only the selected final aa pairs hash like aa.
  private static String[] terms(int pairs) {
    String[] terms=WORDS.clone();
    for (int i=pairs;i<4;i++) terms[i]=terms[i].charAt(0)+"zzq";
    return terms;
  }

  private static long median(long[] values,int start,int stop) {
    long[] sorted=Arrays.copyOfRange(values,start,stop);
    Arrays.sort(sorted);
    int k=sorted.length/2;
    return sorted.length%2==1 ? sorted[k] : (sorted[k-1]+sorted[k])/2;
  }

  private int hits;
  private Buffer expected;
  private int expectedStart;

  private void scan(Matcher matcher, String name, int pairs, String text, int scans,
                    boolean show, long setupBytes, long setupTime) {
    expected=RMatch.stringBuffer(text);
    // Only the explicit sentinel cases have one exact hit. The repeated text has no valid initials.
    expectedStart=text.indexOf("Kzzq");
    int wanted=expectedStart<0 ? 0 : 1;
    long[] ns=new long[scans];
    long[] alloc=new long[scans];
    long total=0;
    for(int i=0;i<scans;i++){
      hits=0;
      long a=bytes();
      long t=System.nanoTime();
      matcher.match(expected);
      ns[i]=System.nanoTime()-t;
      alloc[i]=ALLOC?bytes()-a:-1;
      if(hits!=wanted) throw new AssertionError(name+" count "+hits+" wanted "+wanted);
      total+=ns[i];
    }
    if (show) System.out.printf(Locale.ROOT,
        "%s,%d,%d,%d,%d,%.3f,%d,%.3f,%d,%.3f,%.3f,%d,%.3f%n",name,pairs,text.length(),scans,
        wanted,setupTime/1000.0,setupBytes,ns[0]/1000.0,alloc[0],median(ns,3,12)/1000.0,
        median(ns,scans-40,scans)/1000.0,median(alloc,scans-40,scans),total/1e6);
  }

  private void scenario(String name,int pairs,String input,int scans,boolean show,boolean shortFirst)
      throws Exception {
    String[] words=terms(pairs);
    long before=bytes(), t=System.nanoTime();
    try(Matcher matcher=RMatch.newSingleMatcher()){
      for(int i=0;i<words.length;i++){
        int id=i;
        matcher.add(words[id],(b,s,e)->{
          if(b!=expected || id!=9 || s!=expectedStart || e!=s+4)throw new AssertionError("unexpected hit");
          hits++;
        });
      }
      long setupTime=System.nanoTime()-t;
      long setupBytes=ALLOC ? bytes()-before : -1;
      if(shortFirst) {
        scan(matcher,"short",pairs,"a".repeat(2048),scans,show,setupBytes,setupTime);
        setupBytes=-1; setupTime=-1000;
      }
      scan(matcher,name,pairs,input,scans,show,setupBytes,setupTime);
    }
  }

  public static void main(String[] args)throws Exception {
    int scans=args.length>0?Integer.parseInt(args[0]):192;
    if(scans<48)throw new IllegalArgumentException("need at least 48 scans");
    String repeated="a".repeat(N);
    String late="~".repeat(N/2)+"a".repeat(N/2);
    String tail=late.substring(0,N-4)+"Kzzq";
    var c=new LogControl();
    // Prime class initialization and the allocation counter. No measurement uses this matcher.
    c.scenario("prime",3,tail,48,false,true);
    System.out.println("case,aa_entries,units,scans,hits_per_scan,register_us,register_bytes,first_us,first_bytes,median_4_12_us,median_last40_us,median_last40_bytes,total_scans_ms");
    for(int p=0;p<=4;p++)c.scenario("repeat",p,repeated,scans,true,false);
    for(int p=1;p<=3;p++)c.scenario("late",p,late,scans,true,false);
    c.scenario("late_hit",3,tail,scans,true,false);
    c.scenario("long_after_short",2,repeated,scans,true,true);
  }
}
