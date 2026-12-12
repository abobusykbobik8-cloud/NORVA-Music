#!/usr/bin/env bash
set -euo pipefail
mkdir -p screenshots
trap 'adb logcat -d -s NorvaCatalog | tail -50; adb logcat -d -s AndroidRuntime ExoPlayerImplInternal | grep -E "FATAL EXCEPTION|RuntimeShader|Playback error|Caused by" | tail -50 || true' EXIT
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
set +e
wait_text 'Настройки'
(
set -e
ui tapbottom 'Настройки'
wait_text 'Зима'
ui tap 'Белая' wait 1 tap 'Зима' wait 2 shot screenshots/winter.png
adb shell run-as music.norva cat shared_prefs/preferences.xml | grep 'name="season" value="4"'
for n in {1..6}; do
    ui dump > settings.txt
    if grep -Fq 'Bass Boost' settings.txt; then break; fi
    adb shell input swipe 280 940 280 480 530
done
ui tap 'Bass Boost' wait 1 shot screenshots/bass.png
adb shell run-as music.norva cat shared_prefs/preferences.xml | grep 'name="bass" value="60"'
ui tap 'Обычный' wait 1
adb shell run-as music.norva cat shared_prefs/preferences.xml | grep 'name="bass" value="0"'
)
settings_status=$?
set -e
adb shell am force-stop music.norva
adb shell am start -W -n music.norva/.MainActivity -a android.intent.action.SEARCH --es query Земфира
wait_text 'В очередь' || true
ui dump | tee russian.txt
ui shot screenshots/russian.png
adb shell am force-stop music.norva
adb shell am start -W -n music.norva/.MainActivity
wait_text 'Поиск'
ui tapbottom 'Поиск' wait 1 tap 'Трек или исполнитель'
adb shell input text Last%sChristmas
ui tap 'Найти'
wait_text 'В очередь'
ui dump | tee english.txt
ui shot screenshots/english.png
grep -i 'Last Christmas' english.txt
grep -F 'В очередь' russian.txt
exit "$settings_status"
