#!/usr/bin/env bash
set -euo pipefail
mkdir -p v2fun/shots
exec > >(tee -a v2fun/shots/emulator.log) 2>&1
set -x

adb wait-for-device
for i in $(seq 1 90); do
  if [[ "$(adb shell getprop sys.boot_completed | tr -d '\r')" == "1" ]]; then break; fi
  sleep 5
done
test "$(adb shell getprop sys.boot_completed | tr -d '\r')" = "1"

APK=v2fun/app/build/outputs/apk/debug/app-debug.apk
test -s "$APK"
adb shell wm size 390x844
adb shell settings put system font_scale 1.0
adb install -r "$APK"
adb shell ping -c 1 -W 5 v2fun.ai > v2fun/shots/emulator-network-ping.txt 2>&1 || true
adb shell dumpsys connectivity > v2fun/shots/emulator-connectivity.txt
adb shell getprop net.dns1 > v2fun/shots/emulator-dns1.txt
adb logcat -c
adb shell am start -n com.instinct.v2fun/.MainActivity
sleep 45
adb shell uiautomator dump /sdcard/v2fun-home.xml >/dev/null 2>&1
adb shell cat /sdcard/v2fun-home.xml > v2fun/shots/home-ui.xml
adb exec-out screencap -p > v2fun/shots/01-home.png
adb shell logcat -d -s V2FUNWebView:E > v2fun/shots/webview-error.log

# Confirm the app shell visibly offers an external-browser route.
grep -F 'Open V2FUN in browser' v2fun/shots/home-ui.xml

# Open the site's sign-in view. Do not enter credentials or submit an account form.
adb shell input tap 284 104
sleep 8
adb shell uiautomator dump /sdcard/v2fun-login.xml >/dev/null 2>&1
adb shell cat /sdcard/v2fun-login.xml > v2fun/shots/login-ui.xml
adb exec-out screencap -p > v2fun/shots/02-login.png

# Locate and tap the site's Google option from its accessibility bounds.
read -r GOOGLE_X GOOGLE_Y < <(python3 - v2fun/shots/login-ui.xml <<'PY'
import re, sys, xml.etree.ElementTree as ET
root=ET.parse(sys.argv[1]).getroot()
candidates=[]
for node in root.iter('node'):
    text=(node.attrib.get('text','')+' '+node.attrib.get('content-desc','')).lower()
    if 'google' not in text:
        continue
    m=re.fullmatch(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]',node.attrib.get('bounds',''))
    if not m:
        continue
    x1,y1,x2,y2=map(int,m.groups())
    area=(x2-x1)*(y2-y1)
    candidates.append((0 if node.attrib.get('clickable')=='true' else 1,area,(x1+x2)//2,(y1+y2)//2,text))
if not candidates:
    raise SystemExit('No accessible Google sign-in option found in login UI')
candidates.sort()
print(candidates[0][2],candidates[0][3])
PY
)
adb shell input tap "$GOOGLE_X" "$GOOGLE_Y"
sleep 3
adb shell uiautomator dump /sdcard/v2fun-google-handoff.xml >/dev/null 2>&1
adb shell cat /sdcard/v2fun-google-handoff.xml > v2fun/shots/google-handoff-ui.xml
adb exec-out screencap -p > v2fun/shots/03-google-browser-handoff.png
grep -F 'Google sign-in' v2fun/shots/google-handoff-ui.xml
grep -F 'Open V2FUN in browser' v2fun/shots/google-handoff-ui.xml
grep -F 'Continue with email/password' v2fun/shots/google-handoff-ui.xml

# Return to the site's email/password form without signing in.
read -r EMAIL_X EMAIL_Y < <(python3 - v2fun/shots/google-handoff-ui.xml <<'PY'
import re, sys, xml.etree.ElementTree as ET
root=ET.parse(sys.argv[1]).getroot()
for node in root.iter('node'):
    text=(node.attrib.get('text','')+' '+node.attrib.get('content-desc','')).lower()
    if 'continue with email/password' in text:
        m=re.fullmatch(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]',node.attrib.get('bounds',''))
        if m:
            x1,y1,x2,y2=map(int,m.groups())
            print((x1+x2)//2,(y1+y2)//2)
            break
else:
    raise SystemExit('Email/password return button not found in Google handoff')
PY
)
adb shell input tap "$EMAIL_X" "$EMAIL_Y"
sleep 2
adb shell input tap 347 218
sleep 3

# Open the mobile navigation and select its first internal page to create WebView history.
adb shell input tap 362 104
sleep 3
adb exec-out screencap -p > v2fun/shots/04-menu.png
adb shell input tap 55 220
sleep 15
adb shell uiautomator dump /sdcard/v2fun-route.xml >/dev/null 2>&1
adb shell cat /sdcard/v2fun-route.xml > v2fun/shots/route-ui.xml
adb exec-out screencap -p > v2fun/shots/05-internal-page.png

# System Back should return through in-WebView history without closing the activity.
adb shell input keyevent 4
sleep 8
adb shell uiautomator dump /sdcard/v2fun-back.xml >/dev/null 2>&1
adb shell cat /sdcard/v2fun-back.xml > v2fun/shots/back-ui.xml
adb exec-out screencap -p > v2fun/shots/06-back.png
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
adb exec-out screencap -p > v2fun/shots/07-rotation.png
adb shell settings put system user_rotation 0
adb shell settings put system accelerometer_rotation 1
stat -c 'APK bytes: %s' "$APK" | tee v2fun/shots/apk-size.txt
md5sum "$APK" | tee v2fun/shots/apk-md5.txt
sha256sum "$APK" | tee v2fun/shots/apk-sha256.txt
