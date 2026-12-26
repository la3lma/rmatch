import no.rmz.rmatch.*;
import no.rmz.rmatch.jni.wide.WideMatchers;
public class Isolation {
  static void run(Matcher m, String word, String text, int expected) throws Exception {
    int[] n = {0};
    try (m) {
      m.add(word,(b,s,e)->n[0]++);
      m.match(RMatch.stringBuffer(text));
    }
    if(n[0]!=expected) throw new AssertionError(n[0]);
  }
  public static void main(String[] args) throws Exception {
    String dense="甲乙丙丁!".repeat(4000);
    run(RMatch.newMatcher(1),"甲乙丙丁",dense,4000);
    run(WideMatchers.newSingleMatcher(),"甲乙丙丁","!".repeat(20000),0);
    run(WideMatchers.newSingleMatcher(),"甲.丙丁",dense,4000);
    if(WideMatchers.nativeScans()!=0)throw new AssertionError();
    boolean missing = false;
    Matcher selected = args[0].equals("ordinary")
        ? RMatch.newSingleMatcher() : WideMatchers.newSingleMatcher();
    try { run(selected,"甲乙丙丁",dense,4000); }
    catch(UnsatisfiedLinkError e) { missing=true; }
    if (args[0].equals("missing") != missing)throw new AssertionError();
    if (WideMatchers.nativeScans()!=(args[0].equals("jni")?1:0)) throw new AssertionError();
    System.out.println("PASS normal factory, compact and regex fallback, missing or explicitly loaded library");
  }
}
