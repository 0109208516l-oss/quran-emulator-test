package com.instinct.quran2;

import android.content.Context;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Our own repair server. It holds the repair rules, so a bug in the stored state can be fixed
 * once on the server and every installed copy benefits without a new APK.
 *
 * No keys live in the app, and nothing about the user is stored there: the state goes up, comes
 * back corrected, and that is the whole exchange. Any failure returns null and the caller falls
 * back to the local repair.
 */
public final class RepairServer {

    public static final String ENDPOINT = "https://iuovmaaoifrxepcoeylk.supabase.co/functions/v1/api/repair";

    private RepairServer() {}

    public static JSONObject call(Context c, JSONObject state) {
        HttpURLConnection conn = null;
        try {
            JSONObject body = new JSONObject();
            body.put("app", "quran");
            int vc = 0;
            try {
                vc = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionCode;
            } catch (Exception ignored) {
            }
            body.put("versionCode", vc);
            body.put("client", "android");
            body.put("state", state);

            URL u = new URL(ENDPOINT);
            conn = (HttpURLConnection) u.openConnection();
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(8000);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            OutputStream os = conn.getOutputStream();
            os.write(body.toString().getBytes("UTF-8"));
            os.flush();
            os.close();

            if (conn.getResponseCode() != 200) return null;
            InputStream in = conn.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int r;
            while ((r = in.read(buf)) > 0) bo.write(buf, 0, r);
            in.close();
            return new JSONObject(new String(bo.toByteArray(), "UTF-8"));
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) {
                try { conn.disconnect(); } catch (Exception ignored) { }
            }
        }
    }
}
