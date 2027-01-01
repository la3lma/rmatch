#!/bin/sh
set -eu
cd "$(dirname "$0")"
: "${JAVA_HOME:?Set JAVA_HOME to a JDK 21 or newer}" "${RMATCH_JAR:?Set RMATCH_JAR to the absolute path to the core JAR}"
classes=$(mktemp -d "$PWD/build/tests.XXXXXXXX")
trap 'rm -r -- "$classes"' EXIT
cp="build/record-compiler.jar:$RMATCH_JAR"
"$JAVA_HOME/bin/javac" --release 21 -encoding UTF-8 -proc:none -Xlint:all -Werror \
  -cp "$cp" -d "$classes" test/*.java
for test in OuterAssertionsTest FileTest; do
  "$JAVA_HOME/bin/java" -ea -cp "$classes:$cp" "$test"
done
printf '%s\n' '(?<=ERROR )503' '503(?!Z)' > "$classes/rules"
printf '%s\n' 'ERROR 503' '503(?:$|[^Z])' > "$classes/expected"
"$JAVA_HOME/bin/java" -cp "$cp" OuterAssertions "$classes/rules" "$classes/compiled"
cmp "$classes/expected" "$classes/compiled"
if "$JAVA_HOME/bin/java" -cp "$cp" OuterAssertions "$classes/rules" "$classes/compiled"; then
  echo 'Unexpected overwrite' >&2
  exit 1
fi
cmp "$classes/expected" "$classes/compiled"
