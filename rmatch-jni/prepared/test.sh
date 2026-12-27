#!/bin/sh
set -eu
cd "$(dirname "$0")"
: "${JAVA_HOME:?Set JAVA_HOME}" "${RMATCH_JAR:?Set RMATCH_JAR}"
sh build.sh
inc="${JNI_INCLUDE:-$JAVA_HOME/include}"
case "$(uname -s)" in
  Darwin) system=darwin ;;
  Linux) system=linux ;;
esac
"${CC:-cc}" -std=c11 -Wall -Wextra -Werror -O3 -Ibuild/include -I"$inc" -I"$inc/$system" \
  test/verify.c -o build/verify
build/verify
mod=no.rmz.rmatch.jni.prepared
mods="$RMATCH_JAR:build/rmatch-jni-prepared.jar"
if [ "${PRECOMPILED:-0}" != 1 ]; then
  mkdir -p build/tests
  "$JAVA_HOME/bin/javac" --release 21 -Xlint:all -Werror --module-path "$mods" \
    --add-modules "$mod" -d build/tests test/PreparedOracle.java
fi
for native in false true; do
  lib=build/no-native-library
  if [ "$native" = true ]; then lib=build; fi
  "$JAVA_HOME/bin/java" -Xcheck:jni -Xmx1g --module-path "$mods" \
    --add-modules "$mod" --enable-native-access="$mod" \
    -Djava.library.path="$lib" -Dtest.native="$native" -cp build/tests PreparedOracle
done
