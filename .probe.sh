#!/bin/bash
# runs on Mac: build test apk, push /tmp/probe/in_*.png, run, pull outputs to /tmp/probe_out
set -e
cd ~/Desktop/ScreenTranslatorAI
gradle :app:assembleDebug :app:assembleDebugAndroidTest -q 2>&1 | grep -v "^w:" | grep -v "^$" | tail -20 || true
adb install -r -t app/build/outputs/apk/debug/app-debug.apk >/dev/null
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk >/dev/null
PK=com.gaoqi.screentranslator.ai
adb shell run-as $PK sh -c "'rm -rf files/probe; mkdir -p files/probe'"
for f in /tmp/probe/in_*.png; do n=$(basename $f); adb shell run-as $PK sh -c "'cat > files/probe/$n'" < $f; done
adb logcat -c
adb shell am instrument -w -e class com.gaoqi.screentranslator.RenderProbeTest $PK.test/androidx.test.runner.AndroidJUnitRunner | tail -5
adb logcat -d | grep -E "PROBE|AndroidRuntime|TestRunner.*fail" | tail -20
rm -rf /tmp/probe_out; mkdir -p /tmp/probe_out
for n in $(adb shell run-as $PK ls files/probe | tr -d '\r' | grep ^out_); do adb exec-out run-as $PK cat files/probe/$n > /tmp/probe_out/$n; done
ls -la /tmp/probe_out
