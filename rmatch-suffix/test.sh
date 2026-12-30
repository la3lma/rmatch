#!/bin/sh
set -eu
cd "$(dirname "$0")"
: "${JAVA_HOME:?Point JAVA_HOME to a JDK 21 or newer}" "${RMATCH_JAR:?Supply the absolute path to the core JAR}"
path="$RMATCH_JAR:build/rmatch-suffix.jar"
mkdir -p build/test
"$JAVA_HOME/bin/javac" --release 21 -encoding UTF-8 -proc:none -Xlint:all -Werror \
  --module-path "$path" --add-modules no.rmz.rmatch.suffix -d build/test test/SuffixTest.java
"$JAVA_HOME/bin/java" -ea --module-path "$path" --add-modules no.rmz.rmatch.suffix \
  -cp build/test SuffixTest
