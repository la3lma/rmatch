#!/bin/sh
set -eu
cd "$(dirname "$0")"
: "${JAVA_HOME:?Set JAVA_HOME to a JDK 21 or newer}" "${RMATCH_JAR:?Set RMATCH_JAR to the absolute path to the core JAR}"
mkdir -p build
classes=$(mktemp -d "$PWD/build/compiler.XXXXXXXX")
trap 'rm -r -- "$classes"' EXIT
"$JAVA_HOME/bin/javac" --release 21 -encoding UTF-8 -proc:none -Xlint:all -Werror \
  -cp "$RMATCH_JAR" -d "$classes" src/OuterAssertions.java
"$JAVA_HOME/bin/jar" --create --file build/record-compiler.jar --date=2027-01-01T00:00:00Z -C "$classes" .
