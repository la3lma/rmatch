# Search whole lines for repeated tokens

Use this experimental pure Java module when you need **every line containing at least N occurrences of the same token**. For example, `(?m)^.*(100.*){2}$` selects a line containing two or more non-overlapping copies of `100`. It reports the whole line once, even when the line contains more copies.

This is a separate source build for JDK 21 or newer. Only callers that select `LineMatcher` need this JAR. There is no JNI, automatic selection or fallback. Use the [ordinary matcher](../README.md) for more general expressions, multiple rules or streaming input.

## Try it

From the repository root, with `JAVA_HOME` set, run

```sh
./mvnw -pl rmatch -am package -DskipTests
export RMATCH_JAR="$(find "$PWD/rmatch/target" -maxdepth 1 -name 'rmatch-*.jar' ! -name '*-sources.jar' ! -name '*-javadoc.jar' ! -name '*-tests.jar')"
sh rmatch-lines/build.sh
sh rmatch-lines/test.sh
```

Save this as `Example.java`.

```java
import no.rmz.rmatch.lines.LineMatcher;

class Example {
  public static void main(String[] args) {
    var matcher = LineMatcher.compile("(?m)^.*(100.*){2}$",
        (input, start, end) -> System.out.println(input.getString(start, end)));
    matcher.match("100 only\n100 and 100\n100\n100");
  }
}
```

```sh
"$JAVA_HOME/bin/java" --module-path "$RMATCH_JAR:rmatch-lines/build/rmatch-lines.jar" \
  --add-modules no.rmz.rmatch.lines Example.java
```

The only output is `100 and 100`. The last two occurrences are on different lines. In a modular application, add `requires no.rmz.rmatch.lines;`.

## Accepted expressions

| Example | Selects lines containing |
| --- | --- |
| `(?m)^.*1.*1.*$` | At least two copies of the digit 1 |
| `(?m)^.*(aba.*){2}$` | Two complete copies of aba. The line abaaba qualifies and ababa does not. |
| `(?m)^.*[éá].*[éá].*$` | Two occurrences of either character in any combination |

* Start with `(?m)^.*` and end with `$`. Supply identical tokens each followed by `.*`, either written out or in one group with an exact count from 1 to 1,000. The gaps can consume additional occurrences.
* A token is a nonempty word of letters or digits, or a class containing two distinct letters or digits. These must be single UTF-16 units as recognized by `Character.isLetterOrDigit(char)`. Comparisons are exact and case-sensitive. Unsupported expressions throw `IllegalArgumentException`.
* **Only LF separates lines.** In this line dialect dot excludes LF. Ordinary rmatch dot includes LF, so an ordinary equivalent must exclude an actual LF inside each gap. For example, the ordinary Java string `"^[^\n]*1[^\n]*1[^\n]*$"` represents the first example.
* `match(String)` accepts a complete string. Each callback receives a buffer over the input and a half-open UTF-16 range in ascending line order. The LF is excluded. A preceding CR remains part of the line. A final line without LF is eligible. There is no empty match.
* Compile once and reuse. There is no close operation. The action is shared and must tolerate concurrent calls if you share the matcher across threads. Exceptions abort the current scan and leave the matcher reusable. Null arguments throw `NullPointerException`.

## Why the search works

Both anchors and the LF exclusion limit each possible match to one whole line. Taking the earliest complete token leaves the most space for every later token. In a two-character class, counting occurrences of each distinct character separately gives the same total because each unit can contribute only once. Every line is considered independently. The search uses bounded string operations and no array of line offsets. It leaves the ordinary matcher's overlapping-start behavior unchanged.
