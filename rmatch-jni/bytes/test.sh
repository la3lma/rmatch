#!/bin/sh
set -eu
cd "$(dirname "$0")"
mods="$RMATCH_JAR:build/rmatch-jni-bytes.jar"
mod=no.rmz.rmatch.jni.bytes
if [ "${PRECOMPILED:-0}" != 1 ]; then
 mkdir -p build/tests adapter
 "$JAVA_HOME/bin/javac" --release 21 -Xlint:all -Werror --module-path "$mods" --add-modules "$mod" -d build/tests test/*.java
 "$JAVA_HOME/bin/javac" --release 21 --module-path "$mods" --add-modules "$mod" -d adapter example/*.java
fi
set --
if [ -n "${FIXTURES:-}" ]; then set -- "$FIXTURES"; fi
for mode in ordinary native regions; do
  lib=build
  native=true
  regions=false
  case "$mode" in
    ordinary) lib=empty-library-path; native=false ;;
    regions) regions=true ;;
  esac
  for test in ByteOracle; do
    "$JAVA_HOME/bin/java" -Xcheck:jni -Xmx512m --module-path "$mods" --add-modules "$mod" --enable-native-access="$mod" \
      -Djava.library.path="$lib" -Dtest.native="$native" -Dtest.regions="$regions" -cp build/tests "$test" "$@"
  done
done
case "$(uname -s)" in Darwin) system=darwin ;; Linux) system=linux ;; esac
inc="${JNI_INCLUDE:-$JAVA_HOME/include}"
"${CC:-cc}" -O2 -g -std=c11 -Wall -Wextra -Werror -Ibuild/include -I"$inc" -I"$inc/$system" test/checksets.c -o build/checksets
build/checksets
