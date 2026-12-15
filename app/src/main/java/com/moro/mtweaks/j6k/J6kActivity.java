package com.moro.mtweaks.j6k;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * J6K Tweaks: one simple screen to watch and tune the CPU of a Galaxy J6 (Exynos 7870)
 * running the Anonymus-coder1 kernel. Reads sysfs directly, writes through su.
 *
 * The thermal watchdog is a shell script (assets/j6k/watchdog.sh) that keeps running in the
 * background without this screen. A launcher in /data/adb/service.d restarts it at boot.
 */
public class J6kActivity extends Activity {

    private static final String CPU = "/sys/devices/system/cpu/";
    private static final String HOTPLUG = CPU + "cpuhotplug/";
    private static final String BAT_TEMP = "/sys/class/power_supply/battery/temp";
    private static final String D = "/data/adb/j6k/";

    private static final int BG = Color.parseColor("#121212");
    private static final int FG = Color.WHITE;
    private static final int ACCENT = Color.parseColor("#4FC3F7");
    private static final int MUTED = Color.parseColor("#B0B0B0");

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService exec = Executors.newSingleThreadExecutor();

    private SharedPreferences prefs;
    private TextView tvTemp;
    private TextView tvCores;
    private TextView tvFreq;
    private TextView tvWd;
    private TextView tvStatus;
    private final CheckBox[] coreBoxes = new CheckBox[8];
    private Spinner spMax;
    private Spinner spMinFreq;
    private Spinner spGov;
    private Spinner spMin;
    private Switch swHotplug;
    private Switch swWd;
    private Switch swBoot;

    private final List<Integer> freqs = new ArrayList<>();
    private final int[] minOnlineValues = {0, 4, 6, 8};
    private boolean syncing = false;
    private int userMaxKhz = 0;
    private int userMinKhz = 0;
    private int tick = 0;
    private long lastStart = 0;

    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            update();
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("j6k", MODE_PRIVATE);
        loadFreqs();
        userMaxKhz = readInt(CPU + "cpu0/cpufreq/scaling_max_freq", freqs.get(freqs.size() - 1));
        userMinKhz = readInt(CPU + "cpu0/cpufreq/scaling_min_freq", freqs.get(0));
        buildUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        tick = 0;
        handler.post(refresh);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(refresh);
    }

    // ------------------------------------------------------------------ UI

    private void buildUi() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = dp(16);
        root.setPadding(p, p, p, p);
        sv.addView(root);

        TextView title = text("J6K Tweaks", 26, FG);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);
        root.addView(text("Galaxy J6 (Exynos 7870) - needs root", 13, MUTED));

        // Monitor
        root.addView(section("Monitor"));
        tvTemp = text("", 17, FG);
        tvCores = text("", 17, FG);
        tvFreq = text("", 17, FG);
        root.addView(tvTemp);
        root.addView(tvCores);
        root.addView(tvFreq);

        // Background watchdog
        root.addView(section("Thermal watchdog"));
        swWd = new Switch(this);
        swWd.setText("Run in background");
        swWd.setTextColor(FG);
        swWd.setChecked(prefs.getBoolean("wd", true));
        swWd.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton v, boolean on) {
                prefs.edit().putBoolean("wd", on).apply();
                if (on) {
                    lastStart = System.currentTimeMillis();
                    startWatchdog(true);
                } else {
                    stopWatchdog();
                }
            }
        });
        root.addView(swWd);
        tvWd = text("Watchdog: checking...", 14, FG);
        root.addView(tvWd);
        root.addView(text("Lowers the max frequency to 1248 / 902 / 676 MHz at 60 / 65 / 70 °C (SoC) "
                + "or 38 / 40 / 42 °C (battery). It keeps working when this screen is closed.", 12, MUTED));

        swBoot = new Switch(this);
        swBoot.setText("Start at boot and re-apply my settings");
        swBoot.setTextColor(FG);
        swBoot.setChecked(prefs.getBoolean("boot", false));
        swBoot.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton v, boolean on) {
                prefs.edit().putBoolean("boot", on).apply();
                if (on) {
                    exec.execute(new Runnable() {
                        @Override
                        public void run() {
                            ensureInstalled();
                        }
                    });
                    settingsChanged();
                    status("Boot support on (KernelSU service.d)");
                } else {
                    runRoot("rm -f " + D + "boot_apply.sh", "Boot settings removed");
                }
            }
        });
        root.addView(swBoot);

        // Cores
        root.addView(section("Cores"));
        root.addView(text("CPU0 cannot be turned off. Turning a core off also resets the minimum cores to auto.", 12, MUTED));
        for (int row = 0; row < 2; row++) {
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.HORIZONTAL);
            for (int col = 0; col < 4; col++) {
                final int idx = row * 4 + col;
                CheckBox cb = new CheckBox(this);
                cb.setText("CPU" + idx);
                cb.setTextColor(FG);
                coreBoxes[idx] = cb;
                if (idx == 0) {
                    cb.setChecked(true);
                    cb.setEnabled(false);
                } else {
                    cb.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                        @Override
                        public void onCheckedChanged(CompoundButton v, boolean on) {
                            if (syncing) return;
                            if (on) {
                                runRoot("chmod 644 " + CPU + "cpu" + idx + "/online; echo 1 > " + CPU + "cpu" + idx + "/online", "CPU" + idx + " online");
                            } else {
                                runRoot("echo 0 > " + HOTPLUG + "min_online_cpu; chmod 644 " + CPU + "cpu" + idx + "/online; echo 0 > " + CPU + "cpu" + idx + "/online",
                                        "CPU" + idx + " offline (minimum cores back to auto)");
                                syncing = true;
                                spMin.setSelection(0, false);
                                syncing = false;
                                settingsChanged();
                            }
                        }
                    });
                }
                line.addView(cb, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            }
            root.addView(line);
        }

        // Max frequency
        root.addView(section("Max frequency"));
        spMax = new Spinner(this);
        List<String> labels = new ArrayList<>();
        for (int f : freqs) labels.add((f / 1000) + " MHz");
        setAdapter(spMax, labels);
        spMax.setSelection(indexOfFreq(userMaxKhz), false);
        spMax.setOnItemSelectedListener(new SimpleSelect() {
            @Override
            void selected(int pos) {
                if (syncing) return;
                int khz = freqs.get(pos);
                if (khz < userMinKhz) {
                    userMinKhz = khz;
                    syncing = true;
                    spMinFreq.setSelection(indexOfFreq(userMinKhz), false);
                    syncing = false;
                }
                userMaxKhz = khz;
                runRoot(minCmd(userMinKhz) + "; " + maxCmd(khz), "Max frequency " + (khz / 1000) + " MHz");
                settingsChanged();
            }
        });
        root.addView(spMax);

        // Min frequency
        root.addView(section("Min frequency"));
        spMinFreq = new Spinner(this);
        setAdapter(spMinFreq, labels);
        spMinFreq.setSelection(indexOfFreq(userMinKhz), false);
        spMinFreq.setOnItemSelectedListener(new SimpleSelect() {
            @Override
            void selected(int pos) {
                if (syncing) return;
                int khz = freqs.get(pos);
                if (khz > userMaxKhz) {
                    userMaxKhz = khz;
                    syncing = true;
                    spMax.setSelection(indexOfFreq(userMaxKhz), false);
                    syncing = false;
                }
                userMinKhz = khz;
                runRoot(minCmd(khz) + "; " + maxCmd(userMaxKhz),
                        "Min frequency " + (khz / 1000) + " MHz");
                settingsChanged();
            }
        });
        root.addView(spMinFreq);
        root.addView(text("Keeps the CPU from dropping below this speed. Can make the phone feel snappier "
                + "but also hotter and heavier on the battery.", 12, MUTED));

        // Governor
        root.addView(section("Governor"));
        spGov = new Spinner(this);
        final List<String> govs = new ArrayList<>();
        String avail = read(CPU + "cpu0/cpufreq/scaling_available_governors");
        if (!avail.isEmpty()) {
            for (String g : avail.trim().split("\\s+")) govs.add(g);
        }
        if (govs.isEmpty()) govs.add("interactive");
        setAdapter(spGov, govs);
        int gi = govs.indexOf(read(CPU + "cpu0/cpufreq/scaling_governor").trim());
        spGov.setSelection(Math.max(gi, 0), false);
        spGov.setOnItemSelectedListener(new SimpleSelect() {
            @Override
            void selected(int pos) {
                if (syncing) return;
                String g = govs.get(pos);
                runRoot("for f in " + CPU + "cpu[0-9]*/cpufreq/scaling_governor; do echo " + g + " > $f; done",
                        "Governor " + g);
                settingsChanged();
            }
        });
        root.addView(spGov);

        // Samsung hotplug
        root.addView(section("Samsung hotplug"));
        swHotplug = new Switch(this);
        swHotplug.setText("Automatic hotplug (4 to 8 cores)");
        swHotplug.setTextColor(FG);
        swHotplug.setChecked("1".equals(read(HOTPLUG + "enabled").trim()));
        swHotplug.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton v, boolean on) {
                if (syncing) return;
                runRoot("echo " + (on ? 1 : 0) + " > " + HOTPLUG + "enabled", "Hotplug " + (on ? "on" : "off"));
                settingsChanged();
            }
        });
        root.addView(swHotplug);
        root.addView(text("Minimum cores online (experimental, 0 = automatic)", 13, MUTED));
        spMin = new Spinner(this);
        List<String> minLabels = new ArrayList<>();
        minLabels.add("auto (0)");
        minLabels.add("4");
        minLabels.add("6");
        minLabels.add("8");
        setAdapter(spMin, minLabels);
        spMin.setSelection(indexOfMinOnline(readInt(HOTPLUG + "min_online_cpu", 0)), false);
        spMin.setOnItemSelectedListener(new SimpleSelect() {
            @Override
            void selected(int pos) {
                if (syncing) return;
                int n = minOnlineValues[pos];
                runRoot("echo " + n + " > " + HOTPLUG + "min_online_cpu", "Minimum online cores: " + n);
                settingsChanged();
            }
        });
        root.addView(spMin);

        Button reset = new Button(this);
        reset.setText("Reset hotplug to auto");
        reset.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runRoot("echo 1 > " + HOTPLUG + "enabled; echo 0 > " + HOTPLUG + "min_online_cpu",
                        "Hotplug reset to auto");
                syncing = true;
                swHotplug.setChecked(true);
                spMin.setSelection(0, false);
                syncing = false;
                settingsChanged();
            }
        });
        root.addView(reset);

        // Profiles
        root.addView(section("Profiles"));
        LinearLayout prof = new LinearLayout(this);
        prof.setOrientation(LinearLayout.HORIZONTAL);
        prof.addView(profileButton("Eco", 676000, 0), weight());
        prof.addView(profileButton("Normal", freqs.get(freqs.size() - 1), 0), weight());
        prof.addView(profileButton("Mining", 902000, 8), weight());
        root.addView(prof);
        root.addView(text("Eco: 676 MHz. Normal: full speed. Mining: 8 cores forced at 902 MHz "
                + "(use Reset hotplug to auto or Eco/Normal to go back).", 12, MUTED));

        // Updates
        Updater.addTo(this, root, section("Updates"));

        // Status
        root.addView(section("Last action"));
        tvStatus = text("-", 14, FG);
        root.addView(tvStatus);

        setContentView(sv);
    }

    private Button profileButton(final String name, final int maxKhz, final int minOnline) {
        Button b = new Button(this);
        b.setText(name);
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                applyProfile(name, maxKhz, minOnline);
            }
        });
        return b;
    }

    private LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
    }

    private TextView section(String s) {
        TextView t = text(s.toUpperCase(Locale.US), 13, ACCENT);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(20), 0, dp(4));
        return t;
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        return t;
    }

    private void setAdapter(Spinner sp, List<String> items) {
        ArrayAdapter<String> a = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, items);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sp.setAdapter(a);
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private abstract static class SimpleSelect implements AdapterView.OnItemSelectedListener {
        abstract void selected(int pos);

        @Override
        public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
            selected(position);
        }

        @Override
        public void onNothingSelected(AdapterView<?> parent) {
        }
    }

    // ------------------------------------------------------------- actions

    private void applyProfile(String name, int maxKhz, int minOnline) {
        userMaxKhz = maxKhz;
        userMinKhz = freqs.get(0);
        String cmd = "echo 1 > " + HOTPLUG + "enabled; "
                + "echo " + minOnline + " > " + HOTPLUG + "min_online_cpu; "
                + minCmd(userMinKhz) + "; "
                + maxCmd(maxKhz);
        runRoot(cmd, "Profile " + name);
        syncing = true;
        spMax.setSelection(indexOfFreq(maxKhz), false);
        spMinFreq.setSelection(indexOfFreq(userMinKhz), false);
        spMin.setSelection(indexOfMinOnline(minOnline), false);
        swHotplug.setChecked(true);
        syncing = false;
        settingsChanged();
    }

    /** Sets the max frequency on every cpufreq policy and tells the watchdog what the user wants. */
    private String maxCmd(int khz) {
        return "mkdir -p " + D + "; echo " + khz + " > " + D + "user_max; "
                + "for f in " + CPU + "cpu[0-9]*/cpufreq/scaling_max_freq; do echo " + khz + " > $f; done";
    }

    /** Sets the min frequency on every cpufreq policy (the watchdog never touches this one). */
    private String minCmd(int khz) {
        return "for f in " + CPU + "cpu[0-9]*/cpufreq/scaling_min_freq; do echo " + khz + " > $f; done";
    }

    private void status(final String s) {
        handler.post(new Runnable() {
            @Override
            public void run() {
                tvStatus.setText(s);
            }
        });
    }

    private void runRoot(final String cmd, final String label) {
        exec.execute(new Runnable() {
            @Override
            public void run() {
                String out = su(cmd);
                if (out == null) {
                    status("Root not available. Allow J6K Tweaks in the KernelSU manager.");
                } else if (out.isEmpty()) {
                    status(label + " - done");
                } else {
                    status(label + "\n" + out);
                }
            }
        });
    }

    // ----------------------------------------------------- watchdog and boot

    private boolean copyAsset(String asset, String outName) {
        try (InputStream in = getAssets().open(asset);
             FileOutputStream out = openFileOutput(outName, MODE_PRIVATE)) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Copies the watchdog and the service.d launcher to /data/adb (run on the exec thread). */
    private boolean ensureInstalled() {
        if (!copyAsset("j6k/watchdog.sh", "watchdog.sh") || !copyAsset("j6k/service.sh", "service.sh")) {
            status("Could not read the watchdog files from the app");
            return false;
        }
        String f = getFilesDir().getAbsolutePath();
        String out = su("mkdir -p " + D + " /data/adb/service.d; "
                + "cp " + f + "/watchdog.sh " + D + "watchdog.sh; "
                + "cp " + f + "/service.sh /data/adb/service.d/j6k.sh; "
                + "chmod 755 " + D + "watchdog.sh /data/adb/service.d/j6k.sh");
        if (out == null) {
            status("Root not available. Allow J6K Tweaks in the KernelSU manager.");
            return false;
        }
        return true;
    }

    private void startWatchdog(final boolean verbose) {
        exec.execute(new Runnable() {
            @Override
            public void run() {
                if (!ensureInstalled()) return;
                String out = su("touch " + D + "watchdog_on; "
                        + "setsid sh " + D + "watchdog.sh </dev/null >/dev/null 2>&1 &");
                if (verbose) {
                    status(out == null ? "Root not available" : "Watchdog started");
                }
            }
        });
    }

    private void stopWatchdog() {
        runRoot("rm -f " + D + "watchdog_on; kill $(cat " + D + "wd.pid) 2>/dev/null; "
                + "rm -f " + D + "wd.pid " + D + "status; " + maxCmd(userMaxKhz),
                "Watchdog stopped, max frequency restored");
    }

    private void pollWatchdog() {
        exec.execute(new Runnable() {
            @Override
            public void run() {
                final String out = su("cat " + D + "status 2>/dev/null");
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        showWatchdog(out);
                    }
                });
            }
        });
    }

    private void showWatchdog(String out) {
        if (out == null) {
            tvWd.setText("Watchdog: no root access");
            return;
        }
        boolean running = false;
        String[] p = out.trim().split("\\s+");
        if (p.length >= 5) {
            try {
                long ts = Long.parseLong(p[0]);
                int lvl = Integer.parseInt(p[1]);
                int cap = Integer.parseInt(p[4]);
                running = System.currentTimeMillis() / 1000 - ts <= 8;
                if (running) {
                    tvWd.setText("Watchdog running - " + (lvl > 0
                            ? "level " + lvl + ", THROTTLING at " + (cap / 1000) + " MHz"
                            : "no limit needed"));
                }
            } catch (NumberFormatException ignored) {
            }
        }
        if (!running) {
            tvWd.setText("Watchdog stopped");
            long now = System.currentTimeMillis();
            if (swWd.isChecked() && now - lastStart > 15000) {
                lastStart = now;
                startWatchdog(false);
            }
        }
    }

    /** Rewrites the boot script with the settings shown on screen (only if boot support is on). */
    private void settingsChanged() {
        if (!prefs.getBoolean("boot", false)) return;
        final String script = bootScript();
        exec.execute(new Runnable() {
            @Override
            public void run() {
                try (FileOutputStream o = openFileOutput("boot_apply.sh", MODE_PRIVATE)) {
                    o.write(script.getBytes("UTF-8"));
                } catch (Exception e) {
                    return;
                }
                su("mkdir -p " + D + "; cp " + getFilesDir().getAbsolutePath() + "/boot_apply.sh "
                        + D + "boot_apply.sh; chmod 755 " + D + "boot_apply.sh");
            }
        });
    }

    private String bootScript() {
        String gov = String.valueOf(spGov.getSelectedItem());
        return "#!/system/bin/sh\n"
                + "# generated by J6K Tweaks\n"
                + "echo " + (swHotplug.isChecked() ? 1 : 0) + " > " + HOTPLUG + "enabled\n"
                + "echo " + minOnlineValues[spMin.getSelectedItemPosition()] + " > " + HOTPLUG + "min_online_cpu\n"
                + "for f in " + CPU + "cpu[0-9]*/cpufreq/scaling_governor; do echo " + gov + " > $f; done\n"
                + minCmd(userMinKhz) + "\n"
                + maxCmd(userMaxKhz) + "\n";
    }

    // -------------------------------------------------------------- refresh

    private void update() {
        int soc = maxSocTemp();
        int bat = readInt(BAT_TEMP, -1);
        String online = read(CPU + "online").trim();
        int f0 = readInt(CPU + "cpu0/cpufreq/scaling_cur_freq", -1);
        int f4 = readInt(CPU + "cpu4/cpufreq/scaling_cur_freq", -1);

        String socTxt = soc > 0 ? String.format(Locale.US, "%.0f °C", soc / 1000f) : "n/a";
        String batTxt = bat > 0 ? String.format(Locale.US, "%.1f °C", bat / 10f) : "n/a";
        tvTemp.setText("SoC " + socTxt + "    Battery " + batTxt);
        tvCores.setText("Cores online: " + (online.isEmpty() ? "?" : online));
        tvFreq.setText("CPU0-3: " + mhz(f0) + "    CPU4-7: " + mhz(f4));

        boolean[] on = parseOnline(online);
        syncing = true;
        for (int i = 1; i < 8; i++) coreBoxes[i].setChecked(on[i]);
        syncing = false;

        if (tick++ % 3 == 0) pollWatchdog();
    }

    private int maxSocTemp() {
        int max = -1;
        for (int i = 0; i < 3; i++) {
            max = Math.max(max, readInt("/sys/class/thermal/thermal_zone" + i + "/temp", -1));
        }
        return max;
    }

    private static String mhz(int khz) {
        return khz > 0 ? (khz / 1000) + " MHz" : "off";
    }

    private static boolean[] parseOnline(String s) {
        boolean[] r = new boolean[8];
        if (s == null || s.isEmpty()) return r;
        for (String part : s.split(",")) {
            try {
                if (part.contains("-")) {
                    String[] ab = part.split("-");
                    int a = Integer.parseInt(ab[0].trim());
                    int b = Integer.parseInt(ab[1].trim());
                    for (int i = a; i <= b && i < 8; i++) r[i] = true;
                } else {
                    int a = Integer.parseInt(part.trim());
                    if (a >= 0 && a < 8) r[a] = true;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return r;
    }

    // ---------------------------------------------------------- data helpers

    private void loadFreqs() {
        String s = read(CPU + "cpu0/cpufreq/stats/time_in_state");
        for (String line : s.split("\n")) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            try {
                freqs.add(Integer.parseInt(t.split("\\s+")[0]));
            } catch (NumberFormatException ignored) {
            }
        }
        if (freqs.isEmpty()) {
            int[] def = {343000, 449000, 546000, 676000, 757000, 839000, 902000, 1014000,
                    1144000, 1248000, 1352000, 1482000, 1586000};
            for (int f : def) freqs.add(f);
        }
        Collections.sort(freqs);
    }

    private int indexOfFreq(int khz) {
        int best = freqs.size() - 1;
        for (int i = 0; i < freqs.size(); i++) {
            if (freqs.get(i) >= khz) {
                best = i;
                break;
            }
        }
        return best;
    }

    private int indexOfMinOnline(int n) {
        for (int i = 0; i < minOnlineValues.length; i++) {
            if (minOnlineValues[i] == n) return i;
        }
        return 0;
    }

    private static String read(String path) {
        try (BufferedReader r = new BufferedReader(new FileReader(path))) {
            StringBuilder sb = new StringBuilder();
            String l;
            while ((l = r.readLine()) != null) sb.append(l).append('\n');
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static int readInt(String path, int def) {
        try {
            return Integer.parseInt(read(path).trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    /** Runs a command as root. Returns its output, or null if su is not available. */
    private static String su(String cmd) {
        try {
            Process p = new ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start();
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            StringBuilder sb = new StringBuilder();
            String l;
            while ((l = r.readLine()) != null) sb.append(l).append('\n');
            p.waitFor();
            return sb.toString().trim();
        } catch (Exception e) {
            return null;
        }
    }
}
