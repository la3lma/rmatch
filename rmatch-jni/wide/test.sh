#!/bin/sh
set -eu
cd "$(dirname "$0")"
: "${RMATCH_JAR:?Set RMATCH_JAR to the ordinary rmatch JAR}"
: "${JAVA_HOME:?Set JAVA_HOME to a JDK 21 or newer}"
case "$(uname -s)" in
  Darwin) system=darwin ;;
  Linux) system=linux ;;
  *) exit 1 ;;
esac
sh build.sh
inc="${JNI_INCLUDE:-$JAVA_HOME/include}"
"${CC:-cc}" -std=c11 -Wall -Wextra -Werror -O3 -Ibuild/include -I"$inc" -I"$inc/$system" \
  test/verify.c -o build/verify
build/verify
mod="$RMATCH_JAR:build/rmatch-jni-wide.jar"
if [ "${PRECOMPILED:-0}" != 1 ]; then
  mkdir -p build/test
  "$JAVA_HOME/bin/javac" --release 21 -proc:none -d build/test --module-path "$mod" \
    --add-modules no.rmz.rmatch.jni.wide test/WideOracle.java test/Isolation.java
fi
v=$("$JAVA_HOME/bin/java" -XshowSettings:properties -version 2>&1 | awk '/java.specification.version =/{print $3}')
native=
if [ "$v" -ge 24 ]; then native=--illegal-native-access=deny; fi
run_case() {
  mode=$1
  main=$2
  flag=false
  path=build/no-native-library
  if [ "$mode" = jni ]; then path=build; flag=true; fi
  "$JAVA_HOME/bin/java" -Xcheck:jni -Xmx384m --module-path "$mod" --add-modules no.rmz.rmatch.jni.wide \
    --enable-native-access=no.rmz.rmatch.jni.wide $native -Djava.library.path="$path" \
    -Dtest.native="$flag" -cp build/test "$main" "$mode"
}
run_case ordinary WideOracle
run_case jni WideOracle
run_case missing Isolation
run_case ordinary Isolation
run_case jni Isolation
