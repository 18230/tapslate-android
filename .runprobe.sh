#!/bin/bash
cd ~/Desktop/ScreenTranslatorAI; PK=com.gaoqi.screentranslator.ai
adb install -r -t app/build/outputs/apk/debug/app-debug.apk >/dev/null && adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk >/dev/null
adb shell run-as $PK sh -c "\"rm -rf files/probe; mkdir -p files/probe\""
for f in ${PROBE_DIR:-/tmp/probe}/in_*.png; do n=$(basename $f); adb shell run-as $PK sh -c "\"cat > files/probe/$n\"" < $f; done
adb shell svc power stayon usb; adb shell input keyevent WAKEUP; adb logcat -c
adb shell am instrument -w -e class com.gaoqi.screentranslator.RenderProbeTest $PK.test/androidx.test.runner.AndroidJUnitRunner > /tmp/instr.log 2>&1 &
IP=$!
sleep 3
while kill -0 $IP 2>/dev/null; do P=$(adb shell pidof $PK | tr -d "\r"); [ -n "$P" ] && adb shell run-as $PK kill -3 $P 2>/dev/null; sleep 3; done
adb logcat -d -s PROBE | grep ms > /tmp/probe_times.log; adb logcat -d -s LLMT > /tmp/llmt.log
rm -rf /tmp/po; mkdir -p /tmp/po
for n in $(adb shell run-as $PK ls files/probe | tr -d "\r" | grep -E "^(out_|log_)"); do adb exec-out run-as $PK cat files/probe/$n > /tmp/po/$n; case $n in *.png) sips -Z 1100 -s format jpeg -s formatOptions 70 /tmp/po/$n --out /tmp/po/${n%.png}.jpg >/dev/null 2>&1; rm /tmp/po/$n;; esac; done
for f in ${PROBE_DIR:-/tmp/probe}/in_*.png; do n=$(basename $f .png); sips -Z 1100 -s format jpeg -s formatOptions 70 $f --out /tmp/po/$n.jpg >/dev/null 2>&1; done
echo DONE >> /tmp/probe_times.log
