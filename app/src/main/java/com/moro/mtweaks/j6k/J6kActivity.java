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
import java.io.FileReader;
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
 */
public class J6kActivity extends Activity {

    private static final String CPU = "/sys/devices/system/cpu/";
    private static final String HOTPLUG = CPU + "cpuhotplug/";
    private static final String BAT_TEMP = "/sys/class/power_supply/battery/temp";

    // Thermal guard: SoC in milli-degrees C, battery in tenths of a degree C
    private static final int GUARD_SOC_HIGH = 65000;
    private static final int GUARD_SOC_LOW = 55000;
    private static final int GUARD_BAT_HIGH = 400;
    private static final int GUARD_BAT_LOW = 380;
    private static final int GUARD_CAP_KHZ = 902000;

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
    private TextView tvStatus;
    private final CheckBox[] coreBoxes = new CheckBox[8];
    private Spinner spMax;
    private Spinner spGov;
    private Spinner spMin;
    private Switch swHotplug;
    private Switch swGuard;

    private final List<Integer> freqs = new ArrayList<>();
    private final int[] minOnlineValues = {0, 4, 6, 8};
    private boolean syncing = false;
    private boolean guardActive = false;
    private int userMaxKhz = 0;
    private int tick = 0;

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
        buildUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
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

        // Cores
        root.addView(section("Cores"));
        root.addView(text("CPU0 cannot be turned off. The Samsung hotplug may bring cores back.", 12, MUTED));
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
                            runRoot("echo " + (on ? 1 : 0) + " > " + CPU + "cpu" + idx + "/online",
                                    "CPU" + idx + (on ? " online" : " offline"));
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
                userMaxKhz = khz;
                setMaxFreq(khz, "Max frequency " + (khz / 1000) + " MHz");
            }
        });
        root.addView(spMax);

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
            }
        });
        root.addView(spMin);

        // Profiles
        root.addView(section("Profiles"));
        LinearLayout prof = new LinearLayout(this);
        prof.setOrientation(LinearLayout.HORIZONTAL);
        prof.addView(profileButton("Eco", 676000, 0), weight());
        prof.addView(profileButton("Normal", freqs.get(freqs.size() - 1), 0), weight());
        prof.addView(profileButton("Mining", 902000, 8), weight());
        root.addView(prof);
        root.addView(text("Eco: 676 MHz. Normal: full speed. Mining: 8 cores at 902 MHz.", 12, MUTED));

        // Thermal guard
        root.addView(section("Thermal guard"));
        swGuard = new Switch(this);
        swGuard.setText("Cap at 902 MHz above 65 °C (SoC) or 40 °C (battery)");
        swGuard.setTextColor(FG);
        swGuard.setChecked(prefs.getBoolean("guard", true));
        swGuard.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton v, boolean on) {
                prefs.edit().putBoolean("guard", on).apply();
                if (!on && guardActive) {
                    guardActive = false;
                    setMaxFreq(userMaxKhz, "Guard off, max frequency restored");
                }
            }
        });
        root.addView(swGuard);
        root.addView(text("The guard only works while this screen is open.", 12, MUTED));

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
        String cmd = "echo 1 > " + HOTPLUG + "enabled; "
                + "echo " + minOnline + " > " + HOTPLUG + "min_online_cpu; "
                + maxCmd(maxKhz);
        runRoot(cmd, "Profile " + name);
        syncing = true;
        spMax.setSelection(indexOfFreq(maxKhz), false);
        spMin.setSelection(indexOfMinOnline(minOnline), false);
        swHotplug.setChecked(true);
        syncing = false;
    }

    private String maxCmd(int khz) {
        return "for f in " + CPU + "cpu[0-9]*/cpufreq/scaling_max_freq; do echo " + khz + " > $f; done";
    }

    private void setMaxFreq(int khz, String label) {
        runRoot(maxCmd(khz), label);
    }

    private void runRoot(final String cmd, final String label) {
        exec.execute(new Runnable() {
            @Override
            public void run() {
                final String out = su(cmd);
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (out == null) {
                            tvStatus.setText("Root not available. Allow J6K Tweaks in the KernelSU manager.");
                        } else if (out.isEmpty()) {
                            tvStatus.setText(label + " - done");
                        } else {
                            tvStatus.setText(label + "\n" + out);
                        }
                    }
                });
            }
        });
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

        guardTick(soc, bat);
    }

    private void guardTick(int soc, int bat) {
        if (!swGuard.isChecked() || soc <= 0) return;
        boolean hot = soc >= GUARD_SOC_HIGH || (bat > 0 && bat >= GUARD_BAT_HIGH);
        boolean cool = soc <= GUARD_SOC_LOW && (bat <= 0 || bat <= GUARD_BAT_LOW);
        if (!guardActive && hot) {
            guardActive = true;
            tick = 0;
            setMaxFreq(GUARD_CAP_KHZ, "Thermal guard ON: capped at 902 MHz");
        } else if (guardActive && cool) {
            guardActive = false;
            setMaxFreq(userMaxKhz, "Thermal guard released");
        } else if (guardActive && ++tick % 5 == 0) {
            exec.execute(new Runnable() {
                @Override
                public void run() {
                    su(maxCmd(GUARD_CAP_KHZ));
                }
            });
        }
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
