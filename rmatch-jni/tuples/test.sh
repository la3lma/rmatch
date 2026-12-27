#!/bin/sh
set -eu
cd "$(dirname "$0")"
mods="$RMATCH_JAR:build/rmatch-jni-tuples.jar"
mod=no.rmz.rmatch.jni.tuples
if [ "${PRECOMPILED:-0}" != 1 ]; then
 mkdir -p build/tests
 "$JAVA_HOME/bin/javac" --release 21 -Xlint:all -Werror --module-path "$mods" --add-modules "$mod" -d build/tests test/*.java
fi
set --
if [ -n "${FIXTURES:-}" ]; then set -- "$FIXTURES"; fi
for mode in ordinary native; do
  lib=build
  native=true
  regions=false
  case "$mode" in
    ordinary) lib=empty-library-path; native=false ;;
    regions) regions=true ;;
  esac
  for test in TupleOracle; do
    "$JAVA_HOME/bin/java" -Xcheck:jni -Xmx512m --module-path "$mods" --add-modules "$mod" --enable-native-access="$mod" \
      -Djava.library.path="$lib" -Dtest.native="$native" -Dtest.regions="$regions" -cp build/tests "$test" "$@"
  done
done
"$JAVA_HOME/bin/java" -Xcheck:jni -Xmx512m --module-path "$mods" --add-modules "$mod" --enable-native-access="$mod" \
  -Djava.library.path=build -cp build/tests ByteTupleOracle
case "$(uname -s)" in Darwin) system=darwin ;; Linux) system=linux ;; esac
inc="${JNI_INCLUDE:-$JAVA_HOME/include}"
"${CC:-cc}" -O2 -g -std=c11 -Wall -Wextra -Werror -Ibuild/include -I"$inc" -I"$inc/$system" test/checksets.c -o build/checksets
build/checksets
"${CC:-cc}" -O2 -g -std=c11 -Wall -Wextra -Werror -Ibuild/include -I"$inc" -I"$inc/$system" test/checkfields.c -o build/checkfields
build/checkfields
"${CC:-cc}" -O2 -DRMATCH_MIXED_RUNS -g -std=c11 -Wall -Wextra -Werror -Ibuild/include -I"$inc" -I"$inc/$system" test/checkfields.c -o build/checkruns
build/checkruns
"$JAVA_HOME/bin/java" -Xcheck:jni -Xmx512m --module-path "$mods" --add-modules "$mod" --enable-native-access="$mod" \
  -Djava.library.path=build -cp build/tests ByteAnchoredOracle
"${CC:-cc}" -O2 -g -std=c11 -Wall -Wextra -Werror -Ibuild/include -I"$inc" -I"$inc/$system" test/checkanchors.c -o build/checkanchors
build/checkanchors
