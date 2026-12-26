package com.instinct.quran2;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.security.SecureRandom;

import javax.crypto.Cipher;
import javax.crypto.CipherOutputStream;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Container format and library helpers, shared by the activity and the repair job. */
public final class Lib {

    public static final String FARES_BASE = "https://cdn.mp3quran.net/audio/fares-abbad/r1/";
    public static final String BASIT_BASE = "https://download.quranicaudio.com/quran/abdul_basit_murattal/";
    public static final String[] REC_ID = {"fares", "basit"};
    public static final String[] REC_NAME = {"فارس عباد", "عبد الباسط عبد الصمد"};
    public static final int MIN_BYTES = 100000;

    private Lib() {}

    public static String base(int rec) {
        return rec == 0 ? FARES_BASE : BASIT_BASE;
    }

    public static File dir(Context c, int rec) {
        File d = new File(c.getFilesDir(), "quran/" + REC_ID[rec]);
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public static File enc(Context c, int rec, int n) {
        return new File(dir(c, rec), Surahs.three(n) + ".enc");
    }

    public static File part(Context c, int rec, int n) {
        return new File(dir(c, rec), Surahs.three(n) + ".part");
    }

    public static boolean stored(Context c, int rec, int n) {
        return enc(c, rec, n).length() > MIN_BYTES;
    }

    public static int countStored(Context c, int rec) {
        int k = 0;
        for (int n = 1; n <= Surahs.COUNT; n++) if (stored(c, rec, n)) k++;
        return k;
    }

    public static SecretKeySpec key(Context c) {
        SharedPreferences p = c.getSharedPreferences("quran", Context.MODE_PRIVATE);
        String k = p.getString("aes", null);
        if (k == null) {
            byte[] raw = new byte[32];
            new SecureRandom().nextBytes(raw);
            k = Base64.encodeToString(raw, Base64.NO_WRAP);
            p.edit().putString("aes", k).apply();
        }
        return new SecretKeySpec(Base64.decode(k, Base64.NO_WRAP), "AES");
    }

    /** True when the container starts with QRN1 and is big enough to hold audio. */
    public static boolean ok(File f) {
        if (f == null || !f.exists() || f.length() <= MIN_BYTES) return false;
        try {
            FileInputStream in = new FileInputStream(f);
            byte[] h = new byte[4];
            boolean good = in.read(h) == 4 && h[0] == 'Q' && h[1] == 'R' && h[2] == 'N' && h[3] == '1';
            in.close();
            return good;
        } catch (Exception e) {
            return false;
        }
    }

    static String key(int rec, int n) {
        return REC_ID[rec] + "/" + Surahs.three(n);
    }

    static String hex(byte[] raw) {
        StringBuilder sb = new StringBuilder();
        for (byte b : raw) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    static String sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        FileInputStream in = new FileInputStream(f);
        byte[] buf = new byte[65536];
        int r;
        while ((r = in.read(buf)) > 0) md.update(buf, 0, r);
        in.close();
        return hex(md.digest());
    }

    /**
     * The full check used by the 12-hour repair: header, minimum size, and the length and
     * SHA-256 recorded when the container was written, so damage that keeps the size is
     * caught too. Containers written before digests existed fall back to header and size.
     */
    public static boolean ok(Context c, int rec, int n) {
        File f = enc(c, rec, n);
        if (!ok(f)) return false;
        SharedPreferences p = c.getSharedPreferences("lib", Context.MODE_PRIVATE);
        String k = key(rec, n);
        long want = p.getLong("l:" + k, -1L);
        String wantHex = p.getString("h:" + k, null);
        if (want <= 0 || wantHex == null) return true;
        if (f.length() != want) return false;
        try {
            return wantHex.equals(sha256(f));
        } catch (Exception e) {
            return false;
        }
    }

    /** Downloads one surah and writes QRN1 + IV + AES-CBC. Used by the activity and the repair job. */
    public static void fetch(Context c, int rec, int n) throws Exception {
        URL u = new URL(base(rec) + Surahs.three(n) + ".mp3");
        HttpURLConnection conn = (HttpURLConnection) u.openConnection();
        conn.setConnectTimeout(20000);
        conn.setReadTimeout(60000);
        conn.setRequestProperty("User-Agent", "quran-app/8.0");
        int code = conn.getResponseCode();
        if (code != 200) throw new IOException("http " + code);
        File tmp = part(c, rec, n);
        byte[] iv = new byte[16];
        new SecureRandom().nextBytes(iv);
        Cipher ci = Cipher.getInstance("AES/CBC/PKCS5Padding");
        ci.init(Cipher.ENCRYPT_MODE, key(c), new IvParameterSpec(iv));
        FileOutputStream fos = new FileOutputStream(tmp);
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        java.security.DigestOutputStream dos = new java.security.DigestOutputStream(fos, md);
        dos.write("QRN1".getBytes("US-ASCII"));
        dos.write(iv);
        CipherOutputStream cos = new CipherOutputStream(dos, ci);
        InputStream in = conn.getInputStream();
        byte[] buf = new byte[65536];
        int r;
        while ((r = in.read(buf)) > 0) cos.write(buf, 0, r);
        cos.flush();
        cos.close();
        in.close();
        conn.disconnect();
        File out = enc(c, rec, n);
        if (out.exists()) out.delete();
        tmp.renameTo(out);
        SharedPreferences p = c.getSharedPreferences("lib", Context.MODE_PRIVATE);
        p.edit().putLong("l:" + key(rec, n), out.length())
                .putString("h:" + key(rec, n), hex(md.digest())).apply();
    }
}
