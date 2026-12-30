# Shared suffix searches in pure Java

Use this experimental module when a single expression asks two competing questions at every position. How far can a series of wildcard gaps and required characters reach? If that fails, does a single character match here?

For example, `.*[^A-Z]|[A-Z]` on `AB!CD` produces five spans. The first three overlap because starts 0, 1 and 2 all reach the exclamation mark. The last two starts match just their own letters. The scanner works out that common end once and still reports every start.

The module is built separately from source on JDK 21 or newer. It uses rmatch’s `Action` and `Buffer` interfaces. The ordinary matcher stays unchanged. Leave this JAR off the module path unless you select this operation.

## Build and try it

From the repository root with `JAVA_HOME` set, run

```sh
./mvnw -pl rmatch -am package -DskipTests
export RMATCH_JAR="$(find "$PWD/rmatch/target" -maxdepth 1 -name 'rmatch-*.jar' ! -name '*-sources.jar' ! -name '*-javadoc.jar' ! -name '*-tests.jar')"
sh rmatch-suffix/build.sh
sh rmatch-suffix/test.sh
```

Save the following as `Example.java`.

```java
import no.rmz.rmatch.suffix.SuffixMatcher;

class Example {
  public static void main(String[] args) {
    var matcher = SuffixMatcher.compile(".*[^A-Z]|[A-Z]",
        (text, start, end) -> System.out.println(text.getString(start, end)));
    matcher.match("AB!CD");
  }
}
```

```sh
"$JAVA_HOME/bin/java" --module-path "$RMATCH_JAR:rmatch-suffix/build/rmatch-suffix.jar" \
  --add-modules no.rmz.rmatch.suffix Example.java
```

The five lines are `AB!`, `B!`, `!`, `C` and `D`. In a modular application, add `requires no.rmz.rmatch.suffix;`.

## Contract

* `SuffixMatcher.compile(expression, action)` accepts two alternatives in either order. One consists of one or more segments, each a dot-star followed by one atom. The other is one atom. Examples include `.*a.*b|x`, `[0-9]|.*:` and `.*[a-z].*[0-9]|_`.
* An atom is a literal ASCII letter, digit, space or one of `=:,_/`, or a bracket class using those literals, ascending ranges and optional leading negation. A negated class includes non-ASCII UTF-16 units. Dot covers every unit, including line feeds. Unsupported syntax throws `IllegalArgumentException`. Use the [ordinary API](../README.md) for other expressions, flags, pattern sets or streaming buffers.
* `match(text)` takes a complete Java string. Each callback receives a buffer over that string and a half-open UTF-16 range. Starts arrive in ascending order. Each gets its longest nonempty match exactly once, including when both arms tie. Exceptions propagate immediately and leave the matcher reusable.
* Reuse the immutable matcher. No close is needed. The action is shared across calls and must tolerate concurrency if the caller scans concurrently. Null arguments throw `NullPointerException`.

## Why one reverse pass works

Choose the last possible occurrence of the last required atom. Moving it later can only give earlier atoms more room. Repeat the argument from right to left, always searching strictly before the previous choice. If the first chosen position is `p`, all starts through `p` can reach the same final end. No later start can complete that branch. A single-unit alternative can tie a completed sequence but cannot beat it. If the sequence fails, the single-unit alternative applies everywhere.

The backward search examines each unit at most once, followed by one forward pass to deliver the results. For an input of length n, m required atoms and k callbacks, matching costs O(n + m + k) time and constant additional scan space, excluding the work done by the action. The matcher retains the compiled predicates and action only.
