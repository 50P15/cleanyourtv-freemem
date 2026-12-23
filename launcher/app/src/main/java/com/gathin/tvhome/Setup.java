package com.gathin.tvhome;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The fork's "Set up this TV" (SetupActivity), without Android types so it runs in plain JVM tests: the tested lists
 * of examples/ (built into the APK as assets/debloat-lists.tsv), which of them fit this TV, and the plan, with the
 * guards tools/disable.sh and build-and-install.sh apply before a package is switched off.
 */
final class Setup {
    /** tools/disable.sh's CORE_RE and CORE_OK (tests/test_fork_setup.py keeps them the same). */
    static final Pattern CORE_RE = Pattern.compile("^(android|android\\.ext\\.(services|shared)|com\\.(google\\.)?android\\.sdksandbox|com\\.android\\.location\\.fused|com\\.android\\.systemui|com\\.android\\.shell|com\\.android\\.phone|com\\.android\\.settings|com\\.android\\.tv\\.settings|com\\.(google\\.)?android\\.(permissioncontroller|packageinstaller|ext\\.services|ext\\.shared|modulemetadata)|com\\.google\\.android\\.overlay\\.modules.*|com\\.android\\.providers\\..*|com\\.cltv\\.mal|com\\.mediatek\\.(tis|tv\\.service|tv\\.agent))$");
    static final Pattern CORE_OK = Pattern.compile("^com\\.android\\.providers\\.(calendar|contacts|userdictionary|blockednumber)$");
    /** build-and-install.sh's KNOWN_STOCK_LAUNCHERS. */
    static final List<String> STOCK_LAUNCHERS = Arrays.asList("com.google.android.tvlauncher",
            "com.google.android.apps.tv.launcherx", "com.google.android.leanbacklauncher", "com.mitv.tvhome",
            "com.droidlogic.mboxlauncher");
    static final String SETUPWRAITH = "com.google.android.tungsten.setupwraith";
    static final String LAUNCHERX = "com.google.android.apps.tv.launcherx";
    static final String SMARTDEVICE = "com.smartdevice.global.service";

    enum Why { CORE, SELF, KEEP, HOME, WIFI, INPUT, UNCHECKED, HANDLER }

    /** REDIRECT: the model's config.json sets stock_home_redirect, so the stock launcher stays Home (and on). */
    enum Home { OURS, SWITCH, SWITCH_KEEP_STOCK, REDIRECT, LEAVE }

    /** The fork's held Home, added to a model's app_keys that has no held-Home entry of its own. */
    static final String MEMORY_HOLD = "hold:KEYCODE_HOME:memory";

    private static final Pattern NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+");
    private static final Pattern CLAIM = Pattern.compile("(?m)^\\s*([A-Za-z0-9_.]+)/[A-Za-z0-9_.$]+");

    private Setup() {
    }

    /** One tested list: its examples/ path, brand, the TV it was made on and the packages it switches off. */
    static final class TestedList {
        final String id, brand, tv;
        final List<String> packages;
        /** This fork: the list's commented-out opt-in lines, package to its note, in list order. */
        final Map<String, String> optional;

        TestedList(String id, String brand, String tv, List<String> packages) {
            this(id, brand, tv, packages, Collections.<String, String>emptyMap());
        }

        TestedList(String id, String brand, String tv, List<String> packages, Map<String, String> optional) {
            this.id = id;
            this.brand = brand;
            this.tv = tv;
            this.packages = packages;
            this.optional = optional;
        }
    }

    /** A list that fits this TV: how many of its packages are installed, and whether its folder names the model. */
    static final class Match {
        final TestedList list;
        final int present;
        final boolean model;

        Match(TestedList list, int present, boolean model) {
            this.list = list;
            this.present = present;
            this.model = model;
        }
    }

    /** The matches from this TV's own model (model) or from other models, in rank order. */
    static List<Match> modelMatches(List<Match> matches, boolean model) {
        List<Match> out = new ArrayList<>();
        for (Match m : matches) if (m.model == model) out.add(m);
        return out;
    }

    /**
     * assets/debloat-lists.tsv: "folder/file TAB brand TAB tv TAB pkg pkg ..." per line, and in this fork a fifth
     * field with the opt-in lines, "pkg note" joined by U+001E.
     */
    static List<TestedList> parseLists(String tsv) {
        List<TestedList> lists = new ArrayList<>();
        for (String line : tsv.split("\n")) {
            String[] f = line.split("\t", -1);
            if (f.length != 4 && f.length != 5) continue;
            List<String> pkgs = new ArrayList<>();
            for (String p : f[3].trim().split(" +")) if (NAME.matcher(p).matches()) pkgs.add(p);
            Map<String, String> optional = new LinkedHashMap<>();
            if (f.length == 5) {
                for (String e : f[4].split("\u001e")) {
                    String[] w = e.trim().split(" ", 2);
                    if (NAME.matcher(w[0]).matches() && !pkgs.contains(w[0])) {
                        optional.put(w[0], w.length > 1 ? w[1].trim() : "");
                    }
                }
            }
            if (!pkgs.isEmpty()) lists.add(new TestedList(f[0], f[1], f[2], pkgs, optional));
        }
        return lists;
    }

    /**
     * This fork: whether a downloaded lists/debloat-lists.tsv can stand in for the APK's own: a page that is not the
     * file (an error page, a cut-off download) parses to few or no lists.
     */
    static boolean usableLists(String tsv) {
        return tsv != null && tsv.length() < MAX_LISTS_BYTES && parseLists(tsv).size() >= MIN_LISTS;
    }

    static final int MAX_LISTS_BYTES = 4 << 20, MIN_LISTS = 20;

    /** "MiTV-AFMU0" as a folder word: "mitv-afmu0". */
    static String slug(String s) {
        if (s == null) return "";
        return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
    }

    /**
     * The lists worth offering, best first: those whose folder names this model or device, then by how many of
     * their packages the TV has (at least 3), the TV's own brand ahead on a tie. At most max of them.
     */
    static List<Match> rank(List<TestedList> lists, String model, String device, String brand,
            Set<String> installed, int max) {
        List<String> words = new ArrayList<>();
        for (String w : new String[]{slug(model), slug(device)}) if (w.length() >= 4) words.add(w);
        String b = slug(brand);
        List<Match> found = new ArrayList<>();
        for (TestedList l : lists) {
            String folder = l.id.contains("/") ? l.id.substring(0, l.id.indexOf('/')) : l.id;
            boolean model0 = false;
            for (String w : words) model0 |= Pattern.compile("(^|-)" + Pattern.quote(w) + "(-|$)").matcher(folder).find();
            int present = 0;
            for (String p : l.packages) if (installed.contains(p)) present++;
            if (model0 || present >= 3) found.add(new Match(l, present, model0));
        }
        found.sort((x, y) -> {
            if (x.model != y.model) return x.model ? -1 : 1;
            if (x.present != y.present) return y.present - x.present;
            boolean bx = slug(x.list.brand).equals(b), by = slug(y.list.brand).equals(b);
            if (bx != by) return bx ? -1 : 1;
            return x.list.id.compareTo(y.list.id);
        });
        return found.size() > max ? new ArrayList<>(found.subList(0, max)) : found;
    }

    /** The names in a `pm list packages` answer. */
    static Set<String> packageNames(String pm) {
        Set<String> names = new LinkedHashSet<>();
        for (String line : pm.split("\n")) {
            line = line.trim();
            if (!line.startsWith("package:")) continue;
            String name = line.substring("package:".length()).trim();
            if (NAME.matcher(name).matches() || name.equals("android")) names.add(name);
        }
        return names;
    }

    /** The packages of the components in a `query-activities --brief` / `resolve-activity --brief` answer. */
    static Set<String> claimants(String brief) {
        Set<String> pkgs = new LinkedHashSet<>();
        Matcher m = CLAIM.matcher(brief);
        while (m.find()) pkgs.add(m.group(1));
        return pkgs;
    }

    static boolean core(String pkg) {
        return CORE_RE.matcher(pkg).matches() && !CORE_OK.matcher(pkg).matches();
    }

    /** Home's package from resolve-activity's last line, "android" for the chooser, "" when unreadable. */
    static String homePackage(String resolved) {
        int slash = resolved.indexOf('/');
        String pkg = slash > 0 ? resolved.substring(0, slash).trim() : resolved.trim();
        return pkg.equals("android") || NAME.matcher(pkg).matches() ? pkg : "";
    }

    /** Which stock launcher to hand Home over from: the owner when it is known stock, or the one stock claimant. */
    static String stockLauncher(String homePkg, Set<String> claimants) {
        if (STOCK_LAUNCHERS.contains(homePkg)) return homePkg;
        if (!homePkg.equals("android")) return null;
        String found = null;
        for (String k : STOCK_LAUNCHERS) {
            if (!claimants.contains(k)) continue;
            if (found != null) return null;
            found = k;
        }
        return found;
    }

    /** What the setup would do; nothing on the TV is changed to make one. */
    static final class Plan {
        Home home = Home.LEAVE;
        String homePkg = "";
        String stock;
        final List<String> disable = new ArrayList<>();
        final Map<String, Why> kept = new LinkedHashMap<>();
        int alreadyOff, missing;
    }

    /**
     * Builds the plan. wifiOwners, inputs and handlers are what the TV answered, null when it could not be read: an
     * unreadable Wi-Fi owner keeps setupwraith on, unread input drivers keep every package on.
     *
     * @param inputs per package "hw"/"ok"/"unchecked" (SelfAdb.inputDrivers)
     */
    static Plan plan(String self, List<String> listed, Set<String> enabled, Set<String> disabled, String homePkg,
            Set<String> homeClaimants, int users, Collection<String> keep, String wifiOwners,
            Map<String, String> inputs, Set<String> handlers, boolean stockHomeRedirect) {
        Plan plan = new Plan();
        plan.homePkg = homePkg;
        if (homePkg.equals(self)) {
            plan.home = Home.OURS;
        } else {
            plan.stock = stockLauncher(homePkg, homeClaimants);
            if (stockHomeRedirect) {
                plan.home = Home.REDIRECT;
            } else if (plan.stock != null) {
                boolean guard = plan.stock.equals(LAUNCHERX) && enabled.contains(SMARTDEVICE) && users > 1;
                plan.home = guard ? Home.SWITCH_KEEP_STOCK : Home.SWITCH;
            }
        }
        for (String p : new LinkedHashSet<>(listed)) {
            if (disabled.contains(p)) {
                plan.alreadyOff++;
                continue;
            }
            if (!enabled.contains(p)) {
                plan.missing++;
                continue;
            }
            Why why = null;
            if (core(p)) why = Why.CORE;
            else if (p.equals(self)) why = Why.SELF;
            else if (keep.contains(p)) why = Why.KEEP;
            else if (p.equals(plan.stock)) why = plan.home == Home.SWITCH ? null : Why.HOME;
            else if (p.equals(homePkg) || (plan.home != Home.OURS && plan.stock == null && homeClaimants.contains(p))) {
                why = Why.HOME;
            } else if (p.equals(SETUPWRAITH) && (wifiOwners == null || wifiOwners.contains("setupwraith"))) {
                why = Why.WIFI;
            } else if (inputs == null || !inputs.containsKey(p) || inputs.get(p).equals("unchecked")) {
                why = Why.UNCHECKED;
            } else if (inputs.get(p).equals("hw")) {
                why = Why.INPUT;
            } else if (handlers != null && handlers.contains(p)) {
                why = Why.HANDLER;
            }
            if (why != null) plan.kept.put(p, why);
            else if (!p.equals(plan.stock)) plan.disable.add(p);
        }
        return plan;
    }

    /**
     * A model's app_keys for this fork: as they are, plus the held Home that frees memory when none of them already
     * gives a held Home a job (a config.json app_keys replaces config.xml's, which hold it).
     */
    static List<String> forkAppKeys(List<String> keys) {
        List<String> out = new ArrayList<>(keys);
        for (String k : keys) if (k.trim().startsWith("hold:KEYCODE_HOME:")) return out;
        out.add(MEMORY_HOLD);
        return out;
    }

    /** SelfAdb.inputDrivers' lines as package -> "hw" / "ok" / "unchecked"; null without its end marker. */
    static Map<String, String> inputs(String answer) {
        if (!answer.contains("INPUTS-READ")) return null;
        Map<String, String> found = new LinkedHashMap<>();
        for (String line : answer.split("\n")) {
            String[] w = line.trim().split(" ");
            if (w.length == 2 && NAME.matcher(w[1]).matches()) found.put(w[1], w[0]);
        }
        return found;
    }

    /** The undo record: "stock pkg" for a launcher handed over, "pkg pkg" per package switched off. */
    static List<String> record(Collection<String> earlier, String stock, Collection<String> disable) {
        Set<String> lines = new LinkedHashSet<>(earlier);
        if (stock != null) lines.add("stock " + stock);
        for (String p : disable) lines.add("pkg " + p);
        return new ArrayList<>(lines);
    }

    static List<String> recordLines(String text) {
        List<String> lines = new ArrayList<>();
        if (text == null) return lines;
        for (String line : text.split("\n")) {
            String[] w = line.trim().split(" ");
            if (w.length == 2 && (w[0].equals("stock") || w[0].equals("pkg")) && NAME.matcher(w[1]).matches()) {
                lines.add(w[0] + " " + w[1]);
            }
        }
        return Collections.unmodifiableList(lines);
    }
}
