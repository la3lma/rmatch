#!/bin/sh
set -eu
cd "$(dirname "$0")"
mkdir -p build/include build/classes
if [ "${PRECOMPILED:-0}" != 1 ]; then
  : "${JAVA_HOME:=${JAVA21:?Set JAVA_HOME to a JDK 21 or newer}}"
  : "${RMATCH_JAR:?Supply the ordinary rmatch jar}"
  "$JAVA_HOME/bin/javac" -proc:none --release 21 -Xlint:all -Werror \
    --module-path "$RMATCH_JAR" -h build/include -d build/classes \
    src/module-info.java src/no/rmz/rmatch/jni/structures/*.java src/no/rmz/rmatch/jni/filters/*.java
  "$JAVA_HOME/bin/jar" --create --date=2026-12-25T00:00:00Z --file build/rmatch-jni-filters.jar -C build/classes .
fi
inc="${JNI_INCLUDE:-$JAVA_HOME/include}"
case "$(uname -s)" in
  Darwin) system=darwin; suffix=dylib; kind=-dynamiclib ;;
  Linux) system=linux; suffix=so; kind=-shared ;;
  *) echo "Unsupported platform" >&2; exit 1 ;;
esac
"${CC:-cc}" -O3 -Wall -Wextra -Werror -std=c11 -fPIC -fvisibility=hidden "$kind" \
  -Ibuild/include -I"$inc" -I"$inc/$system" native/structures.c -o "build/librmatch_structures.$suffix"
"${CC:-cc}" -O3 -Wall -Wextra -Werror -std=c11 -fPIC -fvisibility=hidden "$kind" \
  -Ibuild/include -I"$inc" -I"$inc/$system" native/filters.c -o "build/librmatch_filters.$suffix"
"${CC:-cc}" -O3 -Wall -Wextra -Werror -std=c11 -fPIC -fvisibility=hidden "$kind" \
  -Ibuild/include -I"$inc" -I"$inc/$system" native/keywords.c -o "build/librmatch_keywords.$suffix"
"${CC:-cc}" -O3 -Wall -Wextra -Werror -std=c11 -fPIC -fvisibility=hidden "$kind" \
  -Ibuild/include -I"$inc" -I"$inc/$system" native/prepared.c -o "build/librmatch_prepared_gaps.$suffix"
