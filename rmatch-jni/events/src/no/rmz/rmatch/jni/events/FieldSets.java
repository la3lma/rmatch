package no.rmz.rmatch.jni.events;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.RegexpParserException;

/** Experimental one-run field filter. No native state survives a call. */
public final class FieldSets {
  private static final AtomicLong SCANS = new AtomicLong();
  private static final int MAX = 16;
  private static final int STRIDE = 33;
  private static final int CAPACITY = 1024;

  private FieldSets() {}

  private static final AtomicLong COPIES = new AtomicLong();
  public static long copyCount() { return COPIES.get(); }
  public static long nativeScans() { return SCANS.get(); }

  /** Opt into JNI for this matcher only. Unsupported searches use the ordinary matcher. */
  public static Matcher newSingleMatcher() {
    Matcher ordinary = RMatch.newSingleMatcher();
    return "fastpath".equalsIgnoreCase(System.getProperty("rmatch.engine", "fastpath"))
        ? new Single(ordinary) : ordinary;
  }

  // Accept an exact literal on each side of one character class. A run ends at
  // a disjoint delimiter, so one anchor identifies at most one complete result.
  private static String literal(String source) {
    if (source.isEmpty() || source.length() > 64) return null;
    StringBuilder out = new StringBuilder();
    for (int i=0; i<source.length(); i++) {
      char c=source.charAt(i);
      if (c=='\\' && i+1<source.length() && source.charAt(i+1)=='.') { c='.'; ++i; }
      else if (!(c>='A' && c<='Z' || c>='a' && c<='z' || c>='0' && c<='9'
              || " _-:/".indexOf(c)>=0)) return null;
      out.append(c);
    }
    return out.length()<=32 ? out.toString() : null;
  }

  private record Field(String left, String right, char min, char max, boolean plus,
                       boolean separator, boolean reverse) {
    String anchor() { return reverse ? right : left; }
    boolean accept(char c) { return c>=min && c<=max; }

    private static int next(String text, int i, int lo, int hi) {
      int limit=text.length();
      while (i < limit) {
        int c=text.charAt(i);
        if (c < lo || c > hi) break;
        ++i;
      }
      return i;
    }
    private static int previous(String text, int i, int lo, int hi) {
      while (i > 0) {
        int c=text.charAt(i-1);
        if (c < lo || c > hi) break;
        --i;
      }
      return i;
    }
    void emit(String text, Buffer input, int at, Action action) {
      int first = at, stop;
      if (!reverse) {
        if (!text.startsWith(left, first)) return;
        int start = first + left.length();
        if (start == text.length() || !accept(text.charAt(start))) return;
        stop = start + 1;
        if (plus) stop=next(text,stop,min,max);
        if (separator) {
          if (stop == text.length()) return;
          char c = text.charAt(stop);
          if (c != ' ' && c != '\r') return;
          ++stop;
        } else {
          if (!text.startsWith(right,stop)) return;
          stop += right.length();
        }
      } else {
        if (!text.startsWith(right,at) || at==0 || !accept(text.charAt(at-1))) return;
        int run = at - 1;
        if (plus) run=previous(text,run,min,max);
        first = run - left.length();
        if (first < 0 || !text.startsWith(left,first)) return;
        stop = at + right.length();
      }
      action.performMatch(input,first,stop);
    }
  }

  private static Field parse(String s) {
    if (s==null || s.length()>134) return null;
    int p = s.indexOf('[');
    if (p<=0 || p+5>=s.length()) return null;
    if (!s.startsWith("[0-9]",p) && !s.startsWith("[A-Z]",p) && !s.startsWith("[a-z]",p)) return null;
    char min=s.charAt(p+1), max=s.charAt(p+3);
    boolean plus=s.charAt(p+5)=='+';
    String left=literal(s.substring(0,p));
    String rest=s.substring(p+5+(plus?1:0));
    boolean sep=rest.equals("[ \\r]");
    String right=sep?" ":literal(rest);
    if (left==null || right==null) return null;
    boolean reverse=left.length()<4;
    if (reverse && right.length()<4) return null;
    Field f=new Field(left,right,min,max,plus,sep,reverse);
    if (plus && (f.accept(right.charAt(0)) || reverse && f.accept(left.charAt(left.length()-1)))) return null;
    return f;
  }

  public static boolean supports(List<String> patterns) {
    int n = patterns.size();
    if (n < 4 || n > MAX) return false;
    for (int i = 0; i < n; ++i) {
      String s = patterns.get(i);
      if (parse(s) == null) return false;
      for (int j = 0; j < i; ++j) if (s.equals(patterns.get(j))) return false;
    }
    return true;
  }

  private static final class Single implements Matcher {
    private static final Class<?> STOCK = RMatch.stringBuffer("").getClass();
    private final Matcher ordinary;
    private final char[] plan = new char[MAX * STRIDE];
    private final Action[] actions = new Action[MAX];
    private final String[] keys = new String[MAX];
    private final Field[] fields = new Field[MAX];
    private int count;
    private boolean frozen;
    private volatile boolean closed;
    private boolean rejected;
    private static final int WINDOW = 32768;
    private volatile int[] scratch;
    private volatile byte[] units;

    Single(Matcher ordinary) { this.ordinary = ordinary; }

    @Override public synchronized void add(String s, Action a) throws RegexpParserException {
      if (closed || frozen) throw new IllegalStateException("Matcher is closed or frozen");
      boolean ok = false;
      try {
        ordinary.add(s, a);
        ok = true;
      } finally {
        if (!ok) rejected = true;
      }
      if (rejected) return;
      Field field=parse(s);
      if (count == MAX || a == null || field==null || Arrays.asList(keys).contains(s)) {
        rejected = true;
        return;
      }
      keys[count] = s;
      actions[count] = a;
      fields[count]=field;
      s=field.anchor();
      plan[count * STRIDE] = (char)s.length();
      s.getChars(0, s.length(), plan, count * STRIDE + 1);
      count++;
    }

    // Deliberately project exactly one low byte per UTF-16 unit. Never decode this
    // as a charset. Every candidate must still pass the full String comparison.
    @SuppressWarnings("deprecation")
    @Override public synchronized void match(Buffer input) {
      if (closed) throw new IllegalStateException("Matcher is closed");
      frozen = true;
      if (rejected || count < 4 || input == null || input.getClass() != STOCK
          || !input.hasCharAt(16_383)) {
        ordinary.match(input);
        return;
      }
      int lo = 16_384;
      for (int hi = Integer.MAX_VALUE; lo < hi;) {
        int mid = lo + ((hi - lo) >>> 1);
        if (input.hasCharAt(mid)) lo = mid + 1;
        else hi = mid;
      }
      String text = input.getString(0, lo);
      int[] batch = scratch;
      if (batch == null) batch = new int[2 * CAPACITY];
      scratch = null;
      byte[] chars = units;
      units = null;
      if (chars == null) chars = new byte[WINDOW + STRIDE - 2];
      try {
        int limit = text.length() - 3;
        for (int offset = 0; offset < limit;) {
          int stop = Math.min(WINDOW, limit - offset);
          int copied = Math.min(text.length() - offset, chars.length);
          text.getBytes(offset, offset + copied, chars, 0);
          for (int from = 0; from < stop;) {
            long result = LiteralSets.SetsKernel.scanBytes(chars, copied, stop, plan, count, from, batch);
            if (offset == 0 && from == 0) SCANS.incrementAndGet();
            if (result < 0) COPIES.incrementAndGet();
            int next = (int)((result & Long.MAX_VALUE) >>> 32), size = (int)result;
            if (next <= from || next > stop || size < 0 || size > CAPACITY) {
              throw new IllegalStateException("Invalid native result");
            }
            for (int j = 0; j < size * 2; j += 64)
              report(input, text, offset, batch, j, Math.min(size * 2, j + 64));
            from = next;
          }
          offset += stop;
        }
      } finally {
        scratch = batch;
        units = chars;
        if (closed) {
          scratch = null;
          units = null;
        }
      }
    }

    // Only projected endpoints have been checked. Middle positions and high
    // bytes may differ. Always check the full original string.
    // Isolate the frequent verification and delivery loop from window management.
    private void report(Buffer input, String text, int offset, int[] batch, int j, int end) {
      for (; j < end; j += 2) {
        int start = offset + batch[j], rule = batch[j + 1];
        fields[rule].emit(text, input, start, actions[rule]);
      }
    }

    @Override public void close() {
      if (!closed) {
        closed = true;
        scratch = null;
        units = null;
        ordinary.close();
      }
    }
  }
}
