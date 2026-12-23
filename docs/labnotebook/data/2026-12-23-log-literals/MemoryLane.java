import java.lang.management.ManagementFactory;
import java.lang.ref.Reference;
import java.nio.file.*;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
public final class MemoryLane {
    private static final com.sun.management.ThreadMXBean bean =
        (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
    static long bytes() {return bean.getCurrentThreadAllocatedBytes();}
    static int hits;
    static void scan(Matcher m, String text, int n) throws Exception {
        hits=0;
        m.match(RMatch.stringBuffer(text));
        if(hits!=n)throw new AssertionError(hits+" expected "+n);
    }
    public static void main(String[] args) throws Exception {
        if(!bean.isThreadAllocatedMemorySupported())throw new IllegalStateException();
        bean.setThreadAllocatedMemoryEnabled(true);
        Path root=Path.of("workdata",args[0]);
        String text=Files.readString(root.resolve("corpus.bin"));
        String[] rules=Files.readAllLines(root.resolve("patterns.tsv")).stream()
            .map(s -> s.substring(s.indexOf('\t')+1)).toArray(String[]::new);
        int n=Integer.parseInt(args[1]);
        System.out.println("case,setup_allocated_B,first_allocated_B,mean_scan_allocated_B,hits");
        for(int rep=0;rep<4;rep++){
            long start=bytes();
            try(Matcher m=RMatch.newSingleMatcher()){
                for(String s:rules)m.add(s,(buf,a,b)->hits++);
                long setup=bytes();
                scan(m,text,n);
                long first=bytes();
                for(int i=0;i<24;i++)scan(m,text,n);
                long from=bytes();
                for(int i=0;i<100;i++)scan(m,text,n);
                long used=bytes()-from;
                Reference.reachabilityFence(m);
                if(rep==3)System.out.println(args[0]+","+(setup-start)+","+(first-setup)+","+(used/100.0)+","+hits);
            }
        }
    }
}
