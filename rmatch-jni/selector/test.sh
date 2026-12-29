#!/bin/sh
set -eu
cd "$(dirname "$0")"
: "${JAVA_HOME:?Set JAVA_HOME}" "${RMATCH_JAR:?Set the absolute path to the core JAR}"
path="$RMATCH_JAR"
dirs=""
for mod in bytes events filters prepared triples tuples wide selector; do
  for file in "../$mod"/build/*.jar; do path="$path:$file"; done
  dirs="${dirs:+$dirs:}../$mod/build"
done
native=no.rmz.rmatch.jni,no.rmz.rmatch.jni.wide,no.rmz.rmatch.jni.filters,no.rmz.rmatch.jni.events,no.rmz.rmatch.jni.tuples,no.rmz.rmatch.jni.bytes,no.rmz.rmatch.jni.prepared
if [ "${PRECOMPILED:-0}" != 1 ]; then
  "$JAVA_HOME/bin/javac" -proc:none --release 21 -Xlint:all -Werror --module-path "$path" \
    --add-modules ALL-MODULE-PATH -d build/tests test/SelectionTest.java
fi
"$JAVA_HOME/bin/java" --module-path "$path" --add-modules ALL-MODULE-PATH \
  --enable-native-access="$native" -Djava.library.path="$dirs" -cp build/tests SelectionTest
