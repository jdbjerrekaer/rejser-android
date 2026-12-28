#!/bin/bash
# Run on the Mac: build on the Linux machine named in .build-host, install and open the app on a connected phone or the emulator.
#   ./dev.sh          build, install, open
#   ./dev.sh build    only build rejser.apk
#   ./dev.sh test     the small checks
set -euo pipefail
cd "$(dirname "$0")"
GX=${GX:-$(cat .build-host)}; DIR=${DIR:-projects/rejser-android}
SDK=${ANDROID_HOME:-$HOME/Library/Android/sdk}; PATH="$SDK/platform-tools:$SDK/emulator:$PATH"
ssh "$GX" "mkdir -p $DIR/android"
rsync -a --delete --exclude .gradle --exclude build --exclude local.properties android/ "$GX:$DIR/android/"
gradle() { ssh "$GX" "cd $DIR/android && JAVA_HOME=~/tools/jdk17 ANDROID_HOME=~/Android/Sdk ~/tools/gradle-8.5/bin/gradle -q --console=plain $1"; }
[ "${1:-}" = test ] && { gradle :app:testDebugUnitTest; echo "Checks passed"; exit; }
gradle :app:assembleRelease
scp -q "$GX:$DIR/android/app/build/outputs/apk/release/app-release.apk" rejser.apk
[ "${1:-}" = build ] && { ls -l "$PWD/rejser.apk"; exit; }
adb install -r rejser.apk >/dev/null
adb shell cmd package compile -m speed -f dk.jonatan.rejser >/dev/null 2>&1 || true # Android 7 otherwise compiles it bit by bit, days later
adb shell am start -n dk.jonatan.rejser/.MainActivity >/dev/null
echo "Open: Rejser"
