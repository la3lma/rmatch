import static java.nio.charset.StandardCharsets.US_ASCII;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import no.rmz.rmatch.AsciiRuleSet;
import no.rmz.rmatch.RegexpParserException;

/** Check the offline file format, rule identity and failure behavior without a test framework. */
public final class FileTest {
  private static void check(boolean ok, String message) {
    if (!ok) throw new AssertionError(message);
  }

  private static void reject(Path input, Path output, String text, Class<? extends Exception> type)
      throws Exception {
    Files.writeString(input, text);
    try {
      OuterAssertions.compile(input, output);
      throw new AssertionError("Accepted invalid rules");
    } catch (RegexpParserException ex) {
      check(type == RegexpParserException.class, "Unexpected parser failure " + ex);
      check(ex.getMessage().contains("Rule 1:"), "Wrong rule ID in " + ex);
    } catch (IllegalArgumentException ex) {
      check(type == IllegalArgumentException.class, "Unexpected compiler failure " + ex);
    }
    check(Files.notExists(output), "Published incomplete rules");
  }

  public static void main(String[] args) throws Exception {
    Path dir = Files.createTempDirectory("record-compiler-test-");
    Path input = dir.resolve("source.txt");
    Path output = dir.resolve("rules.txt");
    try {
      Files.writeString(input, "");
      OuterAssertions.compile(input, output);
      check(Files.size(output) == 0, "Empty file acquired a rule");
      Files.delete(output);

      reject(input, output, "A\rB(?=C)\n", IllegalArgumentException.class);
      reject(input, output, "A\r", IllegalArgumentException.class);
      reject(input, output, "A\n\u00e9\n", IllegalArgumentException.class);
      reject(input, output, "A\nX(?=B+)\n", IllegalArgumentException.class);
      reject(input, output, "A\na*\n", RegexpParserException.class);
      reject(input, output, "A\n[\n", RegexpParserException.class);
      reject(input, output, "A\n\nB", RegexpParserException.class);

      // Three distinct rule IDs lower to the same expression. Preserve spaces and class members.
      Files.writeString(input, "(?<=A)B\r\nAB\nA(?=B)\r\n ERROR \n[[:digit:](?=)]", US_ASCII);
      OuterAssertions.compile(input, output);
      String expected = "AB\nAB\nAB\n ERROR \n[[:digit:](?=)]\n";
      check(Files.readString(output, US_ASCII).equals(expected), "Unexpected emitted bytes");
      try (var rules = AsciiRuleSet.compile(Files.readAllLines(output, US_ASCII))) {
        var ids = rules.matchingRules("AB").stream().boxed().toList();
        check(ids.equals(List.of(0, 1, 2)), "Changed IDs " + ids);
      }

      Files.writeString(input, "new\n", US_ASCII);
      try {
        OuterAssertions.compile(input, output);
        throw new AssertionError("Reused an existing output path");
      } catch (IOException expectedFailure) {
        check(Files.readString(output, US_ASCII).equals(expected), "Overwrote an existing file");
      }
    } finally {
      Files.deleteIfExists(output);
      Files.deleteIfExists(input);
      Files.delete(dir);
    }
  }
}
