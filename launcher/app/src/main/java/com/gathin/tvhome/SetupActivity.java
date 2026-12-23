package com.gathin.tvhome;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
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
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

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
    /** config.json as it was before the first setup that changed it; CONFIG_NONE when there was none. */
    private static final String CONFIG_BACKUP = "config-before-setup.json", CONFIG_NONE = "config-before-setup.none";
    private static volatile boolean configChanged;
    private static final int MAX_LISTS = 6;
    private static final String LISTS_FILE = "debloat-lists.tsv";

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private TextView title, body;
    private LinearLayout options, buttons, topOptions;
    private ScrollView scroll;
    private boolean busy;

    // What the TV answered on Connect.
    private Set<String> enabled, disabled, claimants;
    private String homePkg = "";
    private int users;
    private List<Setup.Match> matches = new ArrayList<>();
    private Setup.Plan plan;
    // The chosen list and what the TV answered for it, so the plan can be redone without asking again.
    private Setup.TestedList list;
    private String wifi;
    private Map<String, String> inputs;
    private Set<String> handlers;
    // The model's config.json (assets/configs), the one on the TV now, and the two merged.
    private JSONObject modelConfig, currentConfig, mergedConfig;
    private final List<String> addedKeys = new ArrayList<>(), keptKeys = new ArrayList<>();
    private boolean useConfig = true;
    /** This fork: the list's opt-in lines ticked for this plan; none until the user ticks one. */
    private final Set<String> pickedOptional = new java.util.LinkedHashSet<>();

    /** True once after the setup wrote or put back config.json: Home recreates itself to read it. */
    static boolean takeConfigChanged() {
        if (!configChanged) return false;
        configChanged = false;
        return true;
    }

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
        // This fork: rows above the text, so a long plan does not hide them below the screen's edge.
        topOptions = new LinearLayout(this);
        topOptions.setOrientation(LinearLayout.VERTICAL);
        inner.addView(topOptions);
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
        title.setText(getString(R.string.setup_step, 1, getString(R.string.setup_title)));
        String text = getString(R.string.setup_intro) + "\n\n" + getString(R.string.setup_guide);
        if (hasUndo()) text += "\n\n" + getString(R.string.setup_undo_hint, SelfAdb.SHARED_RECORD);
        show(text);
        List<Object> b = new ArrayList<>(Arrays.asList(R.string.setup_connect, (Runnable) this::connect,
                R.string.setup_open_settings, (Runnable) this::openDeveloperSettings));
        if (hasUndo()) b.addAll(Arrays.asList(R.string.setup_undo, (Runnable) this::undo));
        b.addAll(Arrays.asList(R.string.setup_close, (Runnable) this::finish));
        setButtons(b.toArray());
    }

    private boolean hasUndo() {
        return !readRecord().isEmpty() || new File(getFilesDir(), CONFIG_BACKUP).exists()
                || new File(getFilesDir(), CONFIG_NONE).exists();
    }

    /** Developer options when the TV has them on already, else the page with the build number, else Settings. */
    private void openDeveloperSettings() {
        for (String action : new String[]{Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS,
                Settings.ACTION_DEVICE_INFO_SETTINGS, Settings.ACTION_SETTINGS}) {
            try {
                startActivity(new Intent(action));
                return;
            } catch (ActivityNotFoundException | SecurityException ignored) {
            }
        }
        Toast.makeText(this, R.string.setup_no_settings, Toast.LENGTH_LONG).show();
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
            matches = Setup.rank(Setup.parseLists(lists()), Build.MODEL, Build.DEVICE,
                    Build.MANUFACTURER, installed, MAX_LISTS);
            runOnUiThread(this::showLists);
        });
    }

    private void showLists() {
        showLists(false);
    }

    /**
     * The lists tested on this model, when there are any; the other models' lists that share apps with this TV
     * only on request (others), or when this model has none, and then with a warning.
     */
    private void showLists(boolean others) {
        title.setText(getString(R.string.setup_step, 2, getString(R.string.setup_title)));
        String tv = Build.MANUFACTURER + " " + Build.MODEL;
        List<Setup.Match> model = Setup.modelMatches(matches, true), similar = Setup.modelMatches(matches, false);
        boolean showSimilar = others || model.isEmpty();
        int intro = matches.isEmpty() ? R.string.setup_no_lists
                : model.isEmpty() ? R.string.setup_no_match
                : others ? R.string.setup_pick_other : R.string.setup_pick_list;
        show(getString(intro, tv));
        for (Setup.Match m : showSimilar ? similar : model) {
            int on = 0;
            for (String p : m.list.packages) if (enabled.contains(p)) on++;
            String label = m.list.tv + "\n" + getString(R.string.setup_list_counts, m.present, m.list.packages.size(),
                    on, m.present - on) + "\n" + m.list.id;
            if (hasAsset(configAsset(m.list))) label += "  " + getString(R.string.setup_has_config);
            option(label, () -> buildPlan(m.list));
        }
        option(getString(R.string.setup_no_list), () -> buildPlan(null));
        if (!showSimilar && !similar.isEmpty()) {
            option(getString(R.string.setup_other_lists, similar.size()), () -> showLists(true));
        }
        option(getString(R.string.setup_lists_update, listsSource()), this::downloadLists);
        if (others && !model.isEmpty()) {
            setButtons(R.string.setup_back, (Runnable) this::showLists, R.string.setup_close, (Runnable) this::finish);
        } else {
            setButtons(R.string.setup_close, (Runnable) this::finish);
        }
        if (options.getChildCount() > 0) options.getChildAt(0).requestFocus();
    }

    private void buildPlan(Setup.TestedList chosen) {
        list = chosen;
        useConfig = true;
        pickedOptional.clear();
        show(getString(R.string.setup_checking));
        setButtons();
        background(adb -> {
            List<String> listed = list == null ? Collections.emptyList() : list.packages;
            List<String> check = new ArrayList<>();
            for (String p : listed) if (enabled.contains(p) && !Setup.core(p)) check.add(p);
            if (list != null) {
                for (String p : list.optional.keySet()) if (enabled.contains(p) && !Setup.core(p)) check.add(p);
            }
            wifi = null;
            if (check.contains(Setup.SETUPWRAITH)) {
                String w = adb.wifiOwners();
                if (w.contains("WIFI-READ") && w.contains("cname=")) wifi = w;
            }
            inputs = check.isEmpty() ? Collections.emptyMap() : Setup.inputs(adb.inputDrivers(check));
            handlers = Setup.claimants(adb.handlers());
            modelConfig = null;
            if (list != null && hasAsset(configAsset(list))) {
                try {
                    modelConfig = new JSONObject(asset(configAsset(list)));
                } catch (JSONException e) {
                    Log.w(TAG, "model config: " + e);
                }
            }
            currentConfig = readConfig();
            runOnUiThread(this::showPlan);
        });
    }

    // ---- This fork: newer lists from GitHub

    /** The lists a download put in filesDir, when they are newer than this install of the APK. */
    private File downloadedLists() {
        File f = new File(getFilesDir(), LISTS_FILE);
        try {
            long installed = getPackageManager().getPackageInfo(getPackageName(), 0).lastUpdateTime;
            return f.isFile() && f.lastModified() > installed ? f : null;
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    /** The downloaded lists when they are usable and newer than the APK's, else the APK's own. */
    private String lists() throws IOException {
        File f = downloadedLists();
        if (f != null) {
            String tsv = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            if (Setup.usableLists(tsv)) return tsv;
        }
        return asset(LISTS_FILE);
    }

    private String listsSource() {
        File f = downloadedLists();
        return f == null ? getString(R.string.setup_lists_builtin) : getString(R.string.setup_lists_downloaded,
                android.text.format.DateFormat.getDateFormat(this).format(new java.util.Date(f.lastModified())));
    }

    /** Downloads lists/debloat-lists.tsv from this fork's GitHub and ranks the lists again; nothing else changes. */
    private void downloadLists() {
        show(getString(R.string.setup_lists_downloading));
        setButtons();
        busy = true;
        Set<String> installed = new java.util.HashSet<>(enabled);
        installed.addAll(disabled);
        String url = getString(R.string.setup_lists_url);
        worker.execute(() -> {
            String message;
            try {
                String tsv = fetch(url);
                if (!Setup.usableLists(tsv)) throw new IOException("not a lists file");
                boolean same = tsv.equals(lists());
                File f = new File(getFilesDir(), LISTS_FILE), tmp = new File(getFilesDir(), LISTS_FILE + ".tmp");
                Files.write(tmp.toPath(), tsv.getBytes(StandardCharsets.UTF_8));
                Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING);
                matches = Setup.rank(Setup.parseLists(tsv), Build.MODEL, Build.DEVICE, Build.MANUFACTURER,
                        installed, MAX_LISTS);
                message = same ? getString(R.string.setup_lists_same)
                        : getString(R.string.setup_lists_updated, Setup.parseLists(tsv).size());
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "lists: " + e);
                message = getString(R.string.setup_lists_failed);
            } finally {
                busy = false;
            }
            String shown = message;
            runOnUiThread(() -> {
                Toast.makeText(this, shown, Toast.LENGTH_LONG).show();
                showLists();
            });
        });
    }

    private static String fetch(String url) throws IOException {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        c.setConnectTimeout(15_000);
        c.setReadTimeout(20_000);
        c.setUseCaches(false);
        try {
            if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode());
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                for (int n; (n = in.read(buf)) > 0; ) {
                    out.write(buf, 0, n);
                    if (out.size() > Setup.MAX_LISTS_BYTES) throw new IOException("too big");
                }
                return out.toString("UTF-8");
            }
        } finally {
            c.disconnect();
        }
    }

    private static String configAsset(Setup.TestedList l) {
        int slash = l.id.indexOf('/');
        return "configs/" + (slash > 0 ? l.id.substring(0, slash) : l.id) + ".json";
    }

    /** The config.json Home reads now, or an empty object; null when it is there but cannot be read. */
    private JSONObject readConfig() {
        File dir = Config.dir(this);
        File f = dir == null ? null : new File(dir, Config.FILE_NAME);
        if (f == null || !f.isFile()) return new JSONObject();
        try {
            return new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
        } catch (IOException | JSONException e) {
            return null;
        }
    }

    /**
     * The model's keys added to the config.json on the TV: a key the TV's own theme already sets keeps the theme's
     * value. app_keys keeps this fork's held Home (Setup.forkAppKeys).
     */
    private void mergeConfig() throws JSONException {
        addedKeys.clear();
        keptKeys.clear();
        mergedConfig = null;
        if (modelConfig == null || currentConfig == null) return;
        mergedConfig = new JSONObject(currentConfig.toString());
        for (java.util.Iterator<String> it = modelConfig.keys(); it.hasNext(); ) {
            String key = it.next();
            if (currentConfig.has(key)) {
                keptKeys.add(key);
                continue;
            }
            Object value = modelConfig.get(key);
            if (key.equals("app_keys") && value instanceof JSONArray) {
                List<String> keys = new ArrayList<>();
                JSONArray a = (JSONArray) value;
                for (int i = 0; i < a.length(); i++) keys.add(a.optString(i));
                value = new JSONArray(Setup.forkAppKeys(keys));
            }
            mergedConfig.put(key, value);
            addedKeys.add(key);
        }
    }

    /** The config Home will read after Apply. */
    private JSONObject effectiveConfig() {
        if (useConfig && mergedConfig != null && !addedKeys.isEmpty()) return mergedConfig;
        return currentConfig == null ? new JSONObject() : currentConfig;
    }

    private void showPlan() {
        try {
            mergeConfig();
        } catch (JSONException e) {
            Log.w(TAG, "merge: " + e);
            mergedConfig = null;
        }
        List<String> listed = new ArrayList<>();
        if (list != null) listed.addAll(list.packages);
        listed.addAll(pickedOptional);
        boolean redirect = !effectiveConfig().optString("stock_home_redirect", "").trim().isEmpty();
        plan = Setup.plan(getPackageName(), listed, enabled, disabled, homePkg, claimants, users,
                Arrays.asList(getResources().getStringArray(R.array.free_memory_never_close)), wifi, inputs,
                handlers, redirect);
        title.setText(getString(R.string.setup_step, 3, getString(R.string.setup_title)));
        StringBuilder s = new StringBuilder();
        s.append(getString(R.string.setup_plan_intro)).append("\n\n");
        switch (plan.home) {
            case OURS: s.append(getString(R.string.setup_plan_home_ours)); break;
            case SWITCH: s.append(getString(R.string.setup_plan_home_switch, plan.stock)); break;
            case SWITCH_KEEP_STOCK: s.append(getString(R.string.setup_plan_home_keep, plan.stock)); break;
            case REDIRECT: s.append(getString(R.string.setup_plan_home_redirect, plan.homePkg)); break;
            default: s.append(getString(R.string.setup_plan_home_leave, plan.homePkg.isEmpty() ? "?" : plan.homePkg));
        }
        s.append("\n").append(getString(R.string.setup_plan_services));
        if (effectiveConfig().optBoolean("restore_key_services", false)) {
            s.append("\n").append(getString(R.string.setup_plan_secure));
        }
        if (list != null) {
            s.append("\n\n");
            if (modelConfig == null) s.append(getString(R.string.setup_plan_config_none));
            else if (currentConfig == null || mergedConfig == null) s.append(getString(R.string.setup_plan_config_unreadable));
            else if (!useConfig) s.append(getString(R.string.setup_plan_config_off));
            else if (addedKeys.isEmpty()) s.append(getString(R.string.setup_plan_config_nothing));
            else s.append(getString(R.string.setup_plan_config_add, String.join(", ", addedKeys)));
            if (modelConfig != null && useConfig && !keptKeys.isEmpty()) {
                s.append("\n").append(getString(R.string.setup_plan_config_kept, String.join(", ", keptKeys)));
            }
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
        List<String> optional = availableOptional();
        if (!optional.isEmpty()) {
            option(topOptions, getString(R.string.setup_optional_row, pickedOptional.size(), optional.size()),
                    () -> showOptional(0));
        }
        List<Object> b = new ArrayList<>(Arrays.asList(R.string.setup_apply, (Runnable) this::apply));
        if (modelConfig != null && mergedConfig != null && (useConfig ? !addedKeys.isEmpty() : true)) {
            b.addAll(Arrays.asList(useConfig ? R.string.setup_config_skip : R.string.setup_config_use,
                    (Runnable) () -> {
                        useConfig = !useConfig;
                        showPlan();
                    }));
        }
        b.addAll(Arrays.asList(R.string.setup_back, (Runnable) this::showLists, R.string.setup_close,
                (Runnable) this::finish));
        setButtons(b.toArray());
    }

    /** This fork: the list's opt-in lines still on on this TV. */
    private List<String> availableOptional() {
        List<String> out = new ArrayList<>();
        if (list == null) return out;
        for (String p : list.optional.keySet()) if (enabled.contains(p)) out.add(p);
        return out;
    }

    /** This fork: the opt-in lines one by one, unticked until the user ticks them; Back returns to the plan. */
    private void showOptional(int focus) {
        title.setText(getString(R.string.setup_step, 3, getString(R.string.setup_title)));
        show(getString(R.string.setup_optional_intro, list.id));
        List<String> optional = availableOptional();
        for (int i = 0; i < optional.size(); i++) {
            String p = optional.get(i), note = list.optional.get(p);
            int at = i;
            option((pickedOptional.contains(p) ? "\u2611  " : "\u2610  ") + p
                    + (note == null || note.isEmpty() ? "" : "\n" + note), () -> {
                if (!pickedOptional.remove(p)) pickedOptional.add(p);
                showOptional(at);
            });
        }
        setButtons(R.string.setup_back, (Runnable) this::showPlan);
        if (focus < options.getChildCount()) options.getChildAt(focus).requestFocus();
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
        JSONObject writeConfig = useConfig && mergedConfig != null && !addedKeys.isEmpty() ? mergedConfig : null;
        boolean secure = effectiveConfig().optBoolean("restore_key_services", false);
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
            if (secure) adb.grant(self, "android.permission.WRITE_SECURE_SETTINGS");
            if (writeConfig != null) {
                if (writeConfigFile(writeConfig)) log(getString(R.string.setup_config_done, String.join(", ", addedKeys)));
                else log(getString(R.string.setup_config_failed));
            }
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
            if (restoreConfigFile()) log(getString(R.string.setup_config_restored));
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

    /** Writes config.json, keeping the one it replaces (or that there was none) the first time, for Undo all. */
    private boolean writeConfigFile(JSONObject config) {
        File dir = Config.dir(this);
        if (dir == null) return false;
        try {
            Files.createDirectories(dir.toPath());
            File f = new File(dir, Config.FILE_NAME);
            File backup = new File(getFilesDir(), CONFIG_BACKUP), none = new File(getFilesDir(), CONFIG_NONE);
            if (!backup.exists() && !none.exists()) {
                if (f.isFile()) Files.copy(f.toPath(), backup.toPath());
                else Files.write(none.toPath(), new byte[0]);
            }
            Files.write(f.toPath(), config.toString(2).getBytes(StandardCharsets.UTF_8));
            configChanged = true;
            return true;
        } catch (IOException | JSONException e) {
            Log.w(TAG, "config: " + e);
            return false;
        }
    }

    /** Puts back the config.json from before the first setup; true when there was one to put back. */
    private boolean restoreConfigFile() {
        File backup = new File(getFilesDir(), CONFIG_BACKUP), none = new File(getFilesDir(), CONFIG_NONE);
        File dir = Config.dir(this);
        if (dir == null || (!backup.exists() && !none.exists())) return false;
        try {
            File f = new File(dir, Config.FILE_NAME);
            if (backup.exists()) Files.copy(backup.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING);
            else Files.deleteIfExists(f.toPath());
            Files.deleteIfExists(backup.toPath());
            Files.deleteIfExists(none.toPath());
            configChanged = true;
            return true;
        } catch (IOException e) {
            Log.w(TAG, "config undo: " + e);
            return false;
        }
    }

    private boolean hasAsset(String name) {
        try (InputStream ignored = getAssets().open(name)) {
            return true;
        } catch (IOException e) {
            return false;
        }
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
        topOptions.removeAllViews();
        body.setText(text);
        scroll.scrollTo(0, 0);
    }

    private void option(String label, Runnable action) {
        option(options, label, action);
    }

    private void option(LinearLayout into, String label, Runnable action) {
        TextView row = text(17, Color.WHITE);
        row.setText(label);
        row.setBackgroundResource(R.drawable.settings_choice_bg);
        row.setPadding(dp(18), dp(10), dp(18), dp(10));
        row.setFocusable(true);
        row.setClickable(true);
        row.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(10);
        if (into == topOptions) lp.bottomMargin = dp(14);
        into.addView(row, lp);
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
