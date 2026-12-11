package com.moro.mtweaks.j6k;

import android.app.Activity;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.moro.mtweaks.BuildConfig;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;

/** "Updates" section: reads update.json from the latest GitHub release, downloads the APK,
 *  checks its sha256 and installs it with root (pm install -r). */
final class Updater {
    static final String UPDATE_URL =
            "https://github.com/Anonymus-coder1/J6K-Tweaks/releases/latest/download/update.json";

    private final Activity act;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Button btn;
    private TextView tv;
    private JSONObject found;

    private Updater(Activity a) {
        act = a;
    }

    static void addTo(Activity a, LinearLayout root, TextView header) {
        Updater u = new Updater(a);
        root.addView(header);
        u.tv = new TextView(a);
        u.tv.setTextColor(Color.WHITE);
        u.tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        u.tv.setText("Installed: " + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")");
        root.addView(u.tv);
        u.btn = new Button(a);
        u.btn.setText("Check for updates");
        u.btn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (u.found == null) u.check(); else u.install();
            }
        });
        root.addView(u.btn);
    }

    private void say(final String s) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                tv.setText(s);
            }
        });
    }

    private void check() {
        btn.setEnabled(false);
        say("Checking...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    JSONObject j = new JSONObject(httpText(UPDATE_URL));
                    if (j.getInt("versionCode") > BuildConfig.VERSION_CODE) {
                        found = j;
                        say("Update available: " + j.getString("versionName")
                                + "\n" + j.optString("notes", ""));
                        setBtn("Download and install", true);
                    } else {
                        say("You are up to date (" + BuildConfig.VERSION_NAME + ").");
                        setBtn("Check for updates", true);
                    }
                } catch (Exception e) {
                    say("Could not check: " + e.getMessage());
                    setBtn("Check for updates", true);
                }
            }
        }).start();
    }

    private void setBtn(final String s, final boolean on) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                btn.setText(s);
                btn.setEnabled(on);
            }
        });
    }

    private void install() {
        setBtn("Downloading...", false);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    File f = new File(act.getCacheDir(), "update.apk");
                    String want = found.getString("sha256").toLowerCase();
                    String got = download(found.getString("url"), f);
                    if (!want.equals(got)) {
                        f.delete();
                        say("Download is corrupted (sha256 mismatch). Not installing.");
                        found = null;
                        setBtn("Check for updates", true);
                        return;
                    }
                    say("Installing... the app will close when done.");
                    String out = su("cp " + f.getAbsolutePath() + " /data/local/tmp/j6k-update.apk; "
                            + "chmod 644 /data/local/tmp/j6k-update.apk; "
                            + "pm install -r /data/local/tmp/j6k-update.apk 2>&1; "
                            + "rm -f /data/local/tmp/j6k-update.apk");
                    f.delete();
                    say("Result: " + out.trim());
                    found = null;
                    setBtn("Check for updates", true);
                } catch (Exception e) {
                    say("Update failed: " + e.getMessage());
                    found = null;
                    setBtn("Check for updates", true);
                }
            }
        }).start();
    }

    private static HttpURLConnection open(String u) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setInstanceFollowRedirects(true);
        if (c.getResponseCode() != 200) throw new Exception("HTTP " + c.getResponseCode());
        return c;
    }

    private static String httpText(String u) throws Exception {
        HttpURLConnection c = open(u);
        BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream()));
        StringBuilder sb = new StringBuilder();
        String l;
        while ((l = r.readLine()) != null) sb.append(l);
        r.close();
        return sb.toString();
    }

    private static String download(String u, File out) throws Exception {
        HttpURLConnection c = open(u);
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        InputStream in = c.getInputStream();
        OutputStream os = new FileOutputStream(out);
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) {
            md.update(buf, 0, n);
            os.write(buf, 0, n);
        }
        os.close();
        in.close();
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static String su(String cmd) {
        try {
            Process p = new ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start();
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            StringBuilder sb = new StringBuilder();
            String l;
            while ((l = r.readLine()) != null) sb.append(l).append('\n');
            p.waitFor();
            return sb.toString();
        } catch (Exception e) {
            return "su failed: " + e.getMessage();
        }
    }
}
