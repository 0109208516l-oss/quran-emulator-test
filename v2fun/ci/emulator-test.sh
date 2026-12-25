#!/usr/bin/env bash
set -euo pipefail
mkdir -p v2fun/shots
exec > >(tee -a v2fun/shots/emulator.log) 2>&1
set -x

adb wait-for-device
for i in $(seq 1 60); do
  if [[ "$(adb shell getprop sys.boot_completed | tr -d '\r')" == "1" ]]; then break; fi
  sleep 5
done
test "$(adb shell getprop sys.boot_completed | tr -d '\r')" = "1"

APK=v2fun/app/build/outputs/apk/debug/app-debug.apk
test -s "$APK"
adb shell wm size 390x844
adb install -r "$APK"
adb shell ping -c 1 -W 5 v2fun.ai > v2fun/shots/emulator-network-ping.txt 2>&1 || true
adb shell dumpsys connectivity > v2fun/shots/emulator-connectivity.txt
adb logcat -c
adb shell am start -n com.instinct.v2fun/.MainActivity
sleep 40
adb shell uiautomator dump /sdcard/v2fun-home.xml >/dev/null 2>&1
adb shell cat /sdcard/v2fun-home.xml > v2fun/shots/home-ui.xml
adb exec-out screencap -p > v2fun/shots/01-home.png
adb logcat -d -s V2FUNWebView:E > v2fun/shots/webview-error.log

# Open the site's login dialog, take evidence, and close it without entering credentials.
adb shell input tap 284 104
sleep 8
adb shell uiautomator dump /sdcard/v2fun-login.xml >/dev/null 2>&1
adb shell cat /sdcard/v2fun-login.xml > v2fun/shots/login-ui.xml
adb exec-out screencap -p > v2fun/shots/02-login.png
adb shell input tap 347 218
sleep 3

# Open the mobile navigation and select its first internal page to create WebView history.
adb shell input tap 362 104
sleep 3
adb exec-out screencap -p > v2fun/shots/03-menu.png
adb shell input tap 55 220
sleep 15
adb shell uiautomator dump /sdcard/v2fun-route.xml >/dev/null 2>&1
adb shell cat /sdcard/v2fun-route.xml > v2fun/shots/route-ui.xml
adb exec-out screencap -p > v2fun/shots/04-internal-page.png

# System Back should return through the in-WebView history without closing the activity.
adb shell input keyevent 4
sleep 8
adb shell uiautomator dump /sdcard/v2fun-back.xml >/dev/null 2>&1
adb shell cat /sdcard/v2fun-back.xml > v2fun/shots/back-ui.xml
adb exec-out screencap -p > v2fun/shots/05-back.png
adb shell pidof com.instinct.v2fun > v2fun/shots/process-after-back.txt
test -s v2fun/shots/process-after-back.txt

# Rotate to landscape and confirm the activity remains alive.
adb shell settings put system accelerometer_rotation 0
adb shell settings put system user_rotation 1
sleep 8
adb shell pidof com.instinct.v2fun > v2fun/shots/process-after-rotation.txt
test -s v2fun/shots/process-after-rotation.txt
adb shell dumpsys window | grep -F 'com.instinct.v2fun' > v2fun/shots/activity.txt
test -s v2fun/shots/activity.txt
adb exec-out screencap -p > v2fun/shots/06-rotation.png
adb shell settings put system user_rotation 0
adb shell settings put system accelerometer_rotation 1
stat -c 'APK bytes: %s' "$APK" | tee v2fun/shots/apk-size.txt
sha256sum "$APK" | tee v2fun/shots/apk-sha256.txt
