#!/bin/bash
# Builds the signed Android app into downloads/, from where installed apps update themselves once it is pushed.
# Raise versionCode and versionName first. Needs android/keystore.properties. Extra Gradle arguments go in GRADLE_ARGS.
set -euo pipefail
cd "$(dirname "$0")/.."
[ -f android/keystore.properties ] || { echo "android/keystore.properties is missing: phones refuse an update signed with another key"; exit 1; }
(cd android && ./gradlew ${GRADLE_ARGS:-} -q :app:assembleRelease)
out=android/app/build/outputs/apk/release
read -r code name < <(python3 -c "import json; e=json.load(open('$out/output-metadata.json'))['elements'][0]; print(e['versionCode'], e['versionName'])")
rm -f downloads/*.apk
cp $out/app-release.apk "downloads/Naqil-$name.apk"
printf '{"versionCode":%s,"versionName":"%s","apk":"Naqil-%s.apk","sha256":"%s"}\n' "$code" "$name" "$name" \
  "$(sha256sum "downloads/Naqil-$name.apk" | cut -d' ' -f1)" >downloads/latest.json
cat downloads/latest.json
