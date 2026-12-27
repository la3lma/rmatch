#!/bin/sh
set -eu
cd "$(dirname "$0")"
: "${JAVA_HOME:?Set JAVA_HOME}" "${RMATCH_JAR:?Set RMATCH_JAR}"
sh build.sh

case "$(uname -s)" in
  Darwin) system=darwin ;;
  Linux) system=linux ;;
  *) exit 1 ;;
esac
inc="${JNI_INCLUDE:-$JAVA_HOME/include}"
for check in verify verify_words verify_keywords verify_gap; do
  "${CC:-cc}" -std=c11 -Wall -Wextra -Werror -O3 -Ibuild/include -I"$inc" -I"$inc/$system" \
    "test/$check.c" -o "build/$check"
  "build/$check"
done

"${CC:-cc}" -std=c11 -Wall -Wextra -Werror -O3 -Ibuild/include -I"$inc" -I"$inc/$system" \
  -DPREPARED_GAP test/verify_gap.c -o build/verify_prepared
build/verify_prepared

mods="$RMATCH_JAR:build/rmatch-jni-filters.jar"
mod=no.rmz.rmatch.jni.filters
if [ "${PRECOMPILED:-0}" != 1 ]; then
  mkdir -p build/tests
  "$JAVA_HOME/bin/javac" --release 21 -Xlint:all -Werror --module-path "$mods" \
    --add-modules "$mod" -d build/tests test/*.java
fi
run_case() {
  "$JAVA_HOME/bin/java" -Xcheck:jni -Xmx1g --module-path "$mods" \
    --add-modules "$mod" --enable-native-access="$mod" \
    -Djava.library.path="$lib" -Dtest.native="$native" -cp build/tests "$@"
}
set --
if [ -n "${FIXTURES:-}" ]; then set -- "$FIXTURES"; fi
for native in false true; do
  lib=build/no-native-library
  if [ "$native" = true ]; then lib=build; fi
  run_case StructureOracle "$@"
  run_case IdentifierOracle "$@"
  run_case FeatureOracle both
  if [ "$native" = true ]; then
    run_case PreparedGapOracle
  else
    run_case PreparedGapOracle fallback
  fi
done
run_case Independence
