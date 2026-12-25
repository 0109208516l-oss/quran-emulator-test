# Quran app rebuild — specification and recovered facts

Written 2026-12-25 23:35 EET by the harness agent, after 7.6 was found broken and its source
was found missing. Everything below was read out of the 7.6 APK itself (classes.dex string
table, resources) or observed on the emulator. It is the specification for the rebuild, not a
description of code that exists.

## Why there is a rebuild

7.6 (versionCode 76, md5 d547b17b35c370679abba06074dc8244) shipped with the surah list screen
drawing its chrome and no rows. Reproduced on a fresh emulator install: after tapping القرآن the
screen shows القرآن الكريم / reciter / «جاري التحميل…» / تنزيل الكل / إيقاف التنزيل / إصلاح /
تشغيل / مؤقت النوم / تفعيل الأحاديث / المشغل / تشخيص in the top 317 px, then nothing.
`shots/p2-list.png` is the screenshot; `shots/ui-p2-list.xml` is the view tree: 11 text nodes,
not one of them a surah row. The same APK in another state DID hold 33 rows
(`shots/b0-ui-fares.xml`), so the fault is that the list draws before its data arrives and never
refreshes — not a broken layout file.

Requirement: render the 114 rows from the static surah table immediately, independent of any
status or library load, then update each row's state when the status callback lands.
«جاري التحميل…» must be driven by the download queue being non-empty, never by a default.

## Blockers that shaped this rebuild

- The 7.x source tree is gone. It existed only in the previous builder's workspace, which is
  wiped on expiry. Drive holds APKs 7.0-7.6 and no source later than quran-source-v1.8.zip
  (95 KB, Dec 16 — the pre-rewrite app). This repo has never contained app code.
- The signing keystore is gone with it (`/workspace/quran-keystore.jks`, alias `quran`). A new key
  cannot install over 7.2/7.6; the user must uninstall first.
- Therefore: commit the complete source to this repo on every build, plus a README on how to
  build, plus the keystore as an encrypted blob whose password is kept out of the repo.

## Build path

Build on the GitHub runner, not in an agent workspace: ubuntu-latest has JDK 17 and the Android
SDK at /usr/local/lib/android/sdk (the emulator job already uses it). A build workflow runs
`gradle assembleRelease`, uploads the APK, and the harness proves it — `job.sh` takes APK_URL and
APK_MD5 at the top. That closes the loop: source -> build -> proof, all reproducible from the repo.

## Audio sources (read from the 7.6 dex)

- Reciter `fares` (فارس عباد): `https://cdn.mp3quran.net/audio/fares-abbad/r1/` + `NNN.mp3`
  (3-digit, 001..114). Surah 1 is 889,291 bytes. Whole library ~1.67 GB (the app's own figure).
- Reciter `basit` (عبد الباسط عبد الصمد): `https://download.quranicaudio.com/quran/abdul_basit_murattal/`
  + `NNN.mp3`. Surah 1 is 1,132,672 bytes.

## Storage layout (observed on the emulator)

- Stored containers: `/data/data/com.instinct.quran2/files/quran/<rec>/NNN.enc`
- Staging: `/sdcard/Android/data/com.instinct.quran2/files/Music/staging`
- A stored container is not playable by another app: PROOF5 on the proven builds read its first
  bytes as `Q R N 1` and a VIEW intent on it does nothing. Keep that contract.

## Playback / media session contract (this is how the harness measures)

- The MediaSession carries metadata with TITLE = the surah name and ARTIST = the reciter, which
  dumpsys renders as `metadata: size=2, description=البقرة, فارس عباد, null`.
- The session TAG is `quran/<n>` where n is a counter, NOT the surah. Reading the tag as the
  surah is what made every earlier "measured" value wrong. Measure from the description.
- `am start -n <pkg>/.MainActivity --ei surah N` plays surah N when that surah is stored or
  staging; on a clean device with nothing stored it has nothing to play and no session appears.
- `--ei download N` starts a download for surah N; `--ei download` handling also exists for the
  list screen's download-all.

## UI strings recovered from the 7.6 dex (exact labels the harness taps)

القرآن الكريم · القرآن · المشغل · القائمة · القارئ · الأحاديث · إصلاح · الإصلاح · تشخيص · الفحص
تنزيل الكل · تنزيل · إيقاف التنزيل · ابدأ · جاري التحميل… · محفوظة N من 114 · الحجم الكلي
مؤقت النوم · دقيقة واحدة · ساعة · ساعتان · إيقاف المؤقت · تم إلغاء المؤقت
تفعيل الأحاديث · كل دقيقة · كل 5 دقائق · كل 10 دقائق · كل 15 دقيقة · كل 30 دقيقة · كل ساعة
إصلاح تلقائي · أصلح الآن · إصلاح: متوقف · إصلاح: يعمل… · كل الملفات سليمة · سليمة: · تالفة: ·
فُحصت · تم فحص · حمّل سوراً أولاً · كل السور محمّلة · لا توجد سور محفوظة
الفحص الذاتي: كل شيء سليم · الفحص الذاتي تعذر · الفحص يعمل بالفعل · الفحص انتهى ·
أُعيدت الحالة إلى وضع نظيف بعد إقلاعين غير مكتملين · حُذف · أُصلح
السورة غير محمّلة بعد. اضغط مطولاً لتنزيلها · تعذر التشغيل · جاري التشغيل… · اختر القارئ ·
اختر سورة من القائمة · الآن يعمل · إيقاف · التالية · السابقة

## Repair job and self-check

- A JobScheduler job verifies every stored container (header, declared length, minimum size, live
  decrypt of the first block), repairs what fails, and cancels itself after a clean pass. The
  harness finds its job id from `dumpsys jobscheduler` rather than hardcoding one.
- The startup self-check keeps its state in shared_prefs `selfcheck.xml` with keys `attempts` and
  `selfCheckReport`. Two failed launches produce the clean-state recovery line above.

## How the rebuild is proven (harness contract)

`job.sh` at the repo root, driven by `.github/workflows/proof.yml` (mode selector):
- `probe` — dump every screen plus the app's prefs and job state, download one surah, play it.
- `repair` — download the full fares library, then PROOF8 (corrupt three containers, fire the
  job, show real sizes restored, fire again, show nothing to do and the job unscheduled) and
  PROOF9 (corrupt two containers plus the launch marker, relaunch, show the self-check naming
  what it dropped and the clean-state recovery).
- `sweep-fares`, `sweep-basit` — download the whole library for one reciter, then launch each of
  the 114 surahs and record the surah the player itself reports, with a reason code on failure.

The five screenshots required before any build reaches the user: the list with all 114 rows and
الناس at the bottom, the player with elapsed time advancing, a surah mid-download, the reciter
picker listing both reciters, and the hadith dialog with its intervals.

## State at 00:00 EET (first slice of the rebuild)

Committed at the repo root: `MainActivity.java`, `Surahs.java`, `AndroidManifest.xml`,
`build.gradle`, `settings.gradle`, and the first version of `.github/workflows/build.yml`.
Java sources live at the repo root and `build.gradle` points `java.srcDirs` at `.` with
`build/`, `apk/` and `.gradle/` excluded, so every source file can be committed through the
GitHub upload page without needing subdirectories.

What the slice does: player-first home with the medallion, the four buttons and the reciter
picker; the list screen builds all 114 rows from `Surahs.NAMES` **before** any status or
library load (the 7.6 bug), then updates each row; download-all and per-surah download writing
`QRN1` + IV + AES-CBC to `files/quran/<rec>/NNN.enc`; playback with a MediaSession whose
metadata carries the surah name as TITLE and the reciter as ARTIST, republished every second so
the harness can watch the position move; sleep timer; hadith interval dialog with a notification
channel; repair scan that drops containers failing the header/size test; and a startup self-check
using `shared_prefs/selfcheck.xml` (`attempts`, `selfCheckReport`).

### Known failure in build.yml and its fix

Run 51853109118 failed after 34 s in `build apk` with exit code 2. The cause is
`unzip -q /tmp/gradle.zip -d /opt`: the runner user cannot write to `/opt`. The corrected
workflow is committed as `apk-workflow.yml` at the repo root — it extracts Gradle into `$HOME/g`
instead, writes the whole build to `build.log`, and always commits `build.log` plus
`apk/quran-debug.apk` and `apk/md5.txt`, so a build failure is readable from the repository
without Actions log access (anonymous log download returns 403).

To install it: replace `.github/workflows/build.yml` with the contents of `apk-workflow.yml`,
then delete `apk-workflow.yml`. Note that as of 00:00 EET the GitHub web code editor
(`/new/...` and `/edit/...`) stopped mounting in the cloud browser — the upload page still works
for repo-root files, so keep workflow content at the root until the editor mounts again.

Still to build: the JobScheduler 12-hour repair (currently only the manual scan exists), the
hadith notification scheduler surviving process death, play-while-downloading, and doze-safe
screen-off playback. Then the harness `screens` mode proves it.
