#!/bin/sh
set -eu
cd "$(dirname "$0")"
: "${JAVA_HOME:?Set JAVA_HOME to JDK 21 or newer}"
mkdir -p build/classes build/include
if [ "${PRECOMPILED:-0}" != 1 ]; then
  : "${RMATCH_JAR:?Set RMATCH_JAR to the absolute path of the ordinary rmatch jar}"
  "$JAVA_HOME/bin/javac" -proc:none --release 21 -Xlint:all -Werror \
    --module-path "$RMATCH_JAR" -h build/include -d build/classes \
    src/module-info.java src/no/rmz/rmatch/jni/prepared/*.java
  "$JAVA_HOME/bin/jar" --create --date=2026-12-27T00:00:00Z \
    --file build/rmatch-jni-prepared.jar -C build/classes .
fi
inc="${JNI_INCLUDE:-$JAVA_HOME/include}"
case "$(uname -s)" in
  Darwin) system=darwin; suffix=dylib; kind=-dynamiclib ;;
  Linux) system=linux; suffix=so; kind=-shared ;;
  *) echo "Unsupported platform" >&2; exit 1 ;;
esac
"${CC:-cc}" -O3 -Wall -Wextra -Werror -std=c11 -fPIC -fvisibility=hidden "$kind" \
  -Ibuild/include -I"$inc" -I"$inc/$system" native/prepared.c -o "build/librmatch_prepared.$suffix"
