#!/bin/sh
set -eu
cd "$(dirname "$0")"
: "${JAVA_HOME:?Point JAVA_HOME to a JDK 21 or newer}" "${RMATCH_JAR:?Supply the absolute path to the core JAR}"
mkdir -p build
classes=$(mktemp -d "$PWD/build/classes.XXXXXXXX")
trap 'rm -r -- "$classes"' EXIT
"$JAVA_HOME/bin/javac" --release 21 -proc:none -Xlint:all -Werror --module-path "$RMATCH_JAR" \
  -d "$classes" src/module-info.java src/no/rmz/rmatch/suffix/*.java
"$JAVA_HOME/bin/jar" --create --file build/rmatch-suffix.jar --date=2026-12-30T00:00:00Z -C "$classes" .
