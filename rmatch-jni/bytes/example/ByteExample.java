import java.nio.charset.StandardCharsets;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.jni.bytes.ByteLiteralSets;

/** Standalone example. The two occurrences of "abcd" overlap with "bcde". */
public final class ByteExample {
  public static void main(String[] args) throws Exception {
    byte[] packet = "ÿabcde!abcd".getBytes(StandardCharsets.ISO_8859_1);
    int[] count = {0};
    Action record = (buffer, start, end) -> {
      count[0]++;
      System.out.printf("%s [%d, %d)%n", buffer.getString(start, end), start, end);
    };
    try (Matcher matcher = ByteLiteralSets.newSingleMatcher()) {
      for (String key : new String[]{"abcd", "bcde", "WXYZ", "wxyz"})
        matcher.add(key, record);
      matcher.match(ByteLiteralSets.wrapLatin1(packet));
    }
    if (count[0] != 3) throw new AssertionError("Lost or repeated match");
    System.out.println("Native byte scans = " + ByteLiteralSets.nativeScans());
  }
}
