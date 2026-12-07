#!/bin/bash
# Builds Agent Pepa's Android app without Gradle: aapt2 -> javac -> d8 -> zipalign -> apksigner.   bash build.sh
# "Hey Pepa" needs Vosk (offline speech) staged in $AB/dl/voice: x/vosk + x/jna (unpacked .aar), libs/assets/vosk-model, libs/lib/arm64-v8a/*.so
# (added with aapt, not aapt2 -A: on Windows aapt2 writes asset paths with backslashes, which Android cannot find)
set -e
cd "$(dirname "$0")"
AB=${ANDROID_BUILD:?set ANDROID_BUILD to the folder with sdk/ and jdk17/}; KS_PASS=${KS_PASS:?set KS_PASS (keystore password)}; BT=$AB/sdk/build-tools/36.1.0; JAR=$AB/sdk/platforms/android-36/android.jar; J=$AB/jdk17/bin
V=$AB/dl/voice; LIBS="$V/x/vosk/classes.jar;$V/x/jna/classes.jar"
# hearing him while she talks: WebRTC AEC3 echo canceller (BSD-3, Enaium/webrtc-aec3-kmp) + Silero speech detector (MIT, gkonovalov/android-vad, on ONNX Runtime)
SH=$AB/dl/sherpa   # only HIS voice cuts in: sherpa-onnx (Apache-2.0) speaker model, ONNX Runtime linked inside
X=$AB/dl/aecvad; XJ="$X/x/aec3/classes.jar $X/x/silero/classes.jar $X/x/ort/classes.jar $X/kotlin-stdlib.jar"
LIBS="$LIBS;$X/x/silero/classes.jar;$X/x/ort/classes.jar;$X/kotlin-stdlib.jar"   # (AEC3 is Java 21 bytecode: not on javac's path, called by name)
KS=$AB/agent-pepa.keystore   # keep this file: a new key can't update the installed app
rm -rf out; mkdir -p out/res out/gen out/classes
"$BT/aapt2.exe" compile --dir res -o out/res
"$BT/aapt2.exe" link -I "$JAR" --manifest AndroidManifest.xml -o out/base.apk --java out/gen out/res/*.flat --auto-add-overlay
"$J/javac.exe" -nowarn -source 11 -target 11 -encoding UTF-8 -cp "$JAR;$LIBS" -d out/classes $(find src out/gen -name '*.java')
"$J/java.exe" -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 --lib "$JAR" --min-api 29 --release --output out \
  $(find out/classes -name '*.class') "$V/x/vosk/classes.jar" "$V/x/jna/classes.jar" $XJ 2>&1 | grep -v '^Warning\|^ *Missing class\|^ *Type ' || true
B=$(pwd -W)/out/base.apk   # a Windows path: aapt.exe needs one
(cd out && "$BT/aapt.exe" add base.apk classes*.dex >/dev/null)
(cd "$V/libs" && "$BT/aapt.exe" add "$B" $(cd "$V/libs" && find assets lib -type f) >/dev/null)
(cd "$X/libs" && "$BT/aapt.exe" add "$B" $(cd "$X/libs" && find assets lib -type f) >/dev/null)
(cd "$SH/libs" && "$BT/aapt.exe" add "$B" $(cd "$SH/libs" && find assets lib -type f) >/dev/null)
"$BT/zipalign.exe" -f -p 4 out/base.apk out/aligned.apk
if [ ! -f "$KS" ]; then
  "$J/keytool.exe" -genkeypair -keystore "$KS" -storepass "$KS_PASS" -keypass "$KS_PASS" -alias pepa -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Agent Pepa"
fi
"$J/java.exe" -jar "$BT/lib/apksigner.jar" sign --ks "$KS" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" --out out/AgentPepa.apk out/aligned.apk
ls -la out/AgentPepa.apk
