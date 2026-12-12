#!/usr/bin/env bash
set -euo pipefail
mkdir -p screenshots
trap 'adb logcat -d -s AndroidRuntime ExoPlayerImplInternal | grep -E "FATAL EXCEPTION|RuntimeShader|Playback error|Caused by" | tail -50 || true' EXIT
ui() { python3 tools/device-ui.py "$@"; }
wait_text() {
  local text="$1"
  for attempt in {1..9}; do
    ui dump > /tmp/norva-screen.txt
    if grep -Fq "$text" /tmp/norva-screen.txt; then return; fi
    sleep 2
  done
  cat /tmp/norva-screen.txt
  return 1
}
wait_playing() {
  for attempt in {1..12}; do
    adb shell dumpsys media_session > /tmp/norva-playback.txt
    if grep -Eq 'state=(PLAYING\(3\)|3)([, ])' /tmp/norva-playback.txt; then
      grep -m1 -E 'state=(PLAYING\(3\)|3)([, ])' /tmp/norva-playback.txt
      return
    fi
    sleep 2
  done
  grep -E 'music.norva|state=PlaybackState' /tmp/norva-playback.txt || true
  return 1
}
adb shell wm size 480x1200
adb shell wm density 200
adb shell cmd connectivity airplane-mode disable || true
adb shell svc wifi enable
adb shell svc data enable
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb install -g app/build/outputs/apk/debug/app-debug.apk
adb shell am start -W -n music.norva/.MainActivity
wait_text 'Поиск'
ui tapbottom 'Поиск' wait 1 tap 'Трек или исполнитель'
adb shell input text FREE%sLOOP
ui tap 'Найти'
wait_text 'Скачать FREE LOOP #4'
ui shot screenshots/search.png tap 'FREE LOOP #4'
wait_playing
ui tapbottom 'FREE LOOP #4'
wait_text 'Очередь'
ui shot screenshots/online.png tap 'Очередь'
wait_text '1  FREE LOOP #4'
ui shot screenshots/queue.png tap 'Готово'
adb shell input keyevent KEYCODE_HOME
adb shell input keyevent KEYCODE_SLEEP
wait_playing
adb shell dumpsys notification > /tmp/notifications.txt
grep -m1 'NotificationRecord.*music.norva' /tmp/notifications.txt
for attempt in {1..25}; do
  adb shell run-as music.norva cat shared_prefs/taste_v4.xml > profile.txt
  if grep -Eq "audius:(7YjB1Q9|v25ZN2R|8E16qXp|GYkZWGx|44jNywd)" profile.txt; then break; fi
  sleep 2
done
wait_playing
adb shell run-as music.norva cat shared_prefs/taste_v4.xml > profile.txt
python3 - <<'PY'
import json,xml.etree.ElementTree as ET
p=json.loads(ET.parse("profile.txt").find("./string[@name='profile']").text)
print(p)
track=p["audius:4AOOQQ9"]
assert track["s"] > 38 and track["f"] > 0 and track["b"]+track["m"]+track["h"] > 0
assert any(k.startswith("audius:") and k!="audius:4AOOQQ9" and v["n"] for k,v in p.items())
PY
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb shell am start -W -n music.norva/.MainActivity
sleep 2
ui dump > screen.txt
if grep -Fq 'Свернуть плеер' screen.txt; then ui tap 'Свернуть плеер'; fi
wait_text 'Скачать FREE LOOP #4'
ui tap 'Скачать FREE LOOP #4' tapbottom 'Скачанное'
wait_text 'FREE LOOP #4'
adb shell run-as music.norva ls -l files/tracks
adb shell am force-stop music.norva
adb shell svc wifi disable
adb shell svc data disable
adb shell am start -W -n music.norva/.MainActivity
wait_text 'Скачанное'
ui tapbottom 'Скачанное' wait 1 tap 'FREE LOOP #4'
wait_playing
ui tapbottom 'FREE LOOP #4'
wait_text 'MP3'
ui shot screenshots/offline.png
sleep 9
adb shell run-as music.norva cat shared_prefs/taste_v4.xml > offline.txt
python3 - <<'PY'
import json,xml.etree.ElementTree as ET
p=json.loads(ET.parse("offline.txt").find("./string[@name='profile']").text)
print(p)
assert any(k.startswith("content://") and "4AOOQQ9" in k and v.get("f",0)>0 for k,v in p.items())
PY
