#!/bin/zsh
# Builds the Android companion app with the SDK tools directly (no Gradle, nothing to download).
#   ./scripts/android.sh install   also puts it on the phone connected by USB (keeps its pairing)
#   ./scripts/android.sh   → link/public/mynotch.apk   (served by the Worker in link/)
# Signed with ~/.android/debug.keystore: updates only install over a build signed with the same file.
set -euo pipefail
cd "$(dirname "$0")/.."
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
BT=$(ls -d "$SDK"/build-tools/35* "$SDK"/build-tools/3[6-9]* 2>/dev/null | head -1)
JAR="$SDK/platforms/android-35/android.jar"
export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home}"
export PATH="$JAVA_HOME/bin:$PATH"
VERSION=$(sed -n 's/^VERSION="\(.*\)"/\1/p' scripts/build.sh)
CODE=$(echo "$VERSION" | awk -F. '{print $1*10000+$2*100+$3}')
OUT=.build/android; rm -rf $OUT; mkdir -p $OUT/{gen,classes,dex} link/public

mkdir -p android/res/mipmap-xxxhdpi
sips -s format png -Z 432 Resources/AppIcon.icns --out android/res/mipmap-xxxhdpi/icon_image.png >/dev/null
"$BT/aapt2" compile --dir android/res -o $OUT/res.zip
"$BT/aapt2" link -I "$JAR" --manifest android/AndroidManifest.xml --java $OUT/gen --min-sdk-version 26 --target-sdk-version 35 \
  --version-code $CODE --version-name $VERSION -o $OUT/base.apk $OUT/res.zip
javac -nowarn --release 11 -classpath "$JAR" -d $OUT/classes $(find android/java $OUT/gen -name '*.java') 2> $OUT/javac.log || { cat $OUT/javac.log; exit 1; }
"$BT/d8" --release --min-api 26 --lib "$JAR" --output $OUT/dex $(find $OUT/classes -name '*.class')
(cd $OUT/dex && zip -q ../base.apk classes.dex)
"$BT/zipalign" -f 4 $OUT/base.apk $OUT/aligned.apk
"$BT/apksigner" sign --ks ~/.android/debug.keystore --ks-pass pass:android --out link/public/mynotch.apk $OUT/aligned.apk
rm -f link/public/mynotch.apk.idsig
echo "✓ Built link/public/mynotch.apk $VERSION ($CODE), $(du -h link/public/mynotch.apk | cut -f1 | tr -d ' ')"
"$BT/apksigner" verify --print-certs link/public/mynotch.apk | sed -n 's/.*SHA-256 digest: /cert sha256 /p' | head -1

case "${1:-}" in install) "$SDK/platform-tools/adb" install -r link/public/mynotch.apk | tail -1 ;; esac
