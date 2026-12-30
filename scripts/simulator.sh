#!/bin/bash
# On a Mac: runs the iPhone app in the simulator and moves files to and from it, through its real network code.
# scripts/simulator.sh <path to Naqil.app (Debug)> <folder for screenshots>
set -euo pipefail
app=$1; mkdir -p "$2"; shots=$(cd "$2" && pwd)
cd "$(dirname "$0")/.."
work=$(mktemp -d)
(cd ios/Interop && swift build >"$work/swift.log" 2>&1) || { cat "$work/swift.log"; exit 1; }
cli=ios/Interop/.build/debug/naqil-cli
device=$(xcrun simctl list devices available -j | python3 -c "import json,sys; print([d['udid'] for r in json.load(sys.stdin)['devices'].values() for d in r if 'iPhone' in d['name']][-1])")
xcrun simctl boot "$device" 2>/dev/null || true
xcrun simctl bootstatus "$device" -b >/dev/null
xcrun simctl install "$device" "$app"
launch() { env "$@" xcrun simctl launch --terminate-running-process "$device" com.jubran.naqil; }
shot() { xcrun simctl io "$device" screenshot "$shots/$1.png" 2>/dev/null; }

mkdir "$work/in" "$work/back"
head -c 30000000 /dev/urandom >"$work/in/رحلة.mov"
printf 'سلام' >"$work/in/ملاحظة.txt"
: >"$work/in/empty.txt"

dns-sd -R "جالكسي~ab12cd34~a" _naqil._tcp . 47999 >/dev/null & advert=$!
launch A=1; sleep 12; shot home
"$cli" send 47821 ok "$work"/in/* >"$work/asked" & asked=$!
sleep 5; shot asking; kill $asked; kill $advert

launch SIMCTL_CHILD_NAQIL_TEST_ACCEPT=1; sleep 5
"$cli" send 47821 ok "$work"/in/* | tee "$work/sent"; sleep 1; shot received
grep -q '^result OK' "$work/sent"
documents=$(xcrun simctl get_app_container "$device" com.jubran.naqil data)/Documents
diff -r "$work/in" "$documents" && echo "ok    into the app"

"$cli" receive 47950 "$work/back" accept >"$work/got" & got=$!
launch SIMCTL_CHILD_NAQIL_TEST_SEND_TO=127.0.0.1:47950; wait $got; sleep 1; shot sent
cat "$work/got"; grep -q '^result OK' "$work/got"
diff -r "$work/in" "$work/back" && echo "ok    out of the app"
