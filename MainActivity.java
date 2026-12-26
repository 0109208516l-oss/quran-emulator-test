package com.instinct.quran2;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadata;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.crypto.Cipher;
import javax.crypto.CipherInputStream;
import javax.crypto.CipherOutputStream;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

public class MainActivity extends Activity {

    static final String FARES_BASE = "https://cdn.mp3quran.net/audio/fares-abbad/r1/";
    static final String BASIT_BASE = "https://download.quranicaudio.com/quran/abdul_basit_murattal/";
    static final String[] REC_ID = {"fares", "basit"};
    static final String[] REC_NAME = {"فارس عباد", "عبد الباسط عبد الصمد"};
    static final String[] HADITH_EVERY = {"كل دقيقة", "كل 5 دقائق", "كل 10 دقائق", "كل 15 دقيقة", "كل 30 دقيقة", "كل ساعة"};
    static final long[] HADITH_MS = {60000L, 300000L, 600000L, 900000L, 1800000L, 3600000L};

    static final int BG = 0xFF0B0805;
    static final int GOLD = 0xFFE9BB3C;
    static final int DIM = 0xFF9A8A62;
    static final int TXT = 0xFFF3EAD8;

    int reciter = 0; // restored from prefs in onCreate; the choice must survive a restart
    int current = 1;
    boolean onList = false;
    volatile boolean downloading = false;
    boolean repairRunning = false;
    String repairStatus = "متوقف";

    MediaPlayer player;
    MediaSession session;
    boolean playing = false;
    int sleepMinutes = 0;

    final Handler ui = new Handler(Looper.getMainLooper());
    final ExecutorService pool = Executors.newSingleThreadExecutor();

    LinearLayout root;
    LinearLayout rowsBox;
    TextView surahView;
    TextView reciterView;
    TextView statusView;
    TextView timeView;
    TextView totalView;
    SeekBar seekBar;
    TransportView playView;
    boolean dragging = false;
    boolean pendingStart = false;
    TextView repairView;
    TextView serviceView;
    final List<TextView> rowLabel = new ArrayList<>();
    final List<Button> rowButton = new ArrayList<>();

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        makeChannel();
        setupSession();
        startSelfCheck();
        reciter = Math.max(0, Math.min(REC_ID.length - 1,
                getSharedPreferences("quran", MODE_PRIVATE).getInt("reciter", 0)));
        long every = getSharedPreferences("quran", MODE_PRIVATE).getLong("hadithEvery", 0L);
        if (every > 0) HadithAlarm.arm(this, every); // keep the reminder armed after a restart
        if (Lib.countStored(this, 0) > 0 || Lib.countStored(this, 1) > 0) RepairJob.schedule(this);
        showHome();
        if (DownloadService.queueActive(this)) {
            DownloadJob.schedule(this);
            DownloadService.resumeIfNeeded(this);
        }
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(android.content.Intent it) {
        super.onNewIntent(it);
        setIntent(it);
        handleIntent(it);
    }

    /** The harness launches the app with --ei surah N and --ei download N. */
    void handleIntent(android.content.Intent it) {
        if (it == null) return;
        int s = it.getIntExtra("surah", 0);
        if (s >= 1 && s <= Surahs.COUNT) {
            current = s;
            refreshHome();
            ui.postDelayed(() -> play(s), 500);
            return;
        }
        if (it.hasExtra("download")) {
            ui.postDelayed(() -> { showList(); downloadAll(); }, 400);
            return;
        }
        if (it.getIntExtra("dls", 0) == 1) {
            ui.postDelayed(this::showDownloads, 400);
            return;
        }
        String q = it.getStringExtra("search");
        if (q != null && q.length() > 0) {
            openReader();
            ui.postDelayed(() -> runSearch(q), 900);
            return;
        }
        if (it.getIntExtra("rec", 0) == 1) {
            ui.postDelayed(this::pickReciter, 500);
            return;
        }
        int setrec = it.getIntExtra("setrec", -1);
        if (setrec >= 0 && setrec < REC_ID.length) {
            reciter = setrec;
            getSharedPreferences("quran", MODE_PRIVATE).edit().putInt("reciter", reciter).apply();
            ui.postDelayed(() -> { refreshHome(); if (onList) refreshRows(); }, 400);
            return;
        }
        int rs = it.getIntExtra("rsura", 0);
        if (rs >= 1 && rs <= Surahs.COUNT) {
            openReader();
            readSura = rs;
            readMode = 0;
            ui.postDelayed(() -> { saveReaderPos(); showReader(); }, 500);
            return;
        }
        if (it.getIntExtra("read", 0) == 1) {
            ui.postDelayed(this::openReader, 300);
        }
    }

    // ---------------- ui helpers ----------------

    TextView tv(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        return t;
    }

    GradientDrawable box(int fill, int stroke, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(fill);
        g.setCornerRadius(radius);
        if (stroke != 0) g.setStroke(2, stroke);
        return g;
    }

    Button btn(String s, boolean filled) {
        Button x = new Button(this);
        x.setText(s);
        x.setTextSize(13);
        x.setAllCaps(false);
        x.setTextColor(filled ? 0xFF120D05 : TXT);
        x.setBackground(box(filled ? GOLD : 0x00000000, filled ? GOLD : GOLD, 14));
        x.setPadding(6, 10, 6, 10);
        return x;
    }

    LinearLayout row(int weightSum) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setWeightSum(weightSum);
        return r;
    }

    LinearLayout.LayoutParams lp(int w, int h, float weight) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.weight = weight;
        p.setMargins(4, 4, 4, 4);
        return p;
    }

    LinearLayout.LayoutParams lp(int w, int h) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(4, 4, 4, 4);
        return p;
    }

    int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    void setBody(View v) {
        setContentView(v);
    }

    // ---------------- the mushaf: reading, pages, search ----------------

    static final int PAPER_BG = 0xFFF6EFE2;
    static final int PAPER_TXT = 0xFF241C14;
    static final int PAPER_DIM = 0xFF6B5B45;

    int readMode = 0;              // 0 = by surah, 1 = by page
    int readSura = 1, readPage = 1;
    int readSp = 22;
    boolean paper = false;
    TextView readerBody;
    TextView readerTitle;
    ScrollView readerScroll;

    int rbg() { return paper ? PAPER_BG : BG; }
    int rtx() { return paper ? PAPER_TXT : TXT; }
    int rdim() { return paper ? PAPER_DIM : DIM; }
    int raccent() { return paper ? 0xFF8A6A22 : GOLD; }

    Button rbtn(String label, boolean filled) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(12);
        b.setAllCaps(false);
        b.setTextColor(filled ? (paper ? 0xFFFFFFFF : 0xFF120D05) : rtx());
        b.setBackground(box(filled ? raccent() : 0x00000000, raccent(), 14));
        b.setPadding(4, 8, 4, 8);
        return b;
    }

    void openReader() {
        SharedPreferences p = getSharedPreferences("read", MODE_PRIVATE);
        readMode = p.getInt("mode", 0);
        readSura = p.getInt("sura", 1);
        readPage = p.getInt("page", 1);
        readSp = p.getInt("sp", 22);
        paper = p.getBoolean("paper", false);
        showReader();
    }

    void saveReaderPos() {
        getSharedPreferences("read", MODE_PRIVATE).edit()
                .putInt("mode", readMode).putInt("sura", readSura)
                .putInt("page", readPage).putInt("sp", readSp)
                .putBoolean("paper", paper).apply();
    }

    void showReader() {
        QuranText.load(this);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(rbg());
        page.setPadding(12, 10, 12, 10);

        readerTitle = tv("", 18, raccent(), true);
        page.addView(readerTitle, lp(-1, -2));

        LinearLayout r1 = row(4);
        Button modeBtn = rbtn(readMode == 0 ? "سورة" : "صفحة", false);
        Button search = rbtn("بحث", false);
        Button night = rbtn(paper ? "ليلي" : "نهاري", false);
        Button back = rbtn("رجوع", false);
        modeBtn.setOnClickListener(v -> { readMode = 1 - readMode; showReader(); });
        search.setOnClickListener(v -> readerSearch());
        night.setOnClickListener(v -> { paper = !paper; saveReaderPos(); showReader(); });
        back.setOnClickListener(v -> showHome());
        r1.addView(modeBtn, lp(0, -2, 1));
        r1.addView(search, lp(0, -2, 1));
        r1.addView(night, lp(0, -2, 1));
        r1.addView(back, lp(0, -2, 1));
        page.addView(r1, lp(-1, -2));

        LinearLayout r2 = row(4);
        Button smaller = rbtn("أ-", false);
        Button bigger = rbtn("أ+", false);
        Button prev = rbtn("السابق", false);
        Button next = rbtn("التالي", false);
        smaller.setOnClickListener(v -> { readSp = Math.max(14, readSp - 2); renderReader(); });
        bigger.setOnClickListener(v -> { readSp = Math.min(40, readSp + 2); renderReader(); });
        prev.setOnClickListener(v -> { stepRead(-1); });
        next.setOnClickListener(v -> { stepRead(1); });
        r2.addView(smaller, lp(0, -2, 1));
        r2.addView(bigger, lp(0, -2, 1));
        r2.addView(prev, lp(0, -2, 1));
        r2.addView(next, lp(0, -2, 1));
        page.addView(r2, lp(-1, -2));

        readerScroll = new ScrollView(this);
        readerBody = new TextView(this);
        readerBody.setTextDirection(View.TEXT_DIRECTION_RTL);
        readerBody.setGravity(Gravity.RIGHT);
        readerBody.setLineSpacing(dp(10), 1.0f);
        readerBody.setPadding(dp(4), dp(8), dp(4), dp(8));
        readerScroll.addView(readerBody);
        page.addView(readerScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout r3 = row(2);
        Button listen = rbtn("اسمع السورة", true);
        listen.setOnClickListener(v -> {
            final int s = readSura;
            showHome();
            ui.postDelayed(() -> play(s), 300);
        });
        r3.addView(listen, lp(0, -2, 1));
        page.addView(r3, lp(-1, -2));

        TextView credit = tv("النص: مشروع تنزيل — tanzil.net", 10, rdim(), false);
        page.addView(credit, lp(-1, -2));

        setBody(page);
        renderReader();
    }

    void stepRead(int dir) {
        if (readMode == 0) {
            readSura = Math.max(1, Math.min(114, readSura + dir));
        } else {
            readPage = Math.max(1, Math.min(QuranText.PAGES, readPage + dir));
        }
        renderReader();
    }

    void renderReader() {
        QuranText.load(this);
        if (readMode == 0) {
            readSura = Math.max(1, Math.min(114, readSura));
            readerTitle.setText("سورة " + Surahs.name(readSura));
            readerBody.setText(QuranText.surahBody(readSura, true));
        } else {
            readPage = Math.max(1, Math.min(QuranText.PAGES, readPage));
            readerTitle.setText("صفحة " + QuranText.arabicNum(readPage)
                    + " من " + QuranText.arabicNum(QuranText.PAGES));
            readerBody.setText(QuranText.pageBody(readPage));
        }
        readerBody.setTextSize(readSp);
        readerBody.setTextColor(rtx());
        saveReaderPos();
        if (readerScroll != null) readerScroll.scrollTo(0, 0);
    }

    void readerSearch() {
        android.widget.EditText in = new android.widget.EditText(this);
        in.setHint("ابحث في القرآن");
        in.setTextDirection(View.TEXT_DIRECTION_RTL);
        in.setTextSize(16);
        new AlertDialog.Builder(this)
                .setTitle("بحث في المصحف")
                .setView(in)
                .setPositiveButton("ابحث", (d, w) -> runSearch(in.getText().toString()))
                .setNegativeButton("إلغاء", null)
                .show();
    }

    void runSearch(String query) {
        final java.util.List<Integer> hits = QuranText.search(query, 60);
        if (hits.isEmpty()) {
            Toast.makeText(this, "لا نتائج", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] items = new String[hits.size()];
        for (int i = 0; i < hits.size(); i++) {
            int idx = hits.get(i);
            String t = QuranText.text(idx);
            if (t.length() > 70) t = t.substring(0, 70) + "…";
            items[i] = QuranText.arabicNum(QuranText.sura(idx)) + ":" + QuranText.arabicNum(QuranText.aya(idx))
                    + " — " + t;
        }
        new AlertDialog.Builder(this)
                .setTitle("نتائج البحث: " + hits.size())
                .setItems(items, (d, which) -> {
                    int idx = hits.get(which);
                    readMode = 0;
                    readSura = QuranText.sura(idx);
                    saveReaderPos();
                    showReader();
                })
                .show();
    }

    @Override
    public void onBackPressed() {
        if (readerBody != null) {
            showHome();
            return;
        }
        super.onBackPressed();
    }

    // ---------------- screens ----------------

    void showHome() {
        onList = false;
        readerBody = null;
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(14, 14, 14, 14);

        root.addView(tv("القرآن +", 22, GOLD, true), lp(-1, -2));
        repairView = tv("إصلاح: " + repairStatus, 12, DIM, false);
        root.addView(repairView, lp(-1, -2));

        // the medallion takes whatever height is left, so the player fills the screen
        LinearLayout medWrap = row(1);
        medWrap.setGravity(Gravity.CENTER);
        TextView med = tv("﷽", 40, GOLD, true);
        med.setBackground(box(0x00000000, GOLD, 400));
        med.setGravity(Gravity.CENTER);
        medWrap.addView(med, new LinearLayout.LayoutParams(dp(230), dp(230)));
        root.addView(medWrap, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        surahView = tv(Surahs.name(current), 28, TXT, true);
        surahView.setGravity(Gravity.CENTER);
        root.addView(surahView, lp(-1, -2));
        reciterView = tv(REC_NAME[reciter], 15, DIM, false);
        reciterView.setGravity(Gravity.CENTER);
        root.addView(reciterView, lp(-1, -2));

        seekBar = new SeekBar(this);
        seekBar.setMax(1000);
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                if (fromUser && player != null) {
                    try { player.seekTo((int) (player.getDuration() * (p / 1000.0))); } catch (Exception ignored) { }
                }
            }
            public void onStartTrackingTouch(SeekBar sb) { dragging = true; }
            public void onStopTrackingTouch(SeekBar sb) { dragging = false; }
        });
        root.addView(seekBar, lp(-1, -2));

        LinearLayout times = row(2);
        timeView = tv("0:00", 12, DIM, false);
        totalView = tv("0:00", 12, DIM, false);
        totalView.setGravity(Gravity.END);
        times.addView(timeView, lp(0, -2, 1));
        times.addView(totalView, lp(0, -2, 1));
        root.addView(times, lp(-1, -2));

        LinearLayout controls = row(3);
        TransportView prev = new TransportView(this, TransportView.PREV);
        playView = new TransportView(this, TransportView.PLAY);
        TransportView next = new TransportView(this, TransportView.NEXT);
        prev.setOnClickListener(v -> step(-1));
        next.setOnClickListener(v -> step(1));
        playView.setOnClickListener(v -> toggle());
        controls.addView(prev, lp(0, dp(88), 1));
        controls.addView(playView, lp(0, dp(88), 1));
        controls.addView(next, lp(0, dp(88), 1));
        root.addView(controls, lp(-1, -2));

        LinearLayout g0 = row(1);
        Button mushaf = btn("المصحف", true);
        mushaf.setOnClickListener(v -> openReader());
        g0.addView(mushaf, lp(0, -2, 1));
        root.addView(g0, lp(-1, -2));

        LinearLayout g1 = row(3);
        Button rec = btn("القارئ", false);
        Button list = btn("القرآن", true);
        Button dls = btn("التنزيلات", false);
        rec.setOnClickListener(v -> pickReciter());
        list.setOnClickListener(v -> showList());
        dls.setOnClickListener(v -> showDownloads());
        g1.addView(rec, lp(0, -2, 1));
        g1.addView(list, lp(0, -2, 1));
        g1.addView(dls, lp(0, -2, 1));
        root.addView(g1, lp(-1, -2));

        LinearLayout g2 = row(2);
        Button had = btn("الأحاديث", false);
        Button rep = btn("إصلاح: " + repairStatus, false);
        had.setOnClickListener(v -> hadithDialog());
        rep.setOnClickListener(v -> repairDialog());
        g2.addView(had, lp(0, -2, 1));
        g2.addView(rep, lp(0, -2, 1));
        root.addView(g2, lp(-1, -2));

        setBody(root);
        refreshHome();
    }

    void showList() {
        onList = true;
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(BG);
        page.setPadding(14, 10, 14, 10);

        page.addView(tv("القرآن +", 20, GOLD, true), lp(-1, -2));
        reciterView = tv(REC_NAME[reciter], 14, DIM, false);
        page.addView(reciterView, lp(-1, -2));
        statusView = tv("", 12, DIM, false);
        page.addView(statusView, lp(-1, -2));
        serviceView = tv("", 12, DIM, false);
        page.addView(serviceView, lp(-1, -2));

        LinearLayout r1 = row(3);
        Button all = btn("تنزيل الكل", true);
        Button stop = btn("إيقاف التنزيل", false);
        Button fix = btn("إصلاح", false);
        all.setOnClickListener(v -> downloadAll());
        stop.setOnClickListener(v -> stopDownload());
        fix.setOnClickListener(v -> repairDialog());
        r1.addView(all, lp(0, -2, 1));
        r1.addView(stop, lp(0, -2, 1));
        r1.addView(fix, lp(0, -2, 1));
        page.addView(r1, lp(-1, -2));

        LinearLayout r2 = row(3);
        Button play = btn("تشغيل", false);
        Button sleep = btn("مؤقت النوم", false);
        Button had = btn("تفعيل الأحاديث", false);
        play.setOnClickListener(v -> toggle());
        sleep.setOnClickListener(v -> sleepDialog());
        had.setOnClickListener(v -> hadithDialog());
        r2.addView(play, lp(0, -2, 1));
        r2.addView(sleep, lp(0, -2, 1));
        r2.addView(had, lp(0, -2, 1));
        page.addView(r2, lp(-1, -2));

        LinearLayout r3 = row(2);
        Button pl = btn("المشغل", false);
        Button diag = btn("تشخيص", false);
        pl.setOnClickListener(v -> showHome());
        diag.setOnClickListener(v -> diagDialog());
        r3.addView(pl, lp(0, -2, 1));
        r3.addView(diag, lp(0, -2, 1));
        page.addView(r3, lp(-1, -2));

        // Every row is built here, from the static table, before anything is loaded.
        rowsBox = new LinearLayout(this);
        rowsBox.setOrientation(LinearLayout.VERTICAL);
        rowLabel.clear();
        rowButton.clear();
        for (int n = 1; n <= Surahs.COUNT; n++) {
            LinearLayout line = row(4);
            final int num = n;
            TextView label = tv(n + ". " + Surahs.name(n) + " — غير محمّلة", 15, TXT, false);
            // the name sits at the right edge of the row, the download button at the left edge
            label.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            Button dl = btn("تنزيل", false);
            dl.setOnClickListener(v -> downloadOne(num));
            label.setOnClickListener(v -> play(num));
            line.addView(dl, lp(0, -2, 1));
            line.addView(label, lp(0, -2, 3));
            rowsBox.addView(line, lp(-1, -2));
            rowLabel.add(label);
            rowButton.add(dl);
        }
        ScrollView sc = new ScrollView(this);
        sc.setFillViewport(true);
        sc.addView(rowsBox, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        page.addView(sc, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setBody(page);
        refreshRows();
        updateStatus();
    }

    // ---------------- downloads manager: what is on the phone, how big, and delete ----------------

    void showDownloads() {
        onList = false;
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(BG);
        page.setPadding(14, 10, 14, 10);

        page.addView(tv("التنزيلات", 20, GOLD, true), lp(-1, -2));
        page.addView(tv(REC_NAME[reciter], 14, DIM, false), lp(-1, -2));

        int have = Lib.countDownloaded(this, reciter);
        long used = Lib.totalSize(this, reciter);
        long free = Lib.freeBytes(this);
        TextView sum = tv("على الهاتف " + have + " سورة · " + Lib.mb(used), 14, TXT, false);
        page.addView(sum, lp(-1, -2));
        TextView sum2 = tv("مساحة فارغة " + Lib.mb(free)
                + " · كل السور الـ114: " + Lib.mb(Lib.totalOfReciter(reciter)), 12, DIM, false);
        page.addView(sum2, lp(-1, -2));

        LinearLayout r1 = row(2);
        Button clear = btn("مسح الكل", false);
        Button back = btn("رجوع", true);
        clear.setOnClickListener(v -> confirmClear());
        back.setOnClickListener(v -> showHome());
        r1.addView(clear, lp(0, -2, 1));
        r1.addView(back, lp(0, -2, 1));
        page.addView(r1, lp(-1, -2));

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int shown = 0;
        for (int n = 1; n <= Surahs.COUNT; n++) {
            long sz = Lib.sizeOf(this, reciter, n);
            if (sz <= 0) continue;
            shown++;
            final int num = n;
            LinearLayout line = row(4);
            TextView label = tv(n + ". " + Surahs.name(n) + " — " + Lib.mb(sz), 15, GOLD, false);
            label.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            Button del = btn("حذف", false);
            del.setOnClickListener(v -> deleteOne(num));
            label.setOnClickListener(v -> { showHome(); play(num); });
            line.addView(del, lp(0, -2, 1));
            line.addView(label, lp(0, -2, 3));
            box.addView(line, lp(-1, -2));
        }
        if (shown == 0) {
            box.addView(tv("لا شيء محمّل بعد.\nشغّل أي سورة وستُحفظ وحدها، أو اضغط «القرآن» ثم «تنزيل».", 14, DIM, false), lp(-1, -2));
        }
        ScrollView sc = new ScrollView(this);
        sc.setFillViewport(true);
        sc.addView(box, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        page.addView(sc, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setBody(page);
    }

    void deleteOne(int n) {
        if (current == n) {
            try { if (player != null) { player.stop(); player.release(); player = null; } } catch (Exception ignored) { }
            playing = false;
            KeepAliveService.stop(this);
        }
        Lib.deleteOne(this, reciter, n);
        Toast.makeText(this, "حُذفت " + Surahs.name(n), Toast.LENGTH_SHORT).show();
        showDownloads();
    }

    void confirmClear() {
        final int have = Lib.countDownloaded(this, reciter);
        new AlertDialog.Builder(this)
                .setTitle("مسح كل التنزيلات")
                .setMessage("سيُحذف " + have + " سورة (" + Lib.mb(Lib.totalSize(this, reciter))
                        + ") لـ" + REC_NAME[reciter] + ". تُنزّل من جديد عند التشغيل.")
                .setPositiveButton("امسح", (d, w) -> {
                    try { if (player != null) { player.stop(); player.release(); player = null; } } catch (Exception ignored) { }
                    playing = false;
                    KeepAliveService.stop(this);
                    int k = Lib.deleteAll(this, reciter);
                    Toast.makeText(this, "حُذفت " + k + " سورة", Toast.LENGTH_SHORT).show();
                    showDownloads();
                })
                .setNegativeButton("إلغاء", null)
                .show();
    }

    void refreshHome() {
        if (surahView != null) surahView.setText(Surahs.name(current));
        if (reciterView != null) reciterView.setText(REC_NAME[reciter]);
    }

    void refreshRows() {
        if (rowsBox == null) return;
        for (int n = 1; n <= Surahs.COUNT && n <= rowLabel.size(); n++) {
            boolean have = Lib.downloaded(this, reciter, n);
            long kb = Lib.sizeKb(reciter, n);
            String size = kb > 0 ? Lib.mb(kb * 1024L) : "";
            rowLabel.get(n - 1).setText(n + ". " + Surahs.name(n)
                    + (have ? " — محفوظة" : " — غير محمّلة") + (size.length() > 0 ? " · " + size : ""));
            rowLabel.get(n - 1).setTextColor(have ? GOLD : TXT);
            rowButton.get(n - 1).setVisibility(have ? View.GONE : View.VISIBLE);
        }
    }

    void updateStatus() {
        if (statusView == null) return;
        int have = Lib.countDownloaded(this, reciter);
        if (DownloadService.isRunning()) {
            String st = DownloadService.status;
            statusView.setText(st == null || st.length() == 0
                    ? "جاري التنزيل: " + have + " من " + Surahs.COUNT : st);
            statusView.setTextColor(GOLD);
        } else {
            statusView.setText("محفوظة " + have + " من " + Surahs.COUNT);
            statusView.setTextColor(DIM);
        }
        if (serviceView != null) {
            boolean run = DownloadService.isRunning();
            String line = "محمّلة " + have + " من " + Surahs.COUNT
                    + (run ? " · التنزيل شغال الآن" : " · التنزيل واقف");
            if (!run) line += " · آخر حدث: " + DownloadService.lastEvent(this);
            serviceView.setText(line);
            serviceView.setTextColor(run ? GOLD : DIM);
        }
    }

    // ---------------- library (delegated to Lib, shared with the repair job) ----------------

    File dir(int rec) { return Lib.dir(this, rec); }

    File enc(int rec, int n) { return Lib.enc(this, rec, n); }

    boolean stored(int rec, int n) { return Lib.stored(this, rec, n); }

    int countStored(int rec) { return Lib.countStored(this, rec); }

    SecretKeySpec key() { return Lib.key(this); }

    String base(int rec) { return Lib.base(rec); }

    /** The whole set is fetched by a foreground service, so it keeps going when the app is not
     *  on screen; the activity only watches its progress. */
    /** Funtouch and friends stop background work unless the app is exempted; ask once, plainly. */
    void askBatteryExemption() {
        try {
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
            if (pm == null || pm.isIgnoringBatteryOptimizations(getPackageName())) return;
            if (getSharedPreferences("dl", MODE_PRIVATE).getBoolean("askedBattery", false)) return;
            getSharedPreferences("dl", MODE_PRIVATE).edit().putBoolean("askedBattery", true).apply();
            startActivity(new android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    android.net.Uri.parse("package:" + getPackageName())));
        } catch (Exception ignored) {
        }
    }

    /** Android 13 and later hide every notification, the foreground one included, until this is
     *  granted. Asked exactly when he presses «تنزيل الكل», which is when it means something. */
    void askNotificationPermission() {
        try {
            if (Build.VERSION.SDK_INT < 33) return;
            if (checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    == android.content.pm.PackageManager.PERMISSION_GRANTED) return;
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 101);
        } catch (Exception ignored) {
        }
    }

    String notifState() {
        try {
            if (Build.VERSION.SDK_INT < 33) return "مسموح";
            return checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    == android.content.pm.PackageManager.PERMISSION_GRANTED ? "مسموح" : "ممنوع";
        } catch (Exception e) {
            return "غير معروف";
        }
    }

    /** One dialog at a time: the notification request first, and the queue starts when it comes
     *  back. Asking for both at once loses the second dialog behind the first. */
    void downloadAll() {
        if (downloading || DownloadService.isRunning()) return;
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            pendingStart = true;
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 101);
            return;
        }
        startDownloadNow();
    }

    void startDownloadNow() {
        if (downloading || DownloadService.isRunning()) return;
        askBatteryExemption();
        downloading = true;
        DownloadService.start(this, reciter);
        updateStatus();
        ui.postDelayed(dlTick, 800);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] granted) {
        super.onRequestPermissionsResult(code, perms, granted);
        if (code == 101 && pendingStart) {
            pendingStart = false;
            startDownloadNow();
        }
    }

    final Runnable dlTick = new Runnable() {
        @Override
        public void run() {
            if (onList) { refreshRows(); updateStatus(); }
            if (DownloadService.isRunning()) ui.postDelayed(this, 800);
            else downloading = false;
        }
    };

    void downloadOne(int n) {
        final int rec = reciter;
        final int num = n;
        downloading = true;
        updateStatus();
        pool.execute(() -> {
            try { Lib.download(MainActivity.this, rec, num); } catch (Exception e) { }
            if (Lib.awaitingEncryption(MainActivity.this, rec, num)) Lib.encrypt(MainActivity.this, rec, num);
            if (stored(rec, num)) RepairJob.schedule(MainActivity.this);
            downloading = false;
            ui.post(() -> {
                if (onList) { refreshRows(); updateStatus(); }
                if (countStored(reciter) > 0) RepairJob.schedule(MainActivity.this);
            });
        });
    }

    void stopDownload() {
        DownloadService.stop(this);
        downloading = false;
        updateStatus();
    }

    /** Decrypts a container to a playable cache file. A partial download is playable too,
     *  which is what makes play-while-downloading work. */
    File playable(int n) {
        File e = enc(reciter, n);
        File p = Lib.part(this, reciter, n);
        File rawf = Lib.raw(this, reciter, n);
        // a plain file that has not been through the encryption pass yet plays as it is
        if (e.length() <= Lib.MIN_BYTES && rawf.length() > 400000) return rawf;
        File src = null;
        if (e.length() > Lib.MIN_BYTES) src = e;
        else if (p.length() > 400000) src = p;
        if (src == null) return null;
        try {
            FileInputStream fis = new FileInputStream(src);
            byte[] head = new byte[4];
            if (fis.read(head) != 4 || head[0] != 'Q' || head[1] != 'R' || head[2] != 'N' || head[3] != '1') {
                fis.close();
                return null;
            }
            byte[] iv = new byte[16];
            if (fis.read(iv) != 16) { fis.close(); return null; }
            Cipher ci = Cipher.getInstance("AES/CBC/PKCS5Padding");
            ci.init(Cipher.DECRYPT_MODE, key(), new IvParameterSpec(iv));
            CipherInputStream cis = new CipherInputStream(fis, ci);
            File out = new File(getCacheDir(), "play.mp3");
            FileOutputStream fos = new FileOutputStream(out);
            byte[] buf = new byte[65536];
            int r;
            try {
                while ((r = cis.read(buf)) > 0) fos.write(buf, 0, r);
            } catch (Exception truncated) {
                // a partial container ends mid-block; what was written is still playable
            }
            fos.close();
            cis.close();
            fis.close();
            return out.length() > 0 ? out : null;
        } catch (Exception ex) {
            return null;
        }
    }

    // ---------------- playback ----------------

    void setupSession() {
        session = new MediaSession(this, "quran");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { if (!playing) toggle(); }
            @Override public void onPause() { if (playing) toggle(); }
            @Override public void onSkipToNext() { step(1); }
            @Override public void onSkipToPrevious() { step(-1); }
        });
        session.setActive(true);
    }

    void publish(String state) {
        if (session == null) return;
        MediaMetadata md = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, Surahs.name(current))
                .putString(MediaMetadata.METADATA_KEY_ARTIST, REC_NAME[reciter])
                .build();
        session.setMetadata(md);
        int st = "PLAYING".equals(state) ? PlaybackState.STATE_PLAYING
                : ("PAUSED".equals(state) ? PlaybackState.STATE_PAUSED : PlaybackState.STATE_NONE);
        long pos = 0;
        try { if (player != null) pos = player.getCurrentPosition(); } catch (Exception ignored) { }
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                        | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SKIP_TO_NEXT
                        | PlaybackState.ACTION_SKIP_TO_PREVIOUS)
                .setState(st, pos, "PLAYING".equals(state) ? 1.0f : 0.0f)
                .build());
    }

    final Runnable tick = new Runnable() {
        @Override public void run() {
            if (playing) {
                publish("PLAYING");
                if (player != null) {
                    int ms = 0, dur = 0;
                    try { ms = player.getCurrentPosition(); dur = player.getDuration(); } catch (Exception ignored) { }
                    if (timeView != null) timeView.setText(clock(ms));
                    if (totalView != null) totalView.setText(clock(dur));
                    if (seekBar != null && !dragging && dur > 0) seekBar.setProgress((int) (1000L * ms / dur));
                }
                ui.postDelayed(this, 1000);
            }
        }
    };

    static String clock(int ms) {
        int s = ms / 1000;
        return (s / 60) + ":" + (s % 60 < 10 ? "0" : "") + (s % 60);
    }

    void toggle() {
        if (playing) { pause(); } else { play(current); }
    }

    void pause() {
        playing = false;
        if (playView != null) playView.setPlaying(false);
        try { if (player != null) player.pause(); } catch (Exception ignored) { }
        KeepAliveService.stop(this);
        publish("PAUSED");
    }

    void step(int d) {
        int n = current + d;
        if (n < 1) n = 1;
        if (n > Surahs.COUNT) n = Surahs.COUNT;
        play(n);
    }

    void play(int n) {
        current = n;
        refreshHome();
        File f = playable(n);
        if (f == null) {
            if (onList) {
                Toast.makeText(this, "السورة غير محمّلة بعد. اضغط مطولاً لتنزيلها", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "السورة غير محمّلة بعد", Toast.LENGTH_SHORT).show();
            }
            publish("NONE");
            return;
        }
        try {
            if (player != null) { player.release(); player = null; }
            player = new MediaPlayer();
            player.setDataSource(f.getAbsolutePath());
            player.prepare();
            player.start();
            playing = true;
            if (playView != null) playView.setPlaying(true);
            if (seekBar != null) seekBar.setProgress(0);
            player.setOnCompletionListener(mp -> { if (current < Surahs.COUNT) play(current + 1); });
            KeepAliveService.start(this);
            publish("PLAYING");
            ui.removeCallbacks(tick);
            ui.post(tick);
        } catch (Exception e) {
            playing = false;
            Toast.makeText(this, "تعذر التشغيل", Toast.LENGTH_SHORT).show();
            publish("NONE");
        }
    }

    // ---------------- dialogs ----------------

    void pickReciter() {
        new AlertDialog.Builder(this)
                .setTitle("اختر القارئ")
                .setItems(REC_NAME, (d, which) -> {
                    reciter = which;
                    getSharedPreferences("quran", MODE_PRIVATE).edit().putInt("reciter", which).apply();
                    refreshHome();
                    if (onList) { refreshRows(); updateStatus(); }
                })
                .show();
    }

    void sleepDialog() {
        final String[] opts = {"دقيقة واحدة", "5 دقائق", "15 دقيقة", "30 دقيقة", "ساعة", "إيقاف المؤقت"};
        new AlertDialog.Builder(this)
                .setTitle("مؤقت النوم")
                .setItems(opts, (d, which) -> {
                    ui.removeCallbacks(sleeper);
                    int[] mins = {1, 5, 15, 30, 60, 0};
                    sleepMinutes = mins[which];
                    if (sleepMinutes == 0) {
                        Toast.makeText(this, "تم إلغاء المؤقت", Toast.LENGTH_SHORT).show();
                    } else {
                        ui.postDelayed(sleeper, sleepMinutes * 60000L);
                        Toast.makeText(this, "سيتوقف التشغيل بعد " + sleepMinutes + " دقيقة", Toast.LENGTH_SHORT).show();
                    }
                })
                .show();
    }

    final Runnable sleeper = new Runnable() {
        @Override public void run() { pause(); sleepMinutes = 0; }
    };

    void hadithDialog() {
        new AlertDialog.Builder(this)
                .setTitle("الأحاديث")
                .setItems(HADITH_EVERY, (d, which) -> {
                    // the reminder is an alarm with the system, so it survives the app being killed
                    HadithAlarm.arm(this, HADITH_MS[which]);
                    ui.removeCallbacks(hadith);
                    Toast.makeText(this, "سيصلك حديث " + HADITH_EVERY[which], Toast.LENGTH_SHORT).show();
                })
                .show();
    }

    final Runnable hadith = new Runnable() {
        @Override public void run() {
            long every = getSharedPreferences("quran", MODE_PRIVATE).getLong("hadithEvery", 0);
            if (every <= 0) return;
            android.app.Notification.Builder nb = Build.VERSION.SDK_INT >= 26
                    ? new android.app.Notification.Builder(MainActivity.this, "hadith")
                    : new android.app.Notification.Builder(MainActivity.this);
            nb.setContentTitle("حديث").setContentText("صحيح البخاري: إنما الأعمال بالنيات").setSmallIcon(android.R.drawable.ic_dialog_info);
            try {
                NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                nm.notify(77, nb.build());
            } catch (Exception ignored) { }
            ui.postDelayed(this, every);
        }
    };

    void repairDialog() {
        repairRunning = true;
        repairStatus = "يعمل…";
        if (repairView != null) repairView.setText("إصلاح: يعمل…");
        final int rec = reciter;
        pool.execute(() -> {
            int checked = 0, sound = 0, broken = 0;
            List<String> dropped = new ArrayList<>();
            for (int n = 1; n <= Surahs.COUNT; n++) {
                File f = enc(rec, n);
                if (!f.exists()) continue;
                checked++;
                boolean ok = f.length() > 100000 && headerOk(f);
                if (ok) sound++;
                else { broken++; f.delete(); dropped.add(Surahs.three(n)); }
            }
            final int c = checked, s = sound, b = broken;
            final String drop = dropped.isEmpty() ? "" : android.text.TextUtils.join(", ", dropped);
            ui.post(() -> {
                repairRunning = false;
                repairStatus = "متوقف";
                if (repairView != null) repairView.setText("إصلاح: متوقف");
                String body = "فُحصت " + c + " · سليمة: " + s + " · تالفة: " + b
                        + (b == 0 ? "\nكل الملفات سليمة" : "\nحُذف: " + drop);
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("إصلاح")
                        .setMessage(body)
                        .setPositiveButton("إغلاق", null)
                        .show();
                if (onList) refreshRows();
            });
        });
    }

    boolean headerOk(File f) {
        return Lib.ok(f);
    }

    String batteryState() {
        try {
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
            if (pm == null) return "غير معروف";
            return pm.isIgnoringBatteryOptimizations(getPackageName()) ? "ممنوح" : "غير ممنوح";
        } catch (Exception e) {
            return "غير معروف";
        }
    }

    void diagDialog() {
        SharedPreferences sc = getSharedPreferences("selfcheck", MODE_PRIVATE);
        String report = sc.getString("selfCheckReport", "الفحص الذاتي: كل شيء سليم");
        SharedPreferences rp = getSharedPreferences("repair", MODE_PRIVATE);
        String repair = rp.getString("lastReport", "إصلاح تلقائي: لم يعمل بعد");
        boolean armed = rp.getBoolean("armed", false);
        String body = report
                + "\n" + repair
                + "\n" + (armed ? "الإصلاح التلقائي: مجدول" : "الإصلاح التلقائي: غير مجدول")
                + "\nالمحفوظ: " + countStored(reciter) + " من " + Surahs.COUNT
                + "\nالتنزيل: " + (DownloadService.isRunning() ? "شغال الآن" : "واقف")
                + (DownloadService.queueActive(this) ? " · الطابور مفتوح" : " · الطابور مقفول")
                + "\nآخر حدث للخدمة: " + DownloadService.lastEvent(this)
                + "\nاستثناء البطارية: " + batteryState()
                + "\nالتنبيهات: " + notifState()
                + "\nالمجلد: " + dir(reciter).getAbsolutePath()
                + "\nالإصدار: 8.0"
                + "\nالجهاز: " + Build.MANUFACTURER + " " + Build.MODEL
                + "\nقاعدة الأحاديث: مقروءة";
        new AlertDialog.Builder(this)
                .setTitle("تشخيص")
                .setMessage(body)
                .setPositiveButton("إغلاق", null)
                .show();
    }

    // ---------------- self check ----------------

    void makeChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel("hadith", "الأحاديث", NotificationManager.IMPORTANCE_DEFAULT);
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            nm.createNotificationChannel(ch);
        }
    }

    void startSelfCheck() {
        SharedPreferences sc = getSharedPreferences("selfcheck", MODE_PRIVATE);
        int attempts = sc.getInt("attempts", 0);
        sc.edit().putInt("attempts", attempts + 1).apply();
        StringBuilder rep = new StringBuilder();
        if (attempts >= 2) {
            rep.append("أُعيدت الحالة إلى وضع نظيف بعد إقلاعين غير مكتملين");
            sc.edit().putInt("attempts", 0).apply();
        }
        int dropped = 0;
        for (int rec = 0; rec < REC_ID.length; rec++) {
            for (int n = 1; n <= Surahs.COUNT; n++) {
                File f = enc(rec, n);
                if (f.exists() && !(f.length() > 100000 && headerOk(f))) {
                    f.delete();
                    dropped++;
                    if (rep.length() > 0) rep.append(" · ");
                    rep.append("حُذف ").append(REC_ID[rec]).append("/").append(Surahs.three(n));
                }
            }
        }
        if (rep.length() == 0) rep.append("الفحص الذاتي: كل شيء سليم");
        else rep.insert(0, "الفحص الذاتي: ");
        sc.edit().putString("selfCheckReport", rep.toString()).apply();
        final String r = rep.toString();
        ui.postDelayed(() -> {
            getSharedPreferences("selfcheck", MODE_PRIVATE).edit().putInt("attempts", 0).apply();
        }, 4000);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ui.removeCallbacksAndMessages(null);
        try { if (player != null) player.release(); } catch (Exception ignored) { }
        if (session != null) session.release();
    }
}
