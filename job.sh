#!/bin/bash
# Quran app emulator proof harness (v2).
# Fetched by .github/workflows/proof.yml on every run.
# Modes: probe | repair | sweep-fares | sweep-basit
set +e
mkdir -p shots
exec > >(tee -a shots/run.log) 2>&1
echo "START $(date -u +%Y-%m-%dT%H:%M:%SZ)"
H=$(md5sum "$0" | cut -d' ' -f1)
MODE="${MODE:-}"
if [ -z "$MODE" ]; then
  for m in probe repair sweep-fares sweep-basit icon dl-bg dl-keep dl-notif read notif2 play2; do
    [ -f "shots/MODE-$m" ] && MODE=$m
  done
fi
echo "job $H mode=${MODE:-none}"
if [ -z "$MODE" ]; then echo "NO MODE REQUESTED - exiting without touching the emulator"; exit 0; fi

APK_URL="https://drive.usercontent.google.com/download?id=109upnj1HFJgTjTBF_HHw_HvOxmnu3_id&export=download&confirm=t"
APK_MD5="d547b17b35c370679abba06074dc8244"
PKG=com.instinct.quran3
ACT=com.instinct.quran3/com.instinct.quran2.MainActivity
STAGE=/sdcard/Android/data/$PKG/files/Music/staging
LIB=/data/data/$PKG/files/quran
export ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-$ANDROID_HOME}"
export ANDROID_AVD_HOME="$HOME/.android/avd"
mkdir -p "$ANDROID_AVD_HOME"
export PATH="$ANDROID_SDK_ROOT/platform-tools:$ANDROID_SDK_ROOT/emulator:$ANDROID_SDK_ROOT/cmdline-tools/latest/bin:$PATH"
SDKMAN="$(command -v sdkmanager || echo $ANDROID_SDK_ROOT/cmdline-tools/latest/bin/sdkmanager)"
AVDMAN="$(command -v avdmanager || echo $ANDROID_SDK_ROOT/cmdline-tools/latest/bin/avdmanager)"
EMU="$ANDROID_SDK_ROOT/emulator/emulator"

echo "=== fetch apk"
if [ -f apk/quran-debug.apk ]; then
  cp apk/quran-debug.apk app.apk
  { echo "using the apk committed in the repo"; md5sum app.apk; ls -l app.apk; } | tee shots/apk.txt
else
  curl -sSL --retry 3 --max-time 300 -o app.apk "$APK_URL"
  GOT=$(md5sum app.apk | cut -d' ' -f1)
  echo "apk md5=$GOT want=$APK_MD5" | tee shots/apk.txt
  if [ "$GOT" != "$APK_MD5" ]; then echo "APK MISMATCH - stopping"; exit 1; fi
fi

echo "=== sdk + avd"
yes | "$SDKMAN" --licenses > shots/licenses.log 2>&1
"$SDKMAN" --install "platform-tools" "emulator" "system-images;android-35;google_apis;x86_64" > shots/sdk.log 2>&1 || { echo SDKFAIL; tail -30 shots/sdk.log; exit 1; }
echo no | "$AVDMAN" create avd -n t -k "system-images;android-35;google_apis;x86_64" --force > shots/avd.log 2>&1

echo "=== kvm"
echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm4all.rules > /dev/null
sudo udevadm control --reload-rules >> shots/boot.log 2>&1
sudo udevadm trigger --name-match=kvm >> shots/boot.log 2>&1
sudo chmod 666 /dev/kvm >> shots/boot.log 2>&1
if [ -r /dev/kvm ] && [ -w /dev/kvm ]; then ACCEL="-accel on"; else ACCEL="-accel off"; export ANDROID_I_WANT_MY_TCG=yes; fi
echo "ACCEL=$ACCEL" | tee -a shots/boot.log

echo "=== boot emulator (guest internet needs the dns flag)"
nohup "$EMU" -avd t -no-window -no-audio -no-boot-anim -no-snapshot -no-metrics -skin 1080x2400 \
  -dns-server 8.8.8.8,1.1.1.1 -netdelay none -netspeed full -gpu swiftshader_indirect $ACCEL \
  -camera-back none -camera-front none > shots/emu.log 2>&1 &
adb start-server >> shots/boot.log 2>&1
ok=0
for i in $(seq 1 150); do
  if adb shell getprop sys.boot_completed 2>/dev/null | grep -q 1; then ok=1; echo "BOOTED at $((i*5))s" | tee -a shots/boot.log; break; fi
  sleep 5
done
if [ "$ok" != 1 ]; then echo BOOTFAIL; tail -40 shots/emu.log; exit 1; fi
adb root >> shots/boot.log 2>&1
sleep 6
adb shell wm size >> shots/boot.log 2>&1
echo "=== guest net check"
adb shell ping -c 2 -W 3 8.8.8.8 > shots/net.txt 2>&1; echo "ping rc=$?"
adb shell "getprop net.dns1" >> shots/net.txt 2>&1

echo "=== install"
adb install -r app.apk > shots/install.txt 2>&1; echo "install rc=$?"; cat shots/install.txt
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS > /dev/null 2>&1

# ---------- ui + media helpers ----------
cat > /tmp/tap.py <<'PY'
import sys, re
needle = sys.argv[1]
xml = open('/tmp/ui.xml', encoding='utf-8', errors='ignore').read()
exact, part = [], []
for m in re.finditer(r'<node[^>]*>', xml):
    s = m.group(0)
    t = re.search(r'text="([^"]*)"', s)
    if not t or not t.group(1).strip():
        t = re.search(r'content-desc="([^"]*)"', s)
    b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', s)
    if not (t and b):
        continue
    txt = t.group(1)
    x1, y1, x2, y2 = map(int, b.groups())
    c = ((x1 + x2) // 2, (y1 + y2) // 2)
    if txt.strip() == needle:
        exact.append(c)
    elif needle in txt:
        part.append(c)
r = exact or part
if r:
    print(r[0][0], r[0][1])
PY

cat > /tmp/n2n.py <<'N2N'
import sys, re
MARKS = re.compile('[\u0610-\u061A\u064B-\u065F\u0670\u06D6-\u06ED\u0640\u0653\u0654\u0655]')
def norm(x):
    x = MARKS.sub('', x)
    x = re.sub(r'^سورة\s*', '', x).strip()
    x = re.sub(r'\s+', ' ', x)
    for a, b in [('أ','ا'),('إ','ا'),('آ','ا'),('ٱ','ا'),('ؤ','و'),('ئ','ي'),('ء','')]:
        x = x.replace(a, b)
    return x.strip()
NAMES = {
  "الفاتحة": 1,
  "البقرة": 2,
  "ال عمران": 3,
  "النسا": 4,
  "المايدة": 5,
  "الانعام": 6,
  "الاعراف": 7,
  "الانفال": 8,
  "التوبة": 9,
  "يونس": 10,
  "هود": 11,
  "يوسف": 12,
  "الرعد": 13,
  "ابراهيم": 14,
  "الحجر": 15,
  "النحل": 16,
  "الاسرا": 17,
  "الكهف": 18,
  "مريم": 19,
  "طه": 20,
  "الانبيا": 21,
  "الحج": 22,
  "المومنون": 23,
  "النور": 24,
  "الفرقان": 25,
  "الشعرا": 26,
  "النمل": 27,
  "القصص": 28,
  "العنكبوت": 29,
  "الروم": 30,
  "لقمان": 31,
  "السجدة": 32,
  "الاحزاب": 33,
  "سبا": 34,
  "فاطر": 35,
  "يس": 36,
  "الصافات": 37,
  "ص": 38,
  "الزمر": 39,
  "غافر": 40,
  "فصلت": 41,
  "الشورى": 42,
  "الزخرف": 43,
  "الدخان": 44,
  "الجاثية": 45,
  "الاحقاف": 46,
  "محمد": 47,
  "الفتح": 48,
  "الحجرات": 49,
  "ق": 50,
  "الذاريات": 51,
  "الطور": 52,
  "النجم": 53,
  "القمر": 54,
  "الرحمن": 55,
  "الواقعة": 56,
  "الحديد": 57,
  "المجادلة": 58,
  "الحشر": 59,
  "الممتحنة": 60,
  "الصف": 61,
  "الجمعة": 62,
  "المنافقون": 63,
  "التغابن": 64,
  "الطلاق": 65,
  "التحريم": 66,
  "الملك": 67,
  "القلم": 68,
  "الحاقة": 69,
  "المعارج": 70,
  "نوح": 71,
  "الجن": 72,
  "المزمل": 73,
  "المدثر": 74,
  "القيامة": 75,
  "الانسان": 76,
  "المرسلات": 77,
  "النبا": 78,
  "النازعات": 79,
  "عبس": 80,
  "التكوير": 81,
  "الانفطار": 82,
  "المطففين": 83,
  "الانشقاق": 84,
  "البروج": 85,
  "الطارق": 86,
  "الاعلى": 87,
  "الغاشية": 88,
  "الفجر": 89,
  "البلد": 90,
  "الشمس": 91,
  "الليل": 92,
  "الضحى": 93,
  "الشرح": 94,
  "التين": 95,
  "العلق": 96,
  "القدر": 97,
  "البينة": 98,
  "الزلزلة": 99,
  "العاديات": 100,
  "القارعة": 101,
  "التكاثر": 102,
  "العصر": 103,
  "الهمزة": 104,
  "الفيل": 105,
  "قريش": 106,
  "الماعون": 107,
  "الكوثر": 108,
  "الكافرون": 109,
  "النصر": 110,
  "المسد": 111,
  "الاخلاص": 112,
  "الفلق": 113,
  "الناس": 114
}
MAP = {norm(k): v for k, v in NAMES.items()}
raw = sys.stdin.read()
raw = raw.split(',')[0]
print(MAP.get(norm(raw), '?'))
N2N

dump() {
  for t in 1 2 3; do
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
    adb shell cat /sdcard/ui.xml > /tmp/ui.xml 2>/dev/null
    [ -s /tmp/ui.xml ] && return 0
    sleep 1
  done
  : > /tmp/ui.xml
  return 1
}
coord() { dump; python3 /tmp/tap.py "$1"; }
has_text() { grep -q "text=\"$1\"" /tmp/ui.xml 2>/dev/null; }
tap_text() {
  c=$(coord "$1")
  if [ -z "$c" ]; then echo "NOTFOUND $1"; return 1; fi
  set -- $c
  adb shell input tap "$1" "$2" >/dev/null 2>&1
  sleep 2
  return 0
}
tap_wait() {
  for i in 1 2 3; do
    tap_text "$1" && return 0
    sleep 2
  done
  return 1
}
shot() { adb exec-out screencap -p > "shots/$1.png" 2>/dev/null; echo "SHOT $1"; }
wait_adb() {
  for i in $(seq 1 40); do
    if [ "$(adb get-state 2>/dev/null)" = "device" ]; then return 0; fi
    echo "adb not ready ($i): $(adb get-state 2>&1 | head -1)"
    sleep 3
  done
  echo "ADB NEVER CAME BACK"
  return 1
}
uitxt() { dump; cp /tmp/ui.xml "shots/ui-$1.xml"; echo "UIDUMP $1"; }
alltext() { grep -o 'text="[^"]*"' /tmp/ui.xml | grep -v 'text=""' | sed 's/^text="//; s/"$//' | head -60; }

# media session of our package only
msess() { adb shell dumpsys media_session 2>/dev/null | grep -A26 "quran com.instinct.quran3" | head -30; }
st() { msess | grep -o 'state=[A-Z]*([0-9]*)' | head -1 | sed 's/.*(\([0-9]*\)).*/\1/'; }
pos() { msess | grep -o 'position=[0-9]*' | head -1 | cut -d= -f2; }
meta_line() { msess | grep -o 'metadata: size=[0-9]*, description=.*' | head -1; }
meta_name() { meta_line | sed 's/.*description=//; s/, .*//'; }
meta_artist() { meta_line | sed 's/.*description=[^,]*, //; s/, .*//'; }
surah_num() { printf '%s' "$1" | python3 /tmp/n2n.py; }

# ---------- navigation ----------
# 7.6 home is the player screen; the surah list and its download controls live behind القرآن.
on_list() { dump; has_text "تنزيل الكل" || has_text "إيقاف التنزيل"; }
on_player() { dump; has_text "القرآن الكريم" && ! has_text "تنزيل الكل"; }
open_list() {
  if on_list; then echo "LIST already"; return 0; fi
  tap_text "القرآن"
  sleep 3
  if on_list; then echo "LIST via القرآن"; return 0; fi
  tap_text "القرآن"; sleep 3
  if on_list; then echo "LIST via القرآن x2"; return 0; fi
  echo "no list yet - relaunching the app once"
  launch_home
  tap_text "القرآن"; sleep 4
  if on_list; then echo "LIST via relaunch"; return 0; fi
  echo "LIST NOT REACHED"
  cp /tmp/ui.xml shots/err-list.xml
  shot err-list
  return 1
}
open_player() {
  if on_player; then echo "PLAYER already"; return 0; fi
  tap_text "المشغل"
  sleep 3
  if on_player; then echo "PLAYER via المشغل"; return 0; fi
  adb shell am force-stop $PKG >/dev/null 2>&1
  sleep 2
  adb shell am start -W -n $ACT >/dev/null 2>&1
  sleep 12
  if on_player; then echo "PLAYER via relaunch"; return 0; fi
  echo "PLAYER NOT REACHED"
  cp /tmp/ui.xml shots/err-player.xml
  shot err-player
  return 1
}
launch_home() {
  adb shell am force-stop $PKG >/dev/null 2>&1
  sleep 2
  adb shell am start -W -n $ACT >/dev/null 2>&1
  sleep 12
  dump
}
launch_surah() { # $1 = surah number
  adb shell am force-stop $PKG >/dev/null 2>&1
  sleep 2
  adb shell am start -W -n $ACT --ei surah "$1" >/dev/null 2>&1
}

# ---------- library ----------
lib_count() { adb shell "ls -1 $LIB/$1 2>/dev/null | grep -c '\.enc'" 2>/dev/null | tr -dc '0-9'; }
lib_sizes() { adb shell "ls -l $LIB/$1 2>/dev/null" 2>/dev/null; }
file_size() { adb shell "stat -c %s $1 2>/dev/null" 2>/dev/null | tr -dc '0-9'; }

pick_reciter() { # $1 = reciter display name; chosen from the HOME screen and verified there
  launch_home
  tap_text "القارئ" || { echo "RECITER BUTTON MISSING"; return 1; }
  sleep 3
  uitxt reciter
  shot reciter
  tap_text "$1" || { echo "RECITER $1 NOT IN LIST"; return 1; }
  sleep 4
  launch_home
  uitxt after-reciter
  if grep -q "$1" /tmp/ui.xml; then
    echo "RECITER set $1 (home screen shows it)"
    return 0
  fi
  echo "RECITER SWITCH DID NOT TAKE - one retry"
  tap_text "القارئ" >/dev/null 2>&1; sleep 3
  tap_text "$1" >/dev/null 2>&1; sleep 4
  launch_home; uitxt after-reciter2
  if grep -q "$1" /tmp/ui.xml; then echo "RECITER set $1 on retry"; return 0; fi
  echo "RECITER SWITCH FAILED"
  return 1
}

download_all() { # $1 = rec id
  launch_home
  open_list || return 1
  uitxt list-before-download
  tap_text "تنزيل الكل" || { echo "NO تنزيل الكل"; return 1; }
  sleep 3
  uitxt dl-dialog
  shot dl-dialog
  if ! tap_text "ابدأ"; then echo "NO ابدأ BUTTON - continuing, the download may already have started"; fi
  echo "DOWNLOAD STARTED for $1"
  sleep 8
  shot dl-started
  return 0
}

wait_library() { # $1 = rec, $2 = target count, $3 = max polls
  local rec=$1 want=${2:-114} max=${3:-180} n=0 i
  for i in $(seq 1 $max); do
    n=$(lib_count $rec)
    [ -z "$n" ] && n=0
    echo "poll $i stored=$n/$want"
    if [ "$n" -ge "$want" ]; then echo "LIBRARY READY $rec $n"; return 0; fi
    if [ $((i % 6)) = 0 ]; then
      open_list >/dev/null 2>&1
      dump
      grep -o 'text="محفوظة[^"]*"' /tmp/ui.xml | head -1
      shot lib-$rec
    fi
    sleep 20
  done
  echo "LIBRARY INCOMPLETE $rec only $n of $want"
  return 1
}

push_shots() { # $1 = message
  git add -A shots > /dev/null 2>&1
  git -c user.name=bot -c user.email=bot@users.noreply.github.com commit -m "$1 [skip ci]" > /dev/null 2>&1
  timeout 120 git push > /dev/null 2>&1
  echo "PUSHED $1"
}

# ================= probe: learn the real 7.6 layout and the real app state =================
if [ "$MODE" = "probe" ]; then
  echo "=== PROBE app state"
  {
    echo "--- version"; adb shell dumpsys package $PKG | grep -E "versionName|versionCode|firstInstallTime" | head -5
    echo "--- data dir"; adb shell "ls -la /data/data/$PKG" 2>&1
    echo "--- files"; adb shell "ls -la /data/data/$PKG/files" 2>&1
    echo "--- files/quran"; adb shell "ls -la /data/data/$PKG/files/quran" 2>&1
    echo "--- shared_prefs"; adb shell "ls -la /data/data/$PKG/shared_prefs" 2>&1
    for f in $(adb shell "ls /data/data/$PKG/shared_prefs" 2>/dev/null | tr -d '\r'); do
      echo "--- prefs $f"; adb shell "cat /data/data/$PKG/shared_prefs/$f" 2>&1
    done
    echo "--- jobscheduler"; adb shell dumpsys jobscheduler 2>/dev/null | grep -B2 -A8 "$PKG" | head -40
    echo "--- staging"; adb shell "ls -la $STAGE" 2>&1
  } > shots/probe-state.txt 2>&1
  cat shots/probe-state.txt

  echo "=== PROBE screens"
  # The dialogs live on the player home (القارئ / الأحاديث / إصلاح / تشخيص).
  # The list is behind القرآن and is the only place with تنزيل الكل and المشغل.
  # Walk each dialog from the player home and verify the return before the next tap.
  launch_home
  uitxt p1-home; shot p1-home; echo "--- HOME TEXTS"; alltext
  for pair in "القارئ:p3-reciter" "الأحاديث:p4-hadith" "إصلاح:p5-repair" "تشخيص:p6-diag"; do
    btn=${pair%%:*}; name=${pair##*:}
    echo "=== tap $btn from the player home"
    if tap_text "$btn"; then
      sleep 5
      uitxt $name; shot $name
      echo "--- $name TEXTS"; alltext
      adb shell input keyevent 4; sleep 3
      dump
      if has_text "القرآن الكريم" && ! has_text "تنزيل الكل"; then echo "back on player home"; else
        echo "not on the player home after $btn, relaunching"; launch_home
      fi
    else
      echo "$btn NOT FOUND on the player home"; uitxt err-$name
    fi
  done
  echo "=== tap القرآن -> the list screen"
  if tap_text "القرآن"; then
    sleep 4
    uitxt p2-list; shot p2-list; echo "--- LIST TEXTS"; alltext
    dump; echo "list surah rows in the hierarchy: $(grep -o 'text="[0-9]*\. ' /tmp/ui.xml | wc -l)"
    if tap_text "المشغل"; then sleep 4; uitxt p7-player; shot p7-player; echo "--- PLAYER TEXTS"; alltext; fi
  else
    echo "القرآن NOT FOUND"; uitxt err-list
  fi
  echo "=== PROBE one-surah download"
  open_list || echo "list unreachable"
  # first per-surah download button
  tap_text "تنزيل" && echo "tapped تنزيل"
  sleep 20
  echo "stored now: $(lib_count fares)"
  for w in $(seq 1 15); do
    n=$(lib_count fares); echo "dl poll $w stored=$n"
    [ "${n:-0}" -ge 1 ] && break
    sleep 10
  done
  adb shell "ls -l $LIB/fares" > shots/probe-library.txt 2>&1
  cat shots/probe-library.txt

  echo "=== PROBE playback of surah 1"
  launch_surah 1
  for i in $(seq 1 8); do
    sleep 3
    echo "t$i state=$(st) pos=$(pos) meta=[$(meta_line)]"
  done
  adb shell dumpsys media_session > shots/probe-media.txt 2>&1
  sed -n '/quran com.instinct.quran3/,/^    [A-Za-z]/p' shots/probe-media.txt | head -25
  shot probe-player
  uitxt probe-player
  adb shell dumpsys notification --noredact > shots/probe-notif.txt 2>&1
  grep -a -c "quran2" shots/probe-notif.txt
  push_shots "probe"
  echo "DONE-PROBE"
  exit 0
fi

# ================= screens: the five acceptance shots =================
if [ "$MODE" = "screens" ]; then
  echo "=== SCREENS: list top, list bottom, player playing, mid-download, reciter, hadith, repair"
  adb shell wm size 1080x2400
  adb shell wm density 480
  sleep 4
  adb shell wm density
  adb shell wm size
  echo "wm size: $(adb shell wm size | tr -d '\r')  density: $(adb shell wm density | tr -d '\r')"
  launch_home
  shot s1-home
  if open_list; then
    shot s2-list-top
    dump
    echo "rows visible at top: $(grep -o 'text=\"[0-9]*\. ' /tmp/ui.xml | wc -l)"
    for i in $(seq 1 14); do adb shell input swipe 540 1900 540 400 250 >/dev/null 2>&1; sleep 1; done
    sleep 2
    dump; cp /tmp/ui.xml shots/s3-list-bottom.xml; shot s3-list-bottom
    echo "rows visible at bottom: $(grep -o 'text=\"[0-9]*\. ' /tmp/ui.xml | wc -l)"
    echo "last rows on screen:"; grep -o 'text="[0-9]*\. [^"]*"' /tmp/ui.xml | tail -4
  else
    echo "SCREENS: the list screen did not open"
  fi
  open_player
  tap_text "القارئ" && { sleep 4; shot s4-reciter; uitxt s4-reciter; echo "--- RECITER:"; alltext; adb shell input keyevent 4; sleep 2; }
  open_player
  tap_text "الأحاديث" && { sleep 4; shot s5-hadith; uitxt s5-hadith; echo "--- HADITH:"; alltext; adb shell input keyevent 4; sleep 2; }
  open_player
  tap_text "إصلاح" && { sleep 6; shot s6-repair; uitxt s6-repair; echo "--- REPAIR:"; alltext; adb shell input keyevent 4; sleep 2; }
  echo "=== SCREENS: download-all, then catch it mid-download"
  if download_all fares; then
    sleep 18
    shot s7-mid-download
    dump; echo "--- MID DOWNLOAD:"; grep -o 'text="[^"]*"' /tmp/ui.xml | grep -v 'text=""' | head -8
    for w in $(seq 1 40); do
      n=$(lib_count fares); echo "dl $w stored=$n"
      [ "${n:-0}" -ge 1 ] && break
      sleep 15
    done
  fi
  echo "=== SCREENS: play a stored surah and show the clock moving"
  launch_surah 1
  for w in $(seq 1 15); do sleep 2; s1=$(st); [ "$s1" = "3" ] && break; done
  p1=$(pos); sleep 8; p2=$(pos)
  shot s8-playing
  dump; echo "--- PLAYER:"; alltext
  echo "SCREENS playback: state=$(st) pos1=$p1 pos2=$p2 surah=[$(meta_name)] reciter=[$(meta_artist)]"
  adb shell dumpsys media_session > shots/s8-media.txt 2>&1
  push_shots "screens"
  echo "DONE-SCREENS"
  exit 0
fi

# ================= repair: PROOF8 then PROOF9 =================
if [ "$MODE" = "repair" ]; then
  REC=fares
  download_all $REC || { echo "download could not start"; push_shots "repair-nodl"; exit 1; }
  # PROOF8/9 only need the containers they corrupt, so wait for a dozen and stop the queue
  for w in $(seq 1 45); do
    n=$(lib_count $REC); echo "prep $w stored=${n:-0}"
    [ "${n:-0}" -ge 12 ] && break
    sleep 10
  done
  open_list >/dev/null 2>&1
  tap_text "إيقاف التنزيل" >/dev/null 2>&1
  sleep 3
  echo "prep stopped with $(lib_count $REC) stored"
  # the schedule result is persisted by the app so it can be read even when logcat has rolled over
  adb shell "cat /data/data/$PKG/shared_prefs/repair.xml" > shots/08-schedule.txt 2>&1
  echo "--- repair prefs:"; cat shots/08-schedule.txt
  adb shell "dumpsys jobscheduler | grep -i $PKG" > shots/08-jobs-grep.txt 2>&1
  echo "--- jobscheduler grep:"; cat shots/08-jobs-grep.txt
  push_shots "repair-library-ready"

  echo "=== PROOF 8: scheduled 12h repair"
  f3=$LIB/$REC/003.enc; f7=$LIB/$REC/007.enc; f11=$LIB/$REC/011.enc
  b3=$(file_size $f3); b7=$(file_size $f7); b11=$(file_size $f11)
  echo "PROOF8 before 003=$b3 007=$b7 011=$b11" | tee shots/08-before.txt
  adb shell "cp $f3 /sdcard/03.bak; head -c 30000 /sdcard/03.bak > $f3"
  adb shell "cp $f7 /sdcard/07.bak; dd if=/dev/zero of=$f7 bs=1024 count=8 conv=notrunc"
  adb shell "cp $f11 /sdcard/11.bak; printf 'XXXX' | dd of=$f11 bs=1 seek=0 conv=notrunc"
  c3=$(file_size $f3); c7=$(file_size $f7); c11=$(file_size $f11)
  echo "PROOF8 corrupted 003=$c3 007=$c7 011=$c11" | tee -a shots/08-before.txt
  wait_adb || echo "PROOF8 continuing with an offline device"
  adb shell dumpsys jobscheduler > /tmp/jobs1.txt 2>&1
  grep "$PKG" /tmp/jobs1.txt | head -20 > shots/08-jobs-before.txt
  cat shots/08-jobs-before.txt
  jobid=$(grep "$PKG" /tmp/jobs1.txt | grep -o 'JOB #u0a[0-9]*/[0-9]*' | head -1 | sed 's#.*/##')
  if [ -z "$jobid" ]; then jobid=4207; echo "PROOF8 no job in dumpsys, falling back to the known id 4207"; fi
  echo "PROOF8 jobid=[$jobid]"
  adb shell dumpsys jobscheduler > shots/08-jobs-full.txt 2>&1
  adb shell logcat -c > /dev/null 2>&1
  wait_adb
  if [ -n "$jobid" ]; then adb shell cmd jobscheduler run -f $PKG $jobid > shots/08-run1.txt 2>&1; cat shots/08-run1.txt; else echo "NO JOB SCHEDULED" | tee shots/08-run1.txt; fi
  r3=0; r7=0; r11=0
  for w in $(seq 1 45); do
    sleep 8
    wait_adb > /dev/null 2>&1
    r3=$(file_size $f3); r7=$(file_size $f7); r11=$(file_size $f11)
    echo "PROOF8 poll $w 003=$r3 007=$r7 011=$r11"
    if [ "${r3:-0}" -gt 100000 ] && [ "${r7:-0}" -gt 100000 ] && [ "${r11:-0}" -gt 100000 ]; then echo "PROOF8 REPAIRED at poll $w"; break; fi
  done
  echo "PROOF8 after 003=$r3 007=$r7 011=$r11" | tee -a shots/08-before.txt
  adb shell "ls -l $f3 $f7 $f11" > shots/08-after.txt 2>&1; cat shots/08-after.txt
  adb shell "cat /data/data/$PKG/shared_prefs/repair.xml" > shots/08-schedule-after.txt 2>&1
  echo "--- repair prefs after the first pass"; cat shots/08-schedule-after.txt
  adb shell logcat -d -t 1500 > shots/08-logcat1.txt 2>&1
  grep -a -iE "repair|إصلاح|quran2" shots/08-logcat1.txt | tail -20

  echo "=== PROOF8 second pass"
  adb shell dumpsys jobscheduler > /tmp/jobs2.txt 2>&1
  grep "$PKG" /tmp/jobs2.txt | head -20 > shots/08-jobs-mid.txt; cat shots/08-jobs-mid.txt
  jobid2=$(grep "$PKG" /tmp/jobs2.txt | grep -o '/[0-9]*: ' | head -1 | tr -dc '0-9')
  echo "PROOF8 jobid2=[$jobid2]"
  if [ -n "$jobid2" ]; then adb shell cmd jobscheduler run -f $PKG $jobid2 > shots/08-run2.txt 2>&1; cat shots/08-run2.txt; fi
  sleep 40
  adb shell dumpsys jobscheduler > /tmp/jobs3.txt 2>&1
  grep "$PKG" /tmp/jobs3.txt | head -20 > shots/08-jobs-after.txt; cat shots/08-jobs-after.txt
  adb shell logcat -d -t 1200 > shots/08-logcat2.txt 2>&1
  grep -a -iE "repair|إصلاح|quran2" shots/08-logcat2.txt | tail -15
  adb shell "cat /data/data/$PKG/shared_prefs/repair.xml" > shots/08-schedule-after2.txt 2>&1
  echo "--- repair prefs after the second pass"; cat shots/08-schedule-after2.txt
  s3=$(file_size $f3); s7=$(file_size $f7); s11=$(file_size $f11)
  echo "PROOF8 sizes after second pass 003=$s3 007=$s7 011=$s11"
  open_player
  tap_text "إصلاح"; sleep 8; uitxt 08-repair-dialog; shot 08-repair-dialog
  echo "--- repair dialog texts"; alltext
  open_player
  dump; grep -o 'text="إصلاح[^"]*"' /tmp/ui.xml | head -3 > shots/08-status.txt; cat shots/08-status.txt
  push_shots "proof8"

  echo "=== PROOF 9: startup self-check"
  f20=$LIB/$REC/005.enc; f25=$LIB/$REC/009.enc
  b20=$(file_size $f20); b25=$(file_size $f25)
  echo "PROOF9 before 005=$b20 009=$b25" | tee shots/09-before.txt
  adb shell "cp $f20 /sdcard/05.bak; dd if=/dev/zero of=$f20 bs=1 count=40 conv=notrunc"
  adb shell "cp $f25 /sdcard/09.bak; dd if=/dev/zero of=$f25 bs=1 count=64 conv=notrunc"
  echo "PROOF9 corrupted 005=$(file_size $f20) 009=$(file_size $f25)" | tee -a shots/09-before.txt
  UID9=$(adb shell stat -c %u /data/data/$PKG 2>/dev/null | tr -dc '0-9')
  echo "PROOF9 uid=$UID9"
  adb shell am force-stop $PKG > /dev/null 2>&1; sleep 3
  adb shell "ls -la /data/data/$PKG/shared_prefs" > shots/09-prefs-before.txt 2>&1; cat shots/09-prefs-before.txt
  printf '%s\n' "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>" "<map>" "    <int name=\"attempts\" value=\"2\" />" "</map>" > /tmp/selfcheck.xml
  adb push /tmp/selfcheck.xml /data/data/$PKG/shared_prefs/selfcheck.xml > shots/09-push.txt 2>&1; cat shots/09-push.txt
  adb shell "chown $UID9:$UID9 /data/data/$PKG/shared_prefs/selfcheck.xml; chmod 660 /data/data/$PKG/shared_prefs/selfcheck.xml" 2>&1
  adb shell "cat /data/data/$PKG/shared_prefs/selfcheck.xml" > shots/09-marker.txt 2>&1; cat shots/09-marker.txt
  adb shell am start -W -n $ACT > /dev/null 2>&1
  sleep 16
  open_player
  tap_text "تشخيص"; sleep 8; uitxt 09-selfcheck-dialog; shot 09-selfcheck-dialog
  echo "--- selfcheck dialog texts"; alltext
  grep -o 'text="[^"]*"' /tmp/ui.xml | grep -E "الفحص|حُذف|أُصلح|وضع نظيف|مفتاح|الأحاديث|تالفة|سليمة" > shots/09-selfcheck.txt
  cat shots/09-selfcheck.txt
  adb shell "cat /data/data/$PKG/shared_prefs/selfcheck.xml" > shots/09-prefs-after.xml 2>&1
  cat shots/09-prefs-after.xml
  adb shell "ls -la /data/data/$PKG/shared_prefs" > shots/09-prefs-dir-after.txt 2>&1
  a20=$(file_size $f20); a25=$(file_size $f25)
  [ -z "$a20" ] && a20=GONE; [ -z "$a25" ] && a25=GONE
  echo "PROOF9 after 005=$a20 009=$a25"
  adb shell "ls -l $f20 $f25" > shots/09-after.txt 2>&1; cat shots/09-after.txt
  adb shell logcat -d -t 800 > shots/09-logcat.txt 2>&1
  grep -a -iE "selfcheck|self-check|الفحص|quran2" shots/09-logcat.txt | tail -20
  adb shell am force-stop $PKG > /dev/null 2>&1
  push_shots "proof9"
  echo "DONE-REPAIR"
  exit 0
fi

# ================= background / download / kill probes =================
if [ "$MODE" = "probe-bg" ]; then
  REC=fares
  echo "=== PROBE-BG: playing while downloading, playback in the background, reminders after a kill"
  download_all $REC || echo "download could not start"
  sleep 5
  launch_surah 3
  sleep 6
  s=$(st); p1=$(pos); name=$(meta_name); raw=$(meta_line)
  sleep 12
  p2=$(pos); n1=$(lib_count $REC)
  echo "DLPLAY surah3 state=$s name=$name pos=$p1->$p2 stored=$n1 raw=[$raw]"
  echo "DLPLAY queue still running: $(dump 2>/dev/null; grep -o 'text="جاري التحميل[^"]*"' /tmp/ui.xml | head -2)"
  adb shell input keyevent 3; sleep 3
  b1=$(pos); bs1=$(st); sleep 20; b2=$(pos); bs2=$(st)
  echo "BG home state=$bs1->$bs2 pos=$b1->$b2"
  adb shell input keyevent 26; sleep 3
  c1=$(pos); cs1=$(st); sleep 30; c2=$(pos); cs2=$(st)
  echo "BG screenoff state=$cs1->$cs2 pos=$c1->$c2"
  adb shell input keyevent 26; sleep 2
  adb shell am start -n $ACT > /dev/null 2>&1; sleep 6
  d1=$(pos); ds1=$(st)
  echo "BG back state=$ds1 pos=$d1"
  adb shell dumpsys media_session > shots/bg-session.txt 2>&1
  grep -a -A6 "$PKG" shots/bg-session.txt | head -25
  # 4. the hadith reminder: a system alarm that must fire and notify even with the app killed
  adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS > /dev/null 2>&1
  adb shell "dumpsys package $PKG | grep -A2 POST_NOTIFICATIONS" > shots/notif-permission.txt 2>&1
  echo "--- notification permission"; cat shots/notif-permission.txt
  adb logcat -c > /dev/null 2>&1
  launch_home
  if tap_text "الأحاديث"; then
    sleep 4
    if tap_text "كل دقيقة"; then echo "HADITH interval set to one minute"; else echo "HADITH interval option NOT FOUND"; fi
    sleep 3
    adb shell input keyevent 4; sleep 2
  else
    echo "HADITH BUTTON NOT FOUND on the player home"
  fi
  adb shell "cat /data/data/$PKG/shared_prefs/quran.xml" > shots/hadith-prefs.txt 2>&1
  adb shell "dumpsys alarm" > shots/alarms-before-kill.txt 2>&1
  echo "HADITH alarms before kill: $(grep -c "$PKG" shots/alarms-before-kill.txt)"
  grep -a -A4 "$PKG" shots/alarms-before-kill.txt | head -12
  echo "HADITH waiting 150s with the app alive"
  sleep 150
  adb shell "dumpsys notification --noredact" > shots/notif-alive.txt 2>&1
  echo "HADITH alive notification rows: $(grep -c "pkg=com.instinct.quran3" shots/notif-alive.txt)"
  grep -a -A12 "pkg=com.instinct.quran3" shots/notif-alive.txt | grep -aiE "حديث|صحيح|android.title|android.text" | head -6
  adb shell "dumpsys alarm" > shots/alarms-after-alive.txt 2>&1
  echo "HADITH alarms after the alive fire: $(grep -c "$PKG" shots/alarms-after-alive.txt)"
  adb shell logcat -d -t 500 > shots/hadith-logcat-alive.txt 2>&1
  grep -a "hadith" shots/hadith-logcat-alive.txt | tail -6
  adb logcat -c > /dev/null 2>&1
  adb shell am kill $PKG; sleep 3
  adb shell "pidof $PKG" > shots/pid-after-kill.txt 2>&1
  echo "PID after kill: $(cat shots/pid-after-kill.txt)"
  adb shell "dumpsys alarm" > shots/alarms-after-kill.txt 2>&1
  echo "HADITH alarms after kill: $(grep -c "$PKG" shots/alarms-after-kill.txt)"
  sleep 150
  adb shell "dumpsys notification --noredact" > shots/notif-after.txt 2>&1
  echo "HADITH killed notification rows: $(grep -c "pkg=com.instinct.quran3" shots/notif-after.txt)"
  grep -a -A12 "pkg=com.instinct.quran3" shots/notif-after.txt | grep -aiE "حديث|صحيح|android.title|android.text" | head -6
  adb shell logcat -d -t 500 > shots/hadith-logcat-killed.txt 2>&1
  grep -a "hadith" shots/hadith-logcat-killed.txt | tail -6
  adb shell "dumpsys alarm" > shots/alarms-relaunch.txt 2>&1
  echo "HADITH alarms at the end: $(grep -c "$PKG" shots/alarms-relaunch.txt)"
  push_shots "probe-bg"
  exit 0
fi

# ================= sweep: 114 surahs, one row each, measured from the player =================
if [ "$MODE" = "sweep-fares" ]; then REC=fares; RNAME="فارس عباد"; fi
if [ "$MODE" = "sweep-basit" ]; then REC=basit; RNAME="عبد الباسط عبد الصمد"; fi
if [ -n "$REC" ]; then
  echo "=== SWEEP $REC ($RNAME)"
  pick_reciter "$RNAME" || { echo "reciter not set - stopping so the sweep is not meaningless"; push_shots "sweep-noreciter-$REC"; exit 1; }
  open_player; dump; grep -o 'text="[^"]*عباد[^"]*"\|text="[^"]*الباسط[^"]*"' /tmp/ui.xml | head -3
  download_all $REC || { echo "download could not start"; push_shots "sweep-nodl-$REC"; exit 1; }
  wait_library $REC 114 220 || { echo "library never completed for $REC"; push_shots "sweep-partial-$REC"; exit 1; }
  adb shell "ls -l $LIB/$REC" > shots/b3-library-$REC.txt 2>&1
  push_shots "sweep-library-$REC"

  echo "surah,measured_surah,surah_name,artist,state,pos1,pos2,result" > shots/results-$REC.csv
  : > shots/rows-$REC-raw.txt
  pass=0; fail=0; fails=""
  for k in $(seq 1 114); do
    launch_surah $k
    s1=""; s2=""
    for w in $(seq 1 12); do
      sleep 2
      s1=$(st)
      [ "$s1" = "3" ] && break
      [ "$s1" = "2" ] && adb shell cmd media_session dispatch play > /dev/null 2>&1
    done
    p1=$(pos); name=$(meta_name); artist=$(meta_artist); raw=$(meta_line)
    sleep 6
    s2=$(st); p2=$(pos)
    if [ "${p2:-0}" -le "${p1:-0}" ] 2>/dev/null; then sleep 8; s2=$(st); p2=$(pos); fi
    num=$(surah_num "$name")
    res=FAIL; why=""
    if [ -z "$s1" ] && [ -z "$name" ]; then why=NOSESSION
    elif [ "$s1" != "3" ]; then why="STATE_START_$s1"
    elif [ "$s2" != "3" ]; then why="STATE_END_$s2"
    elif [ "$num" = "?" ]; then why="UNMAPPED"
    elif [ "$num" != "$k" ]; then why="WRONG_SURAH"
    elif [ -z "$p2" ] || [ "${p2:-0}" -le "${p1:-0}" ]; then why=NOPROGRESS
    else res=PASS; fi
    echo "$k,${num:-?},${name:-none},${artist:-none},${s1:-none},${p1:-none},${p2:-none},$res${why:+:$why}" >> shots/results-$REC.csv
    echo "row $k measured=${num:-?} name=${name:-none} state=$s1->$s2 pos=${p1:-?}->${p2:-?} $res${why:+ $why}" >> shots/rows-$REC-raw.txt
    echo "row $k measured=${num:-?} name=${name:-none} state=$s1->$s2 pos=${p1:-?}->${p2:-?} $res${why:+ $why}"
    if [ "$res" = "PASS" ]; then pass=$((pass+1)); else fail=$((fail+1)); fails="$fails $k"; fi
    if [ "$k" -le 3 ] || [ $((k % 15)) = 0 ] || [ "$k" = "114" ] || [ "$res" = "FAIL" ]; then
      shot row-$REC-$k
      uitxt row-$REC-$k
    fi
    if [ $((k % 10)) = 0 ]; then push_shots "sweep-$REC-$k"; fi
  done
  echo "SWEEP $REC done: PASS=$pass FAIL=$fail failed_surahs=[$fails]"
  echo "SWEEP $REC summary PASS=$pass FAIL=$fail failed=[$fails]" > shots/summary-$REC.txt
  adb shell am force-stop $PKG > /dev/null 2>&1
  push_shots "sweep-done-$REC"
  echo "DONE-SWEEP-$REC"
  exit 0
fi

# ================= icon: the launcher entry as the system itself draws it =================
if [ "$MODE" = "icon" ]; then
  echo "=== ICON: what the system shows for the app"
  adb shell "dumpsys package $PKG | grep -iE 'versionName|versionCode|firstInstallTime'" > shots/icon-package.txt 2>&1
  cat shots/icon-package.txt
  adb shell cmd package resolve-activity --brief -c android.intent.category.LAUNCHER $PKG > shots/icon-resolve.txt 2>&1
  cat shots/icon-resolve.txt
  adb shell "pm dump $PKG | grep -iE 'icon|label' | head -20" > shots/icon-pmdump.txt 2>&1
  cat shots/icon-pmdump.txt
  adb shell input keyevent KEYCODE_HOME
  sleep 4
  shot icon-home
  adb shell input swipe 540 2100 540 500 250
  sleep 5
  shot icon-drawer
  uitxt icon-drawer
  echo "--- drawer texts"; alltext
  echo "--- entries mentioning the app label:"; grep -c "القرآن" /tmp/ui.xml
  push_shots "icon"
  exit 0
fi

# ================= dl-bg: the whole set in the background, then one encryption pass =================
if [ "$MODE" = "dl-bg" ]; then
  echo "=== DL-BG: the whole set downloaded while the app is not on screen, then one encryption pass"
  pick_reciter "فارس عباد" || { echo "reciter not set - stopping"; push_shots "dlbg-noreciter"; exit 1; }
  adb shell "rm -rf $LIB/fares" > /dev/null 2>&1
  sleep 2
  open_list || { echo "list not reached"; push_shots "dlbg-nolist"; exit 1; }
  shot dlbg-00-list
  echo "library before: [$(adb shell "ls -1 $LIB/fares 2>/dev/null | wc -l" | tr -dc '0-9')] files"
  tap_text "تنزيل الكل" || { echo "NO DOWNLOAD BUTTON"; push_shots "dlbg-nobutton"; exit 1; }
  echo "=== waiting for the first files to land"
  for w in $(seq 1 40); do
    raw=$(adb shell "ls -1 $LIB/fares 2>/dev/null | grep -c '\.raw'" 2>/dev/null | tr -dc '0-9')
    echo "dlbg start $w raw=${raw:-0}"
    [ "${raw:-0}" -ge 5 ] && break
    sleep 5
  done
  shot dlbg-01-downloading
  uitxt dlbg-downloading

  echo "=== leaving the app: HOME, then the notification shade"
  adb shell input keyevent KEYCODE_HOME
  sleep 4
  shot dlbg-02-home
  adb shell cmd statusbar expand-notifications > /dev/null 2>&1
  sleep 4
  shot dlbg-03-notification
  uitxt dlbg-notification
  adb shell cmd statusbar collapse > /dev/null 2>&1
  sleep 2
  raw_before=$(adb shell "ls -1 $LIB/fares 2>/dev/null | grep -c '\.raw'" 2>/dev/null | tr -dc '0-9')
  echo "raw before the screen goes off: ${raw_before:-0}"

  echo "=== screen off for 90 seconds, no app on screen"
  adb shell input keyevent KEYCODE_SLEEP
  sleep 90
  adb shell input keyevent KEYCODE_WAKEUP
  sleep 3
  adb shell input keyevent KEYCODE_MENU > /dev/null 2>&1
  adb shell input swipe 540 1900 540 700 200 > /dev/null 2>&1
  sleep 3
  raw_after=$(adb shell "ls -1 $LIB/fares 2>/dev/null | grep -c '\.raw'" 2>/dev/null | tr -dc '0-9')
  echo "raw after 90s with the screen off: ${raw_after:-0}"

  echo "=== polling until the whole set is on disk and encrypted"
  : > shots/dlbg-polls.txt
  peak_kb=0
  for w in $(seq 1 200); do
    raw=$(adb shell "ls -1 $LIB/fares 2>/dev/null | grep -c '\.raw'" 2>/dev/null | tr -dc '0-9')
    enc=$(adb shell "ls -1 $LIB/fares 2>/dev/null | grep -c '\.enc'" 2>/dev/null | tr -dc '0-9')
    kb=$(adb shell "du -sk $LIB/fares 2>/dev/null" | tr -dc '0-9')
    echo "$(date -u +%H:%M:%S) raw=${raw:-0} enc=${enc:-0} kb=${kb:-0}" >> shots/dlbg-polls.txt
    echo "poll $w raw=${raw:-0} enc=${enc:-0} kb=${kb:-0}"
    if [ "${raw:-0}" -ge 114 ] && [ "${enc:-0}" -lt 114 ]; then peak_kb=${kb:-0}; fi
    [ "${enc:-0}" -ge 114 ] && break
    sleep 5
  done
  echo "peak size while every file was still plain: ${peak_kb} KB"

  adb shell "ls -l $LIB/fares" > shots/dlbg-final.txt 2>&1
  adb shell "du -sk $LIB/fares" > shots/dlbg-size-final.txt 2>&1
  cat shots/dlbg-size-final.txt
  echo "--- final counts"
  echo "raw=$(adb shell "ls -1 $LIB/fares 2>/dev/null | grep -c '\.raw'" | tr -dc '0-9') enc=$(adb shell "ls -1 $LIB/fares 2>/dev/null | grep -c '\.enc'" | tr -dc '0-9')"

  adb shell am start -W -n $ACT > /dev/null 2>&1
  sleep 8
  open_list > /dev/null 2>&1
  shot dlbg-04-after
  uitxt dlbg-after
  push_shots "dl-bg"
  exit 0
fi

# ================= dl-keep: play while downloading, then kill the process and resume =================
if [ "$MODE" = "dl-keep" ]; then
  echo "=== DL-KEEP: play while the queue is filling, then kill the process and watch it resume"
  pick_reciter "فارس عباد" || { echo "reciter not set"; push_shots "dlkeep-noreciter"; exit 1; }
  adb shell "rm -rf $LIB/fares" > /dev/null 2>&1
  sleep 2
  open_list || { echo "list not reached"; push_shots "dlkeep-nolist"; exit 1; }
  tap_text "تنزيل الكل" || { echo "NO DOWNLOAD BUTTON"; push_shots "dlkeep-nobutton"; exit 1; }
  for w in $(seq 1 30); do
    raw=$(adb shell "ls -1 $LIB/fares 2>/dev/null | grep -c '\.raw'" 2>/dev/null | tr -dc '0-9')
    echo "dlkeep start $w raw=${raw:-0}"
    [ "${raw:-0}" -ge 4 ] && break
    sleep 5
  done

  echo "=== play surah 1 while the queue is still filling"
  raw_play=$(adb shell "ls -1 $LIB/fares 2>/dev/null | grep -c '\.raw'" 2>/dev/null | tr -dc '0-9')
  echo "raw files at the moment playback starts: ${raw_play:-0}"
  adb shell am start -n $ACT --ei surah 1 > /dev/null 2>&1
  s1=""; p1=""
  for w in $(seq 1 12); do
    sleep 2
    s1=$(st); [ "$s1" = "3" ] && break
    [ "$s1" = "2" ] && adb shell cmd media_session dispatch play > /dev/null 2>&1
  done
  p1=$(pos); n1=$(meta_name); a1=$(meta_artist)
  sleep 7
  s2=$(st); p2=$(pos)
  raw_still=$(adb shell "ls -1 $LIB/fares 2>/dev/null | grep -c '\.raw'" 2>/dev/null | tr -dc '0-9')
  echo "PLAY-WHILE-DOWNLOAD: state=$s1->$s2 pos=${p1:-?}->${p2:-?} name=[${n1:-none}] artist=[${a1:-none}] raw=${raw_play:-0}->${raw_still:-0}"
  shot dlkeep-playing
  uitxt dlkeep-playing

  echo "=== backgrounding, then killing the process outright"
  adb shell input keyevent KEYCODE_HOME
  sleep 3
  adb shell "ls -l $LIB/fares" > shots/dlkeep-before-kill.txt 2>&1
  adb shell "du -sk $LIB/fares" >> shots/dlkeep-before-kill.txt 2>&1
  pid_before=$(adb shell pidof $PKG | tr -dc '0-9')
  echo "pid before kill: [${pid_before:-none}]"
  adb shell "ls -l $LIB/fares" 2>/dev/null | awk '{print $5, $8}' | sort > shots/dlkeep-sizes-before.txt
  adb shell am crash $PKG > /dev/null 2>&1
  sleep 4
  pid_after=$(adb shell pidof $PKG | tr -dc '0-9')
  echo "pid after am crash: [${pid_after:-none}]"
  if [ "${pid_after:-x}" = "${pid_before:-y}" ]; then
    echo "am crash did not take the process down - killing it outright"
    adb root > /dev/null 2>&1; sleep 3
    adb shell "kill -9 ${pid_before:-0}" > /dev/null 2>&1
    sleep 4
    pid_after=$(adb shell pidof $PKG | tr -dc '0-9')
    echo "pid after kill -9: [${pid_after:-none}]"
  fi
  shot dlkeep-after-kill
  sleep 25
  adb shell "ls -l $LIB/fares" > shots/dlkeep-after-restart.txt 2>&1
  adb shell "du -sk $LIB/fares" >> shots/dlkeep-after-restart.txt 2>&1
  echo "--- did any file shrink across the kill (a restart from zero would show it):"
  adb shell "ls -l $LIB/fares" 2>/dev/null | awk '{print $5, $8}' | sort > shots/dlkeep-sizes-after.txt
  shrunk=$(join -j 2 shots/dlkeep-sizes-before.txt shots/dlkeep-sizes-after.txt 2>/dev/null | awk '$2 > $3' | wc -l)
  echo "files smaller after the restart than before: ${shrunk:-?}"
  pid_restart=$(adb shell pidof $PKG | tr -dc '0-9')
  echo "pid 25s later: [${pid_restart:-none}]"
  raw_after_kill=$(adb shell "ls -1 $LIB/fares 2>/dev/null | grep -c '\.raw'" 2>/dev/null | tr -dc '0-9')
  echo "raw files after the kill and restart: ${raw_after_kill:-0}"

  echo "=== 60 more seconds with the app still off screen"
  sleep 60
  raw_later=$(adb shell "ls -1 $LIB/fares 2>/dev/null | grep -c '\.raw'" 2>/dev/null | tr -dc '0-9')
  echo "raw files a minute later: ${raw_later:-0}"
  adb shell "ls -l $LIB/fares" > shots/dlkeep-final.txt 2>&1
  adb shell cmd statusbar expand-notifications > /dev/null 2>&1
  sleep 3
  shot dlkeep-notification
  adb shell cmd statusbar collapse > /dev/null 2>&1
  push_shots "dl-keep"
  exit 0
fi

# ================= dl-notif: the permission prompt, the shade, and the in-app line =================
if [ "$MODE" = "dl-notif" ]; then
  echo "=== DL-NOTIF: POST_NOTIFICATIONS prompt, the progress notification, and the in-app line"
  pick_reciter "فارس عباد" || { echo "reciter not set"; push_shots "dlnotif-noreciter"; exit 1; }
  adb shell "rm -rf $LIB/fares" > /dev/null 2>&1
  sleep 2
  echo "=== taking the notification permission away first, so the prompt has to appear"
  adb shell "pm revoke $PKG android.permission.POST_NOTIFICATIONS" > /dev/null 2>&1
  sleep 3
  launch_home
  open_list || { echo "list not reached"; push_shots "dlnotif-nolist"; exit 1; }
  echo "--- notification permission before the press:"
  adb shell "dumpsys package $PKG | grep -i POST_NOTIFICATIONS" > shots/dlnotif-perm-before.txt 2>&1
  cat shots/dlnotif-perm-before.txt
  shot dlnotif-00-list-before
  uitxt dlnotif-list-before

  tap_text "تنزيل الكل" || { echo "NO DOWNLOAD BUTTON"; push_shots "dlnotif-nobutton"; exit 1; }
  sleep 3
  shot dlnotif-01-prompt
  uitxt dlnotif-prompt
  echo "--- what is on screen after the press:"; alltext

  echo "=== allowing the permission"
  tap_text "Allow" > /dev/null 2>&1 || tap_text "السماح" > /dev/null 2>&1 || tap_text "While using the app" > /dev/null 2>&1
  sleep 3
  echo "--- second dialog (the battery one) if it is up:"
  alltext | head -5
  tap_text "Allow" > /dev/null 2>&1 || tap_text "السماح" > /dev/null 2>&1
  sleep 3
  uitxt dlnotif-after-permission
  grep -o 'text="[^"]*القرآن الكريم[^"]*"' /tmp/ui.xml | head -2
  shot dlnotif-02-after-allow
  echo "--- notification permission after the press:"
  adb shell "dumpsys package $PKG | grep -i POST_NOTIFICATIONS" > shots/dlnotif-perm-after.txt 2>&1
  cat shots/dlnotif-perm-after.txt

  echo "=== the in-app line while it runs"
  uitxt dlnotif-list-running
  grep -o 'text="[^"]*الخدمة[^"]*"' /tmp/ui.xml > shots/dlnotif-inapp-line.txt 2>&1
  grep -o 'text="[^"]*محفوظة[^"]*"' /tmp/ui.xml >> shots/dlnotif-inapp-line.txt 2>&1
  cat shots/dlnotif-inapp-line.txt

  sleep 8
  echo "=== the shade"
  adb shell cmd statusbar expand-notifications > /dev/null 2>&1
  sleep 4
  shot dlnotif-03-shade
  uitxt dlnotif-shade
  echo "--- shade texts"; alltext
  adb shell cmd statusbar collapse > /dev/null 2>&1
  sleep 2

  echo "=== the diagnostics screen"
  open_list > /dev/null 2>&1
  tap_text "تشخيص" > /dev/null 2>&1
  sleep 3
  shot dlnotif-04-diag
  uitxt dlnotif-diag
  echo "--- diagnostics texts"; alltext
  push_shots "dl-notif"
  exit 0
fi

# ================= read: the mushaf screens and the downloads manager =================
if [ "$MODE" = "read" ]; then
  echo "=== READ: mushaf by surah, day and night, page mode, search, downloads manager"
  adb shell wm size 1080x2400
  adb shell wm density 480
  sleep 5
  echo "wm size: $(adb shell wm size | tr -d '\r')  density: $(adb shell wm density | tr -d '\r')"

  echo "--- 1) reading by surah, the app's night look (defaults: dark, surah mode, al-Fatiha)"
  adb shell am force-stop $PKG >/dev/null 2>&1; sleep 2
  adb shell am start -W -n $ACT --ei read 1 >/dev/null 2>&1
  sleep 15
  shot r1-reader-surah-night
  uitxt r1-reader-surah-night
  echo "--- READER (night):"; alltext

  echo "--- 2) day paper"
  tap_text "نهاري"
  sleep 4
  shot r2-reader-surah-day
  uitxt r2-reader-surah-day
  echo "--- READER (day):"; alltext

  echo "--- 3) page mode"
  tap_text "سورة"
  sleep 4
  shot r3-reader-page-day
  uitxt r3-reader-page-day
  echo "--- READER (page, day):"; alltext

  echo "--- 4) bigger text, then the next page"
  tap_text "أ+"
  sleep 2
  tap_text "أ+"
  sleep 3
  shot r4-reader-page-big
  tap_text "التالي"
  sleep 4
  shot r5-reader-page2
  uitxt r5-reader-page2
  echo "--- READER (page 2, bigger text):"; alltext

  echo "--- 4b) a long surah, to see how a full page fills"
  adb shell am force-stop $PKG >/dev/null 2>&1; sleep 2
  adb shell am start -W -n $ACT --ei rsura 2 >/dev/null 2>&1
  sleep 15
  shot r9-reader-baqara
  uitxt r9-reader-baqara
  echo "--- READER (al-Baqara, surah mode):"; alltext | head -14
  adb shell input swipe 540 1800 540 700 300 >/dev/null 2>&1; sleep 3
  shot r10-reader-baqara-scrolled

  echo "--- 5) search"
  adb shell am force-stop $PKG >/dev/null 2>&1; sleep 2
  adb shell am start -W -n $ACT --es search "الرحمن" >/dev/null 2>&1
  sleep 18
  shot r6-search
  uitxt r6-search
  echo "--- SEARCH:"; alltext
  adb shell input keyevent 4 >/dev/null 2>&1; sleep 3

  echo "--- 6) download one small surah through the app, then the downloads manager"
  open_list
  tap_text "تنزيل"
  for w in $(seq 1 40); do
    n=$(lib_count fares); echo "dl $w stored=$n"
    [ "${n:-0}" -ge 1 ] && break
    sleep 6
  done
  shot r7-list-sizes
  uitxt r7-list-sizes
  echo "--- LIST with sizes:"; alltext | head -24
  echo "--- on disk: $(adb shell du -sh $LIB 2>/dev/null | tr -d '\r')"
  adb shell am force-stop $PKG >/dev/null 2>&1; sleep 2
  adb shell am start -W -n $ACT --ei dls 1 >/dev/null 2>&1
  sleep 15
  shot r8-downloads
  uitxt r8-downloads
  echo "--- DOWNLOADS MANAGER:"; alltext

  echo "--- 7) the reciter list, and choosing the other one"
  adb shell am force-stop $PKG >/dev/null 2>&1; sleep 2
  adb shell am start -W -n $ACT --ei rec 1 >/dev/null 2>&1
  sleep 14
  shot f1-reciter-list
  uitxt f1-reciter-list
  echo "--- RECITER DIALOG:"; alltext | head -12
  tap_text "عبد الباسط عبد الصمد" || echo "reciter row not tapped"
  sleep 4
  shot f2-reciter-picked
  uitxt f2-reciter-picked
  echo "--- AFTER PICK:"; alltext | head -10
  echo "--- reciter pref: $(adb shell run-as $PKG cat /data/data/$PKG/shared_prefs/quran.xml 2>/dev/null | tr -d '\n')"

  echo "--- 8) reopen where he stopped: walk to page 5, kill the app, come back"
  adb shell am force-stop $PKG >/dev/null 2>&1; sleep 2
  adb shell am start -W -n $ACT --ei read 1 >/dev/null 2>&1
  sleep 15
  tap_text "سورة"
  sleep 3
  for i in 1 2 3 4; do tap_text "التالي"; sleep 2; done
  shot f3-page-before-close
  uitxt f3-page-before-close
  echo "--- BEFORE CLOSE:"; alltext | head -3
  adb shell am force-stop $PKG >/dev/null 2>&1; sleep 3
  adb shell am start -W -n $ACT --ei read 1 >/dev/null 2>&1
  sleep 16
  shot f4-reopened
  uitxt f4-reopened
  echo "--- AFTER REOPEN:"; alltext | head -8
  echo "--- read prefs: $(adb shell run-as $PKG cat /data/data/$PKG/shared_prefs/read.xml 2>/dev/null | tr -d '\n')"

  echo "--- 9) audio with the screen off"
  adb shell am force-stop $PKG >/dev/null 2>&1; sleep 2
  adb shell am start -W -n $ACT --ei surah 1 >/dev/null 2>&1
  for w in $(seq 1 15); do sleep 2; s=$(st); [ "$s" = "3" ] && break; done
  p1=$(pos); echo "screen on: state=$s pos1=$p1 surah=[$(meta_name)]"
  adb shell input keyevent 26 >/dev/null 2>&1
  sleep 6
  shot f5-screen-off
  sleep 22
  p2=$(pos); s2=$(st)
  echo "screen off: state=$s2 pos2=$p2"
  adb shell dumpsys media_session > shots/f5-media.txt 2>&1
  grep -o 'state=[A-Z]*([0-9]*)' shots/f5-media.txt | head -2
  grep -o 'position=[0-9]*' shots/f5-media.txt | head -2
  adb shell input keyevent 26 >/dev/null 2>&1; sleep 3
  shot f6-screen-back-on
  echo "--- player after the screen came back:"; alltext | head -10

  push_shots "read"
  exit 0
fi

# ================= notif2: the quran2 download notification, and audio with the screen off ==========
if [ "$MODE" = "notif2" ]; then
  PKG=com.instinct.quran2
  ACT=com.instinct.quran2/.MainActivity
  LIB=/data/data/$PKG/files/quran
  echo "=== NOTIF2: download visible in the shade, then playback with the screen off"
  adb shell wm size 1080x2400
  adb shell wm density 480
  sleep 5
  echo "wm: $(adb shell wm size | tr -d '\r') / $(adb shell wm density | tr -d '\r')"
  adb shell am force-stop $PKG >/dev/null 2>&1; sleep 2
  adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS >/dev/null 2>&1
  # whitelist it first: otherwise the battery dialog opens over the player and eats the play request
  adb shell dumpsys deviceidle whitelist +$PKG >/dev/null 2>&1
  echo "notif permission: $(adb shell dumpsys package $PKG | grep -m1 -o 'POST_NOTIFICATIONS: granted=[a-z]*')"
  launch_home
  open_list || true
  tap_text "تنزيل الكل" || echo "download-all not found"
  sleep 10
  echo "stored after 10s: $(lib_count fares)"
  adb shell cmd statusbar expand-notifications >/dev/null 2>&1
  sleep 4
  shot n1-shade-early
  adb shell dumpsys notification --noredact > shots/n1-notif.txt 2>&1
  echo "--- notification early:"; grep -a -A10 "pkg=$PKG" shots/n1-notif.txt | grep -aiE "android.title|android.text|android.subText|progress|channel=" | head -8
  sleep 40
  shot n2-shade-later
  adb shell dumpsys notification --noredact > shots/n2-notif.txt 2>&1
  echo "--- notification later:"; grep -a -A10 "pkg=$PKG" shots/n2-notif.txt | grep -aiE "android.title|android.text|android.subText|progress|channel=" | head -8
  echo "stored after 50s: $(lib_count fares)"
  adb shell cmd statusbar collapse >/dev/null 2>&1
  sleep 2

  echo "=== playback with the screen off: one surah first, then state before and after"
  adb shell am force-stop $PKG >/dev/null 2>&1; sleep 2
  for w in $(seq 1 30); do
    sz=$(adb shell "stat -c %s $LIB/fares/001.raw 2>/dev/null" | tr -dc '0-9')
    echo "001.raw bytes: ${sz:-0}"
    [ "${sz:-0}" -gt 300000 ] && break
    sleep 6
  done
  adb shell am start -W -n $ACT --ei surah 1 >/dev/null 2>&1
  sleep 7
  tap_text "Allow" >/dev/null 2>&1 || tap_text "السماح" >/dev/null 2>&1
  sleep 2
  # if a dialog swallowed the first request, ask again now that the screen is clear
  adb shell am start -W -n $ACT --ei surah 1 >/dev/null 2>&1
  sleep 9
  shot n3-player
  adb shell dumpsys media_session > shots/n3-media-on.txt 2>&1
  s=$(st); p1=$(pos)
  echo "--- media, screen on:"; grep -aE "state=PlaybackState|position=|description=" shots/n3-media-on.txt | head -6
  echo "screen on: state=$s pos=$p1"
  adb shell input keyevent 26 >/dev/null 2>&1
  sleep 6
  shot n4-screen-off
  sleep 24
  s2=$(st); p2=$(pos)
  adb shell dumpsys media_session > shots/n4-media-off.txt 2>&1
  echo "--- media, screen off:"; grep -aE "state=PlaybackState|position=|description=" shots/n4-media-off.txt | head -6
  echo "screen off: state=$s2 pos=$p2"
  adb shell dumpsys notification --noredact > shots/n4-notif.txt 2>&1
  echo "--- notification while the screen was off:"; grep -a -A6 "pkg=$PKG" shots/n4-notif.txt | grep -aiE "android.title|android.text" | head -4
  adb shell input keyevent 26 >/dev/null 2>&1
  sleep 3
  shot n5-screen-on
  push_shots "notif2"
  exit 0
fi

# ================= play2: one tap on a fresh install must play, with nothing downloaded =========
if [ "$MODE" = "play2" ]; then
  PKG=com.instinct.quran2
  ACT=com.instinct.quran2/.MainActivity
  LIB=/data/data/$PKG/files/quran
  echo "=== PLAY2: fresh install, nothing downloaded, one tap"
  adb shell wm size 1080x2400
  adb shell wm density 480
  sleep 5
  adb shell dumpsys deviceidle whitelist +$PKG >/dev/null 2>&1
  adb shell pm clear $PKG >/dev/null 2>&1
  sleep 3
  echo "files before: $(adb shell "ls $LIB/fares 2>/dev/null | wc -l" | tr -dc 0-9)"
  adb shell am start -W -n $ACT --ei surah 1 >/dev/null 2>&1
  sleep 9
  shot p1-first-tap
  echo "raw bytes after 9s: $(adb shell "stat -c %s $LIB/fares/001.raw 2>/dev/null" | tr -dc 0-9)"
  for w in $(seq 1 25); do
    s=$(st); p=$(pos)
    echo "t$w state=$s pos=$p raw=$(adb shell "stat -c %s $LIB/fares/001.raw 2>/dev/null" | tr -dc 0-9)"
    [ "$s" = "3" ] && break
    sleep 3
  done
  shot p2-playing
  adb shell dumpsys media_session > shots/p2-media.txt 2>&1
  echo "--- session:"; grep -a -B2 -A6 "quran com.instinct.quran2" shots/p2-media.txt | grep -aE "state=PlaybackState|metadata|description" | head -4
  echo "--- the next button (tapped by its place on the controls row: the buttons are drawn shapes)"
  uitxt p2-before-next
  grep -o 'content-desc="[^"]*"' /tmp/ui.xml | head -6
  adb shell input tap 940 1785 >/dev/null 2>&1
  sleep 2
  for w in $(seq 1 20); do
    s=$(st); echo "next t$w state=$s title=$(meta_name)"
    [ "$s" = "3" ] && break
    sleep 3
  done
  sleep 3
  shot p2b-next-surah
  adb shell dumpsys media_session > shots/p2b-media.txt 2>&1
  echo "--- session after next:"; grep -a -A6 "quran com.instinct.quran2" shots/p2b-media.txt | grep -aE "state=PlaybackState|description" | head -3
  echo "--- the previous button"
  adb shell input tap 172 1785 >/dev/null 2>&1
  sleep 2
  for w in $(seq 1 20); do
    s=$(st); echo "prev t$w state=$s title=$(meta_name)"
    [ "$s" = "3" ] && break
    sleep 3
  done
  sleep 2
  shot p2c-prev-surah
  adb shell dumpsys media_session > shots/p2c-media.txt 2>&1
  echo "--- session after previous:"; grep -a -A6 "quran com.instinct.quran2" shots/p2c-media.txt | grep -aE "state=PlaybackState|description" | head -3
  adb shell input keyevent 26 >/dev/null 2>&1
  sleep 6
  shot p3-screen-off
  sleep 20
  echo "after 20s with the screen off: state=$(st) pos=$(pos)"
  adb shell input keyevent 26 >/dev/null 2>&1
  sleep 3
  shot p4-screen-on

  echo "--- the loop: surah 114, then next, must come back to Al-Fatiha"
  adb shell am force-stop $PKG >/dev/null 2>&1; sleep 2
  adb shell am start -W -n $ACT --ei surah 114 >/dev/null 2>&1
  sleep 12
  adb shell dumpsys media_session > shots/p5-media-114.txt 2>&1
  echo "at 114: $(grep -a -m1 'description=' shots/p5-media-114.txt | head -1)"
  grep -a -m1 "description=" shots/p5-media-114.txt | head -1
  adb shell input tap 940 1785 >/dev/null 2>&1
  sleep 9
  shot p5-loop-to-1
  adb shell dumpsys media_session > shots/p5b-media.txt 2>&1
  echo "after next from 114:"; grep -a -m2 "state=PlaybackState|description=" shots/p5b-media.txt | head -2
  grep -a -m2 "description=" shots/p5b-media.txt | head -2
  echo "--- auto-advance at the end: start 114 and let it finish by itself"
  adb shell am force-stop $PKG >/dev/null 2>&1; sleep 2
  adb shell am start -W -n $ACT --ei surah 114 >/dev/null 2>&1
  sleep 14
  grep -a -m1 "description=" shots/p5-media-114.txt | head -1
  for w in $(seq 1 12); do
    sleep 8
    d=$(adb shell dumpsys media_session | grep -a -m1 "description=" | head -1)
    echo "auto t$w $d"
    case "$d" in *الفاتحة*) break;; esac
  done
  adb shell dumpsys media_session > shots/p6-auto-loop.txt 2>&1
  echo "--- after An-Nas finished:"; grep -a -m2 "description=" shots/p6-auto-loop.txt | head -2
  shot p6-auto-loop
  push_shots "play2"
  exit 0
fi

echo "unknown mode $MODE"
exit 1
