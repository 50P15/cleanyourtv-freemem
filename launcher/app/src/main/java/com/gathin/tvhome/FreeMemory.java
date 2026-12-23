package com.gathin.tvhome;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * "Free up memory": force-stops every user app that has a live process, plus the system apps listed in
 * free_memory_close_system, through the TV's own adb (SelfAdb), since FORCE_STOP_PACKAGES is a signature permission.
 * Running apps are read from `ps`, not FLAG_STOPPED, which most system apps never clear. Never stopped: this
 * launcher, the default Home, the app on screen, any app with an enabled accessibility service, persistent apps and
 * free_memory_never_close (Bluetooth: the remote dies with it), and the apps kept open on the TV or by the theme
 * (KeepApps). It also reapplies the cached-process limit.
 */
final class FreeMemory {
    private static final String TAG = "TvHome.Memory";
    static final String PREFS = "self_adb";
    static final String ALLOWED = "allowed";
    /** Launcher setting: the remote's memory action (held Home) frees memory; off, it opens Home instead. */
    static final String REMOTE_KEY = "free_memory_remote";

    private static final String[] NEVER_PREFIXES = {"com.android.providers.", "com.mediatek."};
    private static final Pattern PROCESS = Pattern.compile("^\\s*(\\d+)\\s+(\\S+)\\s*$");
    private static final Pattern RESUMED = Pattern.compile("u\\d+ ([A-Za-z0-9_.]+)/");
    private static volatile boolean running;

    private FreeMemory() {
    }

    static boolean allowed(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(ALLOWED, false);
    }

    static boolean remoteKeyOn(Context ctx) {
        return ctx.getSharedPreferences(Config.SETTINGS_NAME, Context.MODE_PRIVATE).getBoolean(REMOTE_KEY, true);
    }

    /** True when adbd listens on 5555; checked first so a closed port is reported in words, not as a timeout. */
    static boolean portOpen() {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", 5555), 500);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Runs in the background and ends with a toast. With authorize, a key the TV does not trust yet puts the
     * "Allow USB debugging?" prompt on screen and waits for it; without, it says how to authorize instead.
     */
    static void run(Context ctx, boolean authorize) {
        if (running) return;
        running = true;
        Context app = ctx.getApplicationContext();
        Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            String message;
            try {
                message = freeUp(app, main, authorize);
            } catch (SelfAdb.NotAllowed e) {
                message = app.getString(R.string.free_memory_not_allowed);
            } catch (Exception e) {
                Log.w(TAG, "free memory: " + e);
                message = app.getString(R.string.self_adb_failed);
            } finally {
                running = false;
            }
            String shown = message;
            main.post(() -> Toast.makeText(app, shown, Toast.LENGTH_LONG).show());
        }, "free-memory").start();
    }

    private static String freeUp(Context app, Handler main, boolean authorize) throws Exception {
        if (!portOpen()) return app.getString(R.string.free_memory_port_closed);
        Runnable prompt = authorize
                ? () -> main.post(() -> Toast.makeText(app, R.string.self_adb_allow, Toast.LENGTH_LONG).show())
                : null;
        try (SelfAdb adb = SelfAdb.connect(app, authorize ? 60_000 : 0, prompt)) {
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(ALLOWED, true).apply();
            if (android.os.Build.VERSION.SDK_INT >= 33 && app.checkSelfPermission(
                    android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                adb.grantNotifications(app.getPackageName());
            }
            PackageManager pm = app.getPackageManager();
            Map<String, Integer> flags = new HashMap<>();
            for (ApplicationInfo ai : pm.getInstalledApplications(0)) flags.put(ai.packageName, ai.flags);
            Set<String> running = runningPackages(adb.processes(), flags.keySet(), uid -> {
                String[] pkgs = pm.getPackagesForUid(uid);
                return pkgs != null && pkgs.length == 1 ? pkgs[0] : null;
            });
            Set<String> keep = new HashSet<>(Arrays.asList(
                    app.getResources().getStringArray(R.array.free_memory_never_close)));
            keep.add(app.getPackageName());
            keep.addAll(KeepApps.all(app));
            keep.addAll(homePackages(pm));
            keep.addAll(accessibilityPackages(Settings.Secure.getString(app.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)));
            String front = foreground(adb.resumedActivities());
            if (front != null) keep.add(front);
            Set<String> system = new HashSet<>(Arrays.asList(
                    app.getResources().getStringArray(R.array.free_memory_close_system)));
            List<String> stop = toStop(running, flags, system, keep);
            Log.i(TAG, "front " + front + ", stopping " + stop);
            adb.forceStop(stop);
            adb.ensureCacheLimit(app.getResources().getInteger(R.integer.cache_limit));
            ActivityManager am = app.getSystemService(ActivityManager.class);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            if (am != null) am.getMemoryInfo(mi);
            return app.getString(R.string.memory_freed, stop.size(), mi.availMem / (1024 * 1024));
        }
    }

    /**
     * The installed packages with a live process, from `ps -A -o UID=,NAME=` lines ("10123 com.app:service"): the
     * name before ':' when it is a package, else the uid's package when that uid has only one. Native processes and
     * kernel threads match neither.
     */
    static Set<String> runningPackages(String ps, Collection<String> installed, IntFunction<String> soleUidPackage) {
        Set<String> found = new LinkedHashSet<>();
        for (String line : ps.split("\n")) {
            Matcher m = PROCESS.matcher(line);
            if (!m.matches()) continue;
            String name = m.group(2);
            int colon = name.indexOf(':');
            if (colon > 0) name = name.substring(0, colon);
            if (installed.contains(name)) {
                found.add(name);
                continue;
            }
            int uid;
            try {
                uid = Integer.parseInt(m.group(1));
            } catch (NumberFormatException e) {
                continue;
            }
            if (uid % 100000 < 10000) continue;
            String pkg = soleUidPackage.apply(uid);
            if (pkg != null) found.add(pkg);
        }
        return found;
    }

    /** What to force-stop: running user apps and the listed system apps, minus every protected one. */
    static List<String> toStop(Set<String> running, Map<String, Integer> flags, Set<String> closeSystem,
            Set<String> keep) {
        List<String> stop = new ArrayList<>();
        for (String pkg : running) {
            Integer f = flags.get(pkg);
            if (f == null || keep.contains(pkg) || (f & ApplicationInfo.FLAG_PERSISTENT) != 0) continue;
            boolean never = false;
            for (String prefix : NEVER_PREFIXES) never |= pkg.startsWith(prefix);
            if (never) continue;
            if ((f & ApplicationInfo.FLAG_SYSTEM) == 0 || closeSystem.contains(pkg)) stop.add(pkg);
        }
        return stop;
    }

    /** The package of the first resumed activity in `dumpsys activity activities` output, or null. */
    static String foreground(String dumpsys) {
        Matcher m = RESUMED.matcher(dumpsys);
        return m.find() ? m.group(1) : null;
    }

    /** Packages from Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES ("pkg/.Service:pkg2/.Other"). */
    static Set<String> accessibilityPackages(String enabled) {
        Set<String> pkgs = new HashSet<>();
        if (enabled == null) return pkgs;
        for (String service : enabled.split(":")) {
            int slash = service.indexOf('/');
            if (slash > 0) pkgs.add(service.substring(0, slash).trim());
        }
        return pkgs;
    }

    private static Set<String> homePackages(PackageManager pm) {
        Set<String> pkgs = new HashSet<>();
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        ResolveInfo def = pm.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
        if (def != null && def.activityInfo != null) pkgs.add(def.activityInfo.packageName);
        return pkgs;
    }

    /** Kept for Home's own check: reapplies the cache limit without ever prompting. */
    static void keepCacheLimit(Context ctx, int limit) {
        if (limit <= 0 || !allowed(ctx)) return;
        Context app = ctx.getApplicationContext();
        new Thread(() -> {
            try (SelfAdb adb = SelfAdb.connect(app, 0, null)) {
                adb.ensureCacheLimit(limit);
            } catch (Exception e) {
                Log.w(TAG, "cache limit: " + e);
            }
        }, "cache-limit").start();
    }
}
