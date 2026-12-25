#!/usr/bin/env bash
# Requires Linux, JDK 21, Node 22+, Gradle 8.14.3 and curl. Stop the normal bridge first.
set -euo pipefail
cd "$(dirname "$0")/../.."
KLIB="${GRADLE_HOME:?Set GRADLE_HOME to Gradle 8.14.3}/lib"
D=data/src/main/kotlin/com/storyanalyser/data
C=core/io/src/main/kotlin/com/storyanalyser/core/io
export DS_BRIDGE_DIR="$(mktemp -d)" DS_BRIDGE_PORT=8787
unset DS_BRIDGE_KEY
cleanup() {
  if [[ -n "${pid:-}" ]]; then kill "$pid" 2>/dev/null || true; fi
  rm -rf -- "$DS_BRIDGE_DIR"
}
trap cleanup EXIT
curl -fsSL https://repo.maven.apache.org/maven2/org/json/json/20250517/json-20250517.jar -o "$DS_BRIDGE_DIR/json.jar"
echo "3ea61b2a06e31edf1c91134fe9106b0ebb16628be169f3db75bc7a2b06b45796  $DS_BRIDGE_DIR/json.jar" | sha256sum -c -
JVM="$KLIB/kotlin-stdlib-2.0.21.jar:$KLIB/kotlinx-coroutines-core-jvm-1.6.4.jar:$DS_BRIDGE_DIR/json.jar"
java -Xmx1050m -cp "$KLIB/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 17 -classpath "$JVM" "$D"/ai/{AiClient,AiConfig,KeyRing,DeepSeek}.kt "$D"/reading/ModelPool.kt "$C"/*.kt tools/checks/QueueCheck.kt -d "$DS_BRIDGE_DIR/check.jar"
node tools/deepseek-web-bridge/server.js --demo > "$DS_BRIDGE_DIR/out" &
pid=$!
for i in {1..40}; do
  if grep -q "OFFLINE DEMO" "$DS_BRIDGE_DIR/out"; then break; fi
  sleep 0.25
done
grep -q "OFFLINE DEMO" "$DS_BRIDGE_DIR/out"
code=$(node tools/deepseek-web-bridge/client.js pair | awk 'NR==1 {print $NF}')
timeout 60s java -cp "$JVM:$DS_BRIDGE_DIR/check.jar" QueueCheckKt "$code" "$DS_BRIDGE_DIR"
