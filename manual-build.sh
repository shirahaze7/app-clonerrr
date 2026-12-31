#!/bin/bash
# Manual build without Gradle (for environments where the Gradle daemon
# cannot communicate). Requires JDK 17, Android SDK platform 34 +
# build-tools 34, and jars in $TOOLS/jars:
#   kotlin-compiler-embeddable-1.9.24.jar, kotlin-stdlib-1.9.24.jar,
#   apksig-8.5.2.jar
set -euo pipefail
cd "$(dirname "$0")"

TOOLS="${TOOLS:-$HOME/workspace/tools}"
JAVA_HOME="${JAVA_HOME:-$TOOLS/jdk17}"
SDK="${ANDROID_SDK:-$TOOLS/android-sdk}"
export PATH="$JAVA_HOME/bin:$PATH"
JAVA="$JAVA_HOME/bin/java"
KEYTOOL="$JAVA_HOME/bin/keytool"
ANDROID_JAR="$SDK/platforms/android-34/android.jar"
BUILD_TOOLS="$SDK/build-tools/34.0.0"
JARS="$TOOLS/jars"

OUT=build/manual
rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/dex"

echo "== aapt2 compile/link =="
"$BUILD_TOOLS/aapt2" compile --dir app/src/main/res -o "$OUT/res.zip"
"$BUILD_TOOLS/aapt2" link \
  -o "$OUT/base.apk" \
  --manifest app/src/main/AndroidManifest.xml \
  -I "$ANDROID_JAR" \
  --min-sdk-version 26 \
  --target-sdk-version 34 \
  --version-code 8 \
  --version-name 1.1.0-beta.1 \
  "$OUT/res.zip"

echo "== kotlinc =="
"$JAVA" -Xmx1g -cp "$JARS/kotlin-compiler-embeddable-1.9.24.jar:$JARS/kotlin-stdlib-1.9.24.jar:$JARS/trove4j-1.0.20200330.jar:$JARS/annotations-13.0.jar" \
  org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -classpath "$ANDROID_JAR:$JARS/apksig-8.5.2.jar:$JARS/kotlin-stdlib-1.9.24.jar" \
  -jvm-target 17 -no-stdlib -no-reflect \
  -d "$OUT/classes" \
  $(find app/src/main/java -name '*.kt')

echo "== d8 =="
(cd "$OUT/classes" && "$JAVA_HOME/bin/jar" cf ../classes.jar .)
"$BUILD_TOOLS/d8" \
  --lib "$ANDROID_JAR" \
  --min-api 26 \
  --output "$OUT/dex" \
  "$OUT/classes.jar" \
  "$JARS/kotlin-stdlib-1.9.24.jar" \
  "$JARS/apksig-8.5.2.jar"

echo "== package =="
python3 - "$OUT/base.apk" "$OUT/dex/classes.dex" "$OUT/unsigned.apk" <<'PY'
import shutil, sys, zipfile
shutil.copyfile(sys.argv[1], sys.argv[3])
with zipfile.ZipFile(sys.argv[3], "a", zipfile.ZIP_DEFLATED) as apk:
    apk.write(sys.argv[2], "classes.dex")
PY
"$BUILD_TOOLS/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

if [ ! -f "$OUT/debug.keystore" ]; then
  "$KEYTOOL" -genkeypair -keystore "$OUT/debug.keystore" \
    -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi
"$BUILD_TOOLS/apksigner" sign \
  --ks "$OUT/debug.keystore" --ks-pass pass:android --key-pass pass:android \
  --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
  --out "$OUT/clonerrr-1.1.0-beta.1.apk" "$OUT/aligned.apk"
"$BUILD_TOOLS/apksigner" verify --verbose "$OUT/clonerrr-1.1.0-beta.1.apk" | head -5
ls -la "$OUT/clonerrr-1.1.0-beta.1.apk"
