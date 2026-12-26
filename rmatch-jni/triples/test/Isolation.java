import no.rmz.rmatch.*;
import no.rmz.rmatch.jni.NativeMatchers;
public class Isolation {
  static void run(Matcher m, String pattern, String text, int expected) throws Exception {
    int[] n = {0};
    try (m) {
      m.add(pattern,(b,s,e)->n[0]++);
      m.match(RMatch.stringBuffer(text));
    }
    if(n[0]!=expected) throw new AssertionError(n[0]);
  }
  public static void main(String[] args) throws Exception {
    String dense="\u20ac"+"the!".repeat(20000);
    run(RMatch.newMatcher(1),"the",dense,20000);
    run(NativeMatchers.newSingleMatcher(),"the",dense.substring(1),20000);
    run(NativeMatchers.newSingleMatcher(),"t.e",dense,20000);
    if(NativeMatchers.nativeScans()!=0)throw new AssertionError();
    boolean missing = false;
    Matcher selected = args[0].equals("ordinary")
        ? RMatch.newSingleMatcher() : NativeMatchers.newSingleMatcher();
    try { run(selected,"the",dense,20000); }
    catch(UnsatisfiedLinkError e) { missing=true; }
    if (!args[0].equals("missing") && missing)throw new AssertionError();
    if (args[0].equals("missing") && !missing)throw new AssertionError();
    if (NativeMatchers.nativeScans()!=(args[0].equals("jni")?1:0)) throw new AssertionError();
    if (args[0].equals("jni")) {
      try (Matcher m=NativeMatchers.newSingleMatcher()) {
        int[] n={0};
        m.add("the",(b,s,e)->{
          if (n[0]++!=0) return;
          Thread t = new Thread(m::close);
          t.start();
          try { t.join(2000); } catch (InterruptedException x) { throw new AssertionError(x); }
          if (t.isAlive()) throw new AssertionError("close blocked");
        });
        m.match(RMatch.stringBuffer(dense));
        try { m.match(RMatch.stringBuffer(dense)); throw new AssertionError("closed"); }
        catch (IllegalStateException expected) {}
      }
    }
    System.out.println("PASS normal factory, compact and regex fallback, missing or explicitly loaded library");
  }
}
