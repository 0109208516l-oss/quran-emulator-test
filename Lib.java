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

    /** How many encrypted containers are on disk, both reciters. */
    public static int encCount(Context c) {
        int k = 0;
        for (int rec = 0; rec < REC_ID.length; rec++)
            for (int n = 1; n <= Surahs.COUNT; n++)
                if (enc(c, rec, n).length() > MIN_BYTES) k++;
        return k;
    }

    /** How many plain downloads are on disk, both reciters. */
    public static int rawCount(Context c) {
        int k = 0;
        for (int rec = 0; rec < REC_ID.length; rec++)
            for (int n = 1; n <= Surahs.COUNT; n++)
                if (raw(c, rec, n).length() > MIN_BYTES) k++;
        return k;
    }

    public static boolean aesPresent(Context c) {
        String k = c.getSharedPreferences("quran", Context.MODE_PRIVATE).getString("aes", null);
        return k != null && k.length() > 20;
    }

    public static SecretKeySpec key(Context c) {
        SharedPreferences p = c.getSharedPreferences("quran", Context.MODE_PRIVATE);
        String k = p.getString("aes", null);
        if (k == null) {
            // Never mint a new key while encrypted files exist: it would make every one of them
            // unplayable. Report instead, and let the repair say so.
            if (encCount(c) > 0) return null;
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

    // ---------------- two-phase library: download plain first, encrypt in one pass at the end ----------------

    public static File raw(Context c, int rec, int n) {
        return new File(dir(c, rec), Surahs.three(n) + ".raw");
    }

    static String dkey(int rec, int n) {
        return "rd:" + key(rec, n);
    }

    /** Complete on disk, whether it is still plain or already encrypted. */
    public static boolean downloaded(Context c, int rec, int n) {
        if (stored(c, rec, n)) return true;
        File r = raw(c, rec, n);
        if (r.length() <= MIN_BYTES) return false;
        return c.getSharedPreferences("dl", Context.MODE_PRIVATE).getBoolean(dkey(rec, n), false);
    }

    /** The plain file is complete and the encryption pass has not touched it yet. */
    public static boolean awaitingEncryption(Context c, int rec, int n) {
        return !stored(c, rec, n) && downloaded(c, rec, n);
    }

    public static int countDownloaded(Context c, int rec) {
        int k = 0;
        for (int n = 1; n <= Surahs.COUNT; n++) if (downloaded(c, rec, n)) k++;
        return k;
    }

    /** Downloads one surah to NNN.raw and resumes from whatever is already on disk. */
    public static void download(Context c, int rec, int n) throws Exception {
        File out = raw(c, rec, n);
        long have = out.exists() ? out.length() : 0L;
        URL u = new URL(base(rec) + Surahs.three(n) + ".mp3");
        HttpURLConnection conn = (HttpURLConnection) u.openConnection();
        conn.setConnectTimeout(20000);
        conn.setReadTimeout(60000);
        conn.setRequestProperty("User-Agent", "quran-app/8.0");
        if (have > 0) conn.setRequestProperty("Range", "bytes=" + have + "-");
        int code = conn.getResponseCode();
        if (code == 416) { out.delete(); throw new IOException("range 416"); }
        if (code != 200 && code != 206) throw new IOException("http " + code);
        if (code == 200) have = 0L;                    // server ignored the range, so start over
        long remaining = conn.getContentLengthLong();
        FileOutputStream fos = new FileOutputStream(out, have > 0);
        InputStream in = conn.getInputStream();
        byte[] buf = new byte[65536];
        int r;
        long got = have;
        while ((r = in.read(buf)) > 0) { fos.write(buf, 0, r); got += r; }
        fos.flush(); fos.close(); in.close(); conn.disconnect();
        boolean complete = remaining < 0 || got == have + remaining;
        if (out.length() <= MIN_BYTES) { out.delete(); throw new IOException("short download"); }
        if (complete) {
            c.getSharedPreferences("dl", Context.MODE_PRIVATE).edit().putBoolean(dkey(rec, n), true).apply();
        }
    }

    /** One encryption pass for one surah: NNN.raw becomes a QRN1 container and the plain file goes. */
    public static boolean encrypt(Context c, int rec, int n) {
        File src = raw(c, rec, n);
        if (!src.exists() || src.length() <= MIN_BYTES) return false;
        try {
            byte[] iv = new byte[16];
            new SecureRandom().nextBytes(iv);
            Cipher ci = Cipher.getInstance("AES/CBC/PKCS5Padding");
            ci.init(Cipher.ENCRYPT_MODE, key(c), new IvParameterSpec(iv));
            File tmp = part(c, rec, n);
            FileOutputStream fos = new FileOutputStream(tmp);
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            java.security.DigestOutputStream dos = new java.security.DigestOutputStream(fos, md);
            dos.write("QRN1".getBytes("US-ASCII"));
            dos.write(iv);
            CipherOutputStream cos = new CipherOutputStream(dos, ci);
            FileInputStream in = new FileInputStream(src);
            byte[] buf = new byte[65536];
            int r;
            while ((r = in.read(buf)) > 0) cos.write(buf, 0, r);
            cos.flush(); cos.close(); in.close();
            File out = enc(c, rec, n);
            if (out.exists()) out.delete();
            if (!tmp.renameTo(out)) return false;
            SharedPreferences p = c.getSharedPreferences("lib", Context.MODE_PRIVATE);
            p.edit().putLong("l:" + key(rec, n), out.length())
                    .putString("h:" + key(rec, n), hex(md.digest())).apply();
            src.delete();
            c.getSharedPreferences("dl", Context.MODE_PRIVATE).edit().remove(dkey(rec, n)).apply();
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
