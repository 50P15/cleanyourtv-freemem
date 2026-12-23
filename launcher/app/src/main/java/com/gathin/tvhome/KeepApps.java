package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;

/**
 * This fork: the apps "Free up memory" never closes on top of free_memory_never_close. Chosen on the TV (Launcher
 * settings, or a tile's menu) and kept in the launcher's settings, not a theme choice, so Follow theme leaves them;
 * a theme or a model's config.json adds its own with free_memory_keep_apps, which the TV cannot untick.
 */
final class KeepApps {
    static final String KEY = "free_memory_keep";

    private KeepApps() {
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(Config.SETTINGS_NAME, Context.MODE_PRIVATE);
    }

    /** The apps ticked on the TV. */
    static Set<String> chosen(Context ctx) {
        return new TreeSet<>(prefs(ctx).getStringSet(KEY, new HashSet<>()));
    }

    /** The apps the theme's config.json keeps (free_memory_keep_apps). */
    static Set<String> fromTheme(Context ctx) {
        return new TreeSet<>(Config.load(ctx).freeMemoryKeepApps);
    }

    /** Every app kept open: the TV's choices and the theme's. */
    static Set<String> all(Context ctx) {
        return union(chosen(ctx), Config.load(ctx).freeMemoryKeepApps);
    }

    static Set<String> union(Collection<String> chosen, Collection<String> theme) {
        Set<String> out = new TreeSet<>(chosen);
        out.addAll(theme);
        return out;
    }

    static void set(Context ctx, String pkg, boolean keep) {
        Set<String> s = chosen(ctx);
        if (keep) s.add(pkg);
        else s.remove(pkg);
        prefs(ctx).edit().putStringSet(KEY, new HashSet<>(s)).apply();
    }
}
