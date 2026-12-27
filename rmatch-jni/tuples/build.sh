#!/bin/sh
set -eu
cd "$(dirname "$0")"
mkdir -p build/include build/classes
if [ "${PRECOMPILED:-0}" != 1 ]; then
  : "${JAVA_HOME:=${JAVA21:?Set JAVA_HOME to a JDK 21 or newer}}"
  : "${RMATCH_JAR:?Supply the ordinary rmatch jar}"
  "$JAVA_HOME/bin/javac" -proc:none --release 21 -Xlint:all -Werror \
    --module-path "$RMATCH_JAR" -h build/include -d build/classes \
    src/module-info.java src/no/rmz/rmatch/jni/tuples/*.java
  "$JAVA_HOME/bin/jar" --create --date=2026-12-25T00:00:00Z --file build/rmatch-jni-tuples.jar -C build/classes .
fi
inc="${JNI_INCLUDE:-$JAVA_HOME/include}"
case "$(uname -s)" in
  Darwin) system=darwin; suffix=dylib; kind=-dynamiclib ;;
  Linux) system=linux; suffix=so; kind=-shared ;;
  *) echo "Unsupported platform" >&2; exit 1 ;;
esac
"${CC:-cc}" -O3 -Wall -Wextra -Werror -std=c11 -fPIC -fvisibility=hidden "$kind" \
  -Ibuild/include -I"$inc" -I"$inc/$system" native/events.c -o "build/librmatch_tuples.$suffix"
"${CC:-cc}" -O3 -Wall -Wextra -Werror -std=c11 -fPIC -fvisibility=hidden "$kind" \
  -Ibuild/include -I"$inc" -I"$inc/$system" native/fields.c -o "build/librmatch_byte_fields.$suffix"
# Keep reverse-anchor checks out of the existing decimal tuple kernel.
"${CC:-cc}" -O3 -Wall -Wextra -Werror -std=c11 -fPIC -fvisibility=hidden "$kind" \
  -Ibuild/include -I"$inc" -I"$inc/$system" -DRMATCH_MIXED_RUNS native/fields.c -o "build/librmatch_run_fields.$suffix"
"${CC:-cc}" -O3 -Wall -Wextra -Werror -std=c11 -fPIC -fvisibility=hidden "$kind" \
  -Ibuild/include -I"$inc" -I"$inc/$system" native/anchored.c -o "build/librmatch_anchored_fields.$suffix"
