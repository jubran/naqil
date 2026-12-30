#!/bin/bash
# Moves files between the Android app's transfer code (Kotlin) and the iPhone app's (Swift), both ways.
# Runs on Linux. Needs swift, a JDK and the Android SDK. Extra Gradle arguments go in GRADLE_ARGS.
set -euo pipefail
export LC_ALL=C.UTF-8 # Arabic file names
cd "$(dirname "$0")/.."
work=$(mktemp -d); trap 'rm -rf "$work"' EXIT
(cd ios/Interop && swift build -c release >"$work/swift.log" 2>&1) || { cat "$work/swift.log"; exit 1; }
cp=$(cd android && ./gradlew ${GRADLE_ARGS:-} -q :core:cliClasspath 2>/dev/null | sed -n 's/^CP=//p')
swift_cli() { ios/Interop/.build/release/naqil-cli "$@"; }
kotlin_cli() { java -cp "$cp" com.jubran.naqil.core.CliKt "$@" 2>/dev/null; }

mkdir "$work/in"
head -c 60000000 /dev/urandom >"$work/in/فيديو الرحلة.mov"
head -c 262145 /dev/urandom >"$work/in/IMG_1.HEIC"
: >"$work/in/empty.txt"
printf 'سلام' >"$work/in/ملاحظة.txt"

port=47900; failed=0
check() { # receiver sender receiver-mode sender-mode expected-receiver expected-sender
  port=$((port + 1)); out="$work/out$port"; mkdir "$out"
  "$1" receive $port "$out" "$3" >"$work/r" & local pid=$!
  for _ in $(seq 100); do grep -qi ":$(printf %04X $port) 0*:0000 0A" /proc/net/tcp /proc/net/tcp6 && break; sleep 0.1; done
  "$2" send $port "$4" "$work"/in/* >"$work/s"; wait $pid
  local ok=1
  grep -qi "^result $5$" "$work/r" && grep -qi "^result $6$" "$work/s" || ok=0
  [ "$(grep ^code "$work/r")" = "$(grep ^code "$work/s")" ] || ok=0
  if [ "$5" = OK ]; then diff -r "$work/in" "$out" >/dev/null || ok=0; fi
  if ls "$out" | grep -q '\.part$'; then ok=0; fi
  if [ $ok = 1 ]; then echo "ok    $2 -> $1 ($3/$4)"; else echo "FAIL  $2 -> $1 ($3/$4)"; cat "$work/r" "$work/s"; failed=1; fi
}
for pair in "kotlin_cli swift_cli" "swift_cli kotlin_cli"; do
  set -- $pair
  check $1 $2 accept ok OK OK
  check $1 $2 reject ok rejected rejected
  check $1 $2 cancel ok cancelled 'cancelled_\?by_\?peer'
  check $1 $2 accept cancel 'cancelled_\?by_\?peer' cancelled
done
exit $failed
