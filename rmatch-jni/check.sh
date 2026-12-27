#!/bin/sh
set -eu
cd "$(dirname "$0")"
: "${JAVA_HOME:?Set JAVA_HOME}" "${RMATCH_JAR:?Set the absolute path to the core JAR}"
for mod in triples wide filters events tuples bytes prepared; do
  echo "Checking $mod"
  case "$mod" in
    events|tuples|bytes) sh "$mod/build.sh" ;;
  esac
  sh "$mod/test.sh"
done
