package com.instinct.quran2;

import android.content.Context;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

/**
 * The mushaf text, bundled offline.
 *
 * The text is the Tanzil Quran text (Uthmani, version 1.1) copied verbatim, with its page
 * numbers from Tanzil's own metadata. Tanzil's terms allow verbatim copies in an application
 * as long as the source is named and linked, which the reader screen does. Nothing in this
 * file changes a single letter of the text.
 *
 * Asset format, one ayah per line: sura|aya|page|text
 */
public final class QuranText {

    public static final int AYAHS = 6236;
    public static final int PAGES = 604;

    private static int[] sura = new int[AYAHS];
    private static int[] aya = new int[AYAHS];
    private static int[] page = new int[AYAHS];
    private static String[] text = new String[AYAHS];
    private static String[] folded = new String[AYAHS];
    private static boolean loaded = false;

    private QuranText() {}

    public static synchronized void load(Context c) {
        if (loaded) return;
        List<int[]> head = new ArrayList<>();
        List<String> body = new ArrayList<>();
        try {
            BufferedReader r = new BufferedReader(
                    new InputStreamReader(c.getAssets().open("quran.txt"), "UTF-8"), 1 << 16);
            String line;
            while ((line = r.readLine()) != null) {
                if (line.length() == 0) continue;
                int a = line.indexOf('|');
                int b = line.indexOf('|', a + 1);
                int d = line.indexOf('|', b + 1);
                if (a < 0 || b < 0 || d < 0) continue;
                head.add(new int[]{Integer.parseInt(line.substring(0, a)),
                        Integer.parseInt(line.substring(a + 1, b)),
                        Integer.parseInt(line.substring(b + 1, d))});
                body.add(line.substring(d + 1));
            }
            r.close();
        } catch (Exception e) {
        }
        int n = Math.min(head.size(), AYAHS);
        for (int i = 0; i < n; i++) {
            int[] h = head.get(i);
            sura[i] = h[0];
            aya[i] = h[1];
            page[i] = h[2];
            text[i] = body.get(i);
        }
        loaded = true;
    }

    public static int count() {
        return AYAHS;
    }

    public static int sura(int i) {
        return sura[i];
    }

    public static int aya(int i) {
        return aya[i];
    }

    public static int page(int i) {
        return page[i];
    }

    public static String text(int i) {
        return text[i];
    }

    /** First ayah index of a surah, or -1. */
    public static int firstOfSura(int s) {
        for (int i = 0; i < AYAHS; i++) if (sura[i] == s) return i;
        return -1;
    }

    /** First ayah index of a page, or -1. */
    public static int firstOfPage(int p) {
        for (int i = 0; i < AYAHS; i++) if (page[i] == p) return i;
        return -1;
    }

    /** Index of a specific ayah, or -1. */
    public static int indexOf(int s, int a) {
        for (int i = 0; i < AYAHS; i++) if (sura[i] == s && aya[i] == a) return i;
        return -1;
    }

    static final char[] AR_DIGITS = {'٠', '١', '٢', '٣', '٤', '٥', '٦', '٧', '٨', '٩'};

    public static String arabicNum(int n) {
        StringBuilder sb = new StringBuilder();
        String s = Integer.toString(n);
        for (int i = 0; i < s.length(); i++) sb.append(AR_DIGITS[s.charAt(i) - '0']);
        return sb.toString();
    }

    /** The ayahs of one surah, with the ayah number set in the end-of-ayah sign. */
    public static String surahBody(int s, boolean withBasmala) {
        StringBuilder sb = new StringBuilder();
        if (withBasmala && s != 1 && s != 9) sb.append("بِسْمِ ٱللَّهِ ٱلرَّحْمَٰنِ ٱلرَّحِيمِ\n\n");
        for (int i = 0; i < AYAHS; i++) {
            if (sura[i] != s) continue;
            sb.append(text[i]).append(" \u06DD").append(arabicNum(aya[i])).append("  ");
        }
        return sb.toString();
    }

    /** The ayahs of one mushaf page. */
    public static String pageBody(int p) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < AYAHS; i++) {
            if (page[i] != p) continue;
            sb.append(text[i]).append(" \u06DD").append(arabicNum(aya[i])).append("  ");
        }
        return sb.toString();
    }

    public static int lastPage() {
        return PAGES;
    }

    /** Folds Arabic for search: diacritics, tatweel and alef/ya/ta variants. */
    public static String fold(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch >= 0x064B && ch <= 0x065F) continue;      // harakat
            if (ch == 0x0670 || ch == 0x0640) continue;       // superscript alef, tatweel
            if (ch >= 0x06D6 && ch <= 0x06ED) continue;       // quranic marks
            if (ch == 0x0622 || ch == 0x0623 || ch == 0x0625 || ch == 0x0671) ch = 0x0627;
            else if (ch == 0x0649) ch = 0x064A;
            else if (ch == 0x0629) ch = 0x0647;
            sb.append(ch);
        }
        return sb.toString();
    }

    private static void buildIndex() {
        if (folded[0] != null) return;
        for (int i = 0; i < AYAHS; i++) folded[i] = fold(text[i] == null ? "" : text[i]);
    }

    /** Offline search over the bundled text. Returns ayah indices, in mushaf order. */
    public static List<Integer> search(String query, int limit) {
        List<Integer> hits = new ArrayList<>();
        String q = fold(query == null ? "" : query).trim();
        if (q.length() < 2) return hits;
        buildIndex();
        for (int i = 0; i < AYAHS && hits.size() < limit; i++) {
            if (folded[i] != null && folded[i].contains(q)) hits.add(i);
        }
        return hits;
    }
}
