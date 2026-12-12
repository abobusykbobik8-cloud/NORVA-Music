#!/usr/bin/env bash
set -euo pipefail
trap 'adb shell cmd thermalservice reset; adb logcat -d -s AndroidRuntime | tail -50' EXIT
ui() { python3 tools/device-ui.py "$@"; }
adb shell wm size 480x1200
adb shell wm density 200
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb install -g app/build/outputs/apk/debug/app-debug.apk
adb shell am start -W -n music.norva/.MainActivity
sleep 5
ui tapbottom 'Настройки' wait 2 tap 'Ultra' wait 2 shot ultra.png
adb shell dumpsys gfxinfo music.norva reset >/dev/null
sleep 8
adb shell dumpsys gfxinfo music.norva > ultra.txt
head -25 ultra.txt
adb shell cmd thermalservice override-status 3
sleep 3
ui dump > hot.txt
cat hot.txt
grep -Fq 'Защита от нагрева · Eco' hot.txt
adb shell cmd thermalservice override-status 0
sleep 5
ui dump | grep -F 'Защита от нагрева · Eco'
sleep 26
ui dump > cool.txt
grep -Fq 'Ultra' cool.txt
if grep -Fq 'Защита от нагрева' cool.txt; then exit 1; fi
adb shell input swipe 380 955 380 260 400
sleep 1
ui shot controls.png
adb logcat -d -s AndroidRuntime > runtime.txt
if grep -q 'FATAL EXCEPTION' runtime.txt; then exit 1; fi
