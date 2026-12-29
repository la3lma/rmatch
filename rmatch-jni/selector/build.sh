#!/bin/sh
set -eu
cd "$(dirname "$0")"
: "${JAVA_HOME:?Set JAVA_HOME to JDK 21 or newer}" "${RMATCH_JAR:?Supply the absolute path to the core JAR}"
path="$RMATCH_JAR"
for mod in bytes events filters prepared triples tuples wide; do
  if [ "${1:-}" != --built ]; then sh "../$mod/build.sh"; fi
  for file in "../$mod"/build/*.jar; do path="$path:$file"; done
done
mkdir -p build/classes
"$JAVA_HOME/bin/javac" -proc:none --release 21 -Xlint:all -Werror --module-path "$path" \
  -d build/classes src/module-info.java src/no/rmz/rmatch/jni/selector/*.java
"$JAVA_HOME/bin/jar" --create --file build/rmatch-jni-selector.jar -C build/classes .
