#!/usr/bin/env bash
# Compiles and tests the :engine module without Gradle (for environments without Maven access).
# Files that need dexlib2 are skipped. Usage: scripts/local-test.sh [TestClass ...]
set -euo pipefail
cd "$(dirname "$0")/.."
L=/opt/gradle-8.14.3/lib
KC="$L/kotlin-compiler-embeddable-2.0.21.jar:$L/kotlin-stdlib-2.0.21.jar:$L/kotlin-script-runtime-2.0.21.jar:$L/kotlin-reflect-2.0.21.jar:$L/kotlin-daemon-embeddable-2.0.21.jar:$L/trove4j-1.0.20200330.jar:$L/kotlinx-coroutines-core-jvm-1.6.4.jar:$L/annotations-24.0.1.jar"
STD="$L/kotlin-stdlib-2.0.21.jar"
JU="$L/junit-4.13.2.jar:$L/hamcrest-core-1.3.jar"
OUT=build/local
rm -rf "$OUT" && mkdir -p "$OUT/main" "$OUT/test"
MAIN=$(find engine/src/main/kotlin -name '*.kt' ! -name 'Dexlib2*' ! -path '*/cli/*')
java -cp "$KC" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -nowarn -jvm-target 17 -cp "$STD" -d "$OUT/main" $MAIN 2>&1 | grep -v '^Picked up' || true
TESTS=$(find engine/src/test/kotlin -name '*.kt' ! -name '*Dexlib2*' ! -name 'E2e*')
java -cp "$KC" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -nowarn -jvm-target 17 -cp "$STD:$JU:$OUT/main" -d "$OUT/test" $TESTS 2>&1 | grep -v '^Picked up' || true
if [ $# -gt 0 ]; then CLASSES=$(printf 'mv.engine.%s ' "$@"); else
  CLASSES=$(cd "$OUT/test" && find . -name '*Test.class' | sed 's#^\./##;s#\.class$##;s#/#.#g' | tr '\n' ' '); fi
java -cp "$STD:$JU:$OUT/main:$OUT/test" org.junit.runner.JUnitCore $CLASSES 2>&1 | grep -v '^Picked up'
