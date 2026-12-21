package com.gathin.tvhome;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * This fork's "Set up this TV": build-and-install.sh's steps and a tested list of examples/ applied from the TV itself,
 * through its own adb (SelfAdb), so a launcher installed from an APK needs no computer. It shows the plan first and
 * changes nothing until Apply; the packages it switches off are recorded before, and Undo all switches them back on.
 */
public class SetupActivity extends Activity {
    private static final String TAG = "TvHome.Setup";
    private static final String PREFS = "setup";
    private static final String OFFERED = "offered";
    private static final String RECORD = "setup-record.txt";
    private static final int MAX_LISTS = 6;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private TextView title, body;
    private LinearLayout options, buttons;
    private ScrollView scroll;
    private boolean busy;

    // What the TV answered on Connect.
    private Set<String> enabled, disabled, claimants;
    private String homePkg = "";
    private int users;
    private List<Setup.Match> matches = new ArrayList<>();
    private Setup.Plan plan;

    /** Once, on a TV where this launcher is not Home yet: the first start after an APK install. */
    static boolean shouldOffer(Context ctx) {
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS, MODE_PRIVATE);
        if (prefs.getBoolean(OFFERED, false)) return false;
        prefs.edit().putBoolean(OFFERED, true).apply();
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        ResolveInfo def = ctx.getPackageManager().resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
        return def == null || def.activityInfo == null || !ctx.getPackageName().equals(def.activityInfo.packageName);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        int pad = dp(48);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, dp(32), pad, dp(28));
        root.setBackgroundColor(0xFF101418);
        title = text(26, Color.WHITE);
        title.setText(R.string.setup_title);
        root.addView(title);
        scroll = new ScrollView(this);
        scroll.setFocusable(true);
        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        body = text(17, 0xFFD5DCE2);
        body.setLineSpacing(0, 1.15f);
        inner.addView(body);
        options = new LinearLayout(this);
        options.setOrientation(LinearLayout.VERTICAL);
        inner.addView(options);
        scroll.addView(inner);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, 0, 1f);
        sp.topMargin = dp(16);
        root.addView(scroll, sp);
        buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, -2);
        bp.topMargin = dp(16);
        root.addView(buttons, bp);
        setContentView(root);
        showIntro();
    }

    @Override
    protected void onDestroy() {
        worker.shutdown();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (!busy) super.onBackPressed();
    }

    // ---- Screens

    private void showIntro() {
        String text = getString(R.string.setup_intro);
        if (!readRecord().isEmpty()) text += "\n\n" + getString(R.string.setup_undo_hint, SelfAdb.SHARED_RECORD);
        show(text);
        List<Object> b = new ArrayList<>(Arrays.asList(R.string.setup_connect, (Runnable) this::connect));
        if (!readRecord().isEmpty()) b.addAll(Arrays.asList(R.string.setup_undo, (Runnable) this::undo));
        b.addAll(Arrays.asList(R.string.setup_close, (Runnable) this::finish));
        setButtons(b.toArray());
    }

    private void connect() {
        show(getString(R.string.setup_connecting));
        setButtons();
        background(adb -> {
            enabled = Setup.packageNames(adb.packages(true));
            disabled = Setup.packageNames(adb.packages(false));
            homePkg = Setup.homePackage(adb.homeActivity());
            claimants = Setup.claimants(adb.homeClaimants());
            users = adb.users();
            Set<String> installed = new java.util.HashSet<>(enabled);
            installed.addAll(disabled);
            matches = Setup.rank(Setup.parseLists(asset("debloat-lists.tsv")), Build.MODEL, Build.DEVICE,
                    Build.MANUFACTURER, installed, MAX_LISTS);
            runOnUiThread(this::showLists);
        });
    }

    private void showLists() {
        String tv = Build.MANUFACTURER + " " + Build.MODEL;
        show(getString(matches.isEmpty() ? R.string.setup_no_match : R.string.setup_pick_list, tv));
        for (Setup.Match m : matches) {
            String label = getString(R.string.setup_list_row, m.list.tv, m.present, m.list.packages.size())
                    + "\n" + m.list.id;
            option(label, () -> buildPlan(m.list));
        }
        option(getString(R.string.setup_no_list), () -> buildPlan(null));
        setButtons(R.string.setup_close, (Runnable) this::finish);
        if (options.getChildCount() > 0) options.getChildAt(0).requestFocus();
    }

    private void buildPlan(Setup.TestedList list) {
        show(getString(R.string.setup_checking));
        setButtons();
        background(adb -> {
            List<String> listed = list == null ? Collections.emptyList() : list.packages;
            List<String> check = new ArrayList<>();
            for (String p : listed) if (enabled.contains(p) && !Setup.core(p)) check.add(p);
            String wifi = null;
            if (check.contains(Setup.SETUPWRAITH)) {
                String w = adb.wifiOwners();
                if (w.contains("WIFI-READ") && w.contains("cname=")) wifi = w;
            }
            Map<String, String> inputs = check.isEmpty() ? Collections.emptyMap() : Setup.inputs(adb.inputDrivers(check));
            Set<String> handlers = Setup.claimants(adb.handlers());
            plan = Setup.plan(getPackageName(), listed, enabled, disabled, homePkg, claimants, users,
                    Arrays.asList(getResources().getStringArray(R.array.free_memory_never_close)), wifi, inputs,
                    handlers);
            runOnUiThread(() -> showPlan(list));
        });
    }

    private void showPlan(Setup.TestedList list) {
        StringBuilder s = new StringBuilder();
        s.append(getString(R.string.setup_plan_intro)).append("\n\n");
        switch (plan.home) {
            case OURS: s.append(getString(R.string.setup_plan_home_ours)); break;
            case SWITCH: s.append(getString(R.string.setup_plan_home_switch, plan.stock)); break;
            case SWITCH_KEEP_STOCK: s.append(getString(R.string.setup_plan_home_keep, plan.stock)); break;
            default: s.append(getString(R.string.setup_plan_home_leave, plan.homePkg.isEmpty() ? "?" : plan.homePkg));
        }
        s.append("\n").append(getString(R.string.setup_plan_services));
        if (list != null) {
            s.append("\n\n").append(getString(R.string.setup_plan_list, list.id));
            s.append("\n").append(getString(R.string.setup_plan_counts, plan.alreadyOff, plan.missing));
            s.append("\n\n").append(getString(R.string.setup_plan_disable, plan.disable.size()));
            for (String p : plan.disable) s.append("\n  ").append(p);
            if (!plan.kept.isEmpty()) {
                s.append("\n\n").append(getString(R.string.setup_plan_kept, plan.kept.size()));
                for (Map.Entry<String, Setup.Why> e : plan.kept.entrySet()) {
                    s.append("\n  ").append(e.getKey()).append(" (").append(why(e.getValue())).append(')');
                }
            }
        }
        show(s.toString());
        setButtons(R.string.setup_apply, (Runnable) this::apply, R.string.setup_back, (Runnable) this::showLists,
                R.string.setup_close, (Runnable) this::finish);
    }

    private String why(Setup.Why w) {
        switch (w) {
            case CORE: return getString(R.string.setup_why_core);
            case SELF: return getString(R.string.setup_why_self);
            case KEEP: return getString(R.string.setup_why_keep);
            case HOME: return getString(R.string.setup_why_home);
            case WIFI: return getString(R.string.setup_why_wifi);
            case INPUT: return getString(R.string.setup_why_input);
            case HANDLER: return getString(R.string.setup_why_handler);
            default: return getString(R.string.setup_why_unchecked);
        }
    }

    // ---- Apply and undo

    private void apply() {
        Setup.Plan p = plan;
        show(getString(R.string.setup_applying));
        setButtons();
        background(adb -> {
            String self = getPackageName();
            boolean handOver = p.home == Setup.Home.SWITCH;
            List<String> record = Setup.record(readRecord(), handOver ? p.stock : null, p.disable);
            writeRecord(record);
            if (!adb.writeSharedRecord(record)) log(getString(R.string.setup_record_shared_failed));
            if (Build.VERSION.SDK_INT >= 33) adb.grant(self, "android.permission.POST_NOTIFICATIONS");
            adb.grant(self, "android.permission.ACCESS_FINE_LOCATION");
            String me = self + "/" + MainActivity.class.getName();
            if (handOver || p.home == Setup.Home.SWITCH_KEEP_STOCK) {
                // As build-and-install.sh: the stock launcher off first, then the preference, which Android
                // drops whenever the set of Home apps changes; then check where Home went, and roll back if not here.
                if (handOver) adb.disable(p.stock);
                boolean set = adb.setHome(me);
                String now = Setup.homePackage(adb.homeActivity());
                boolean ok = now.equals(self)
                        || (now.equals("android") && set && Setup.claimants(adb.homeClaimants()).contains(self));
                if (!ok) {
                    if (handOver) {
                        adb.enable(p.stock);
                        adb.setHome(adb.homeActivityOf(p.stock));
                    }
                    log(getString(R.string.setup_home_failed, now.isEmpty() ? "?" : now));
                    finishRun();
                    return;
                }
                log(getString(R.string.setup_home_done));
            }
            for (Class<?> svc : new Class<?>[]{InputKeyService.class, HomeKeyService.class}) {
                adb.enableAccessibility(self, self + "/" + svc.getName());
            }
            log(getString(R.string.setup_services_done));
            int off = 0, failed = 0;
            for (String pkg : p.disable) {
                if (adb.disable(pkg)) off++;
                else {
                    failed++;
                    log(getString(R.string.setup_disable_failed, pkg));
                }
            }
            log(getString(R.string.setup_done, off, failed));
            finishRun();
        });
    }

    private void undo() {
        List<String> record = readRecord();
        show(getString(R.string.setup_undoing));
        setButtons();
        background(adb -> {
            int on = 0;
            String stock = null;
            for (String line : record) {
                String[] w = line.split(" ");
                if (adb.enable(w[1])) on++;
                if (w[0].equals("stock")) stock = w[1];
            }
            if (stock != null) adb.setHome(adb.homeActivityOf(stock));
            writeRecord(Collections.emptyList());
            adb.writeSharedRecord(Collections.emptyList());
            log(getString(R.string.setup_undo_done, on));
            finishRun();
        });
    }

    private void finishRun() {
        runOnUiThread(() -> setButtons(R.string.setup_close, (Runnable) this::finish));
    }

    // ---- Background work over the TV's own adb

    private interface AdbWork {
        void run(SelfAdb adb) throws Exception;
    }

    private void background(AdbWork work) {
        busy = true;
        Context app = getApplicationContext();
        worker.execute(() -> {
            try {
                if (!FreeMemory.portOpen()) {
                    fail(getString(R.string.setup_port_closed));
                    return;
                }
                Runnable prompt = () -> runOnUiThread(() ->
                        Toast.makeText(app, R.string.setup_allow, Toast.LENGTH_LONG).show());
                try (SelfAdb adb = SelfAdb.connect(app, 60_000, prompt)) {
                    app.getSharedPreferences(FreeMemory.PREFS, MODE_PRIVATE).edit()
                            .putBoolean(FreeMemory.ALLOWED, true).apply();
                    work.run(adb);
                }
            } catch (SelfAdb.NotAllowed e) {
                fail(getString(R.string.setup_not_allowed));
            } catch (Exception e) {
                Log.w(TAG, "setup: " + e);
                fail(getString(R.string.setup_failed) + "\n" + e);
            } finally {
                busy = false;
            }
        });
    }

    private void fail(String message) {
        runOnUiThread(() -> {
            show(message);
            setButtons(R.string.setup_back, (Runnable) this::showIntro, R.string.setup_close, (Runnable) this::finish);
        });
    }

    private void log(String line) {
        runOnUiThread(() -> {
            body.append("\n" + line);
            scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
        });
    }

    // ---- Undo record, kept in the app's files and copied to SelfAdb.SHARED_RECORD

    private List<String> readRecord() {
        try {
            File f = new File(getFilesDir(), RECORD);
            return f.exists() ? Setup.recordLines(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8))
                    : Collections.emptyList();
        } catch (IOException e) {
            return Collections.emptyList();
        }
    }

    private void writeRecord(List<String> lines) throws IOException {
        Files.write(new File(getFilesDir(), RECORD).toPath(),
                (String.join("\n", lines) + "\n").getBytes(StandardCharsets.UTF_8));
    }

    private String asset(String name) throws IOException {
        try (InputStream in = getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return out.toString("UTF-8");
        }
    }

    // ---- Views

    private void show(String text) {
        options.removeAllViews();
        body.setText(text);
        scroll.scrollTo(0, 0);
    }

    private void option(String label, Runnable action) {
        TextView row = text(17, Color.WHITE);
        row.setText(label);
        row.setBackgroundResource(R.drawable.settings_choice_bg);
        row.setPadding(dp(18), dp(10), dp(18), dp(10));
        row.setFocusable(true);
        row.setClickable(true);
        row.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(10);
        options.addView(row, lp);
    }

    /** Pairs of a string resource and a Runnable. */
    private void setButtons(Object... pairs) {
        buttons.removeAllViews();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            Runnable action = (Runnable) pairs[i + 1];
            TextView b = text(18, Color.WHITE);
            b.setText((Integer) pairs[i]);
            b.setGravity(Gravity.CENTER);
            b.setBackgroundResource(R.drawable.settings_choice_bg);
            b.setPadding(dp(28), 0, dp(28), 0);
            b.setFocusable(true);
            b.setClickable(true);
            b.setOnClickListener(v -> action.run());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(52));
            lp.setMarginEnd(dp(14));
            buttons.addView(b, lp);
        }
        if (buttons.getChildCount() > 0) buttons.getChildAt(0).requestFocus();
        else scroll.requestFocus();
    }

    private TextView text(float sp, int color) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        return t;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
