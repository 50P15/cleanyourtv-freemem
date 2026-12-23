package com.gathin.tvhome;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Test;

public class SetupTest {
    private static final String SELF = "com.gathin.tvhome";

    private static Set<String> set(String... s) {
        return new HashSet<>(Arrays.asList(s));
    }

    @Test
    public void listsAreParsedAndBadNamesDropped() {
        List<Setup.TestedList> lists = Setup.parseLists(
                "xiaomi-mitv-afmu0/debloat.txt\tXiaomi\tMi Box S\tcom.a.b com.c.d not;rm\nbroken line\n");
        assertEquals(1, lists.size());
        assertEquals(Arrays.asList("com.a.b", "com.c.d"), lists.get(0).packages);
        assertTrue(lists.get(0).optional.isEmpty());
    }

    @Test
    public void optionalLinesKeepTheirNoteAndSkipListedApps() {
        List<Setup.TestedList> lists = Setup.parseLists("a/debloat.txt\tA\tB\tcom.a.b\t"
                + "com.x.y Prime Video\u001ecom.a.b dup\u001ecom.z.z\u001enot;rm x\n");
        assertEquals(1, lists.size());
        assertEquals(Arrays.asList("com.x.y", "com.z.z"), new java.util.ArrayList<>(lists.get(0).optional.keySet()));
        assertEquals("Prime Video", lists.get(0).optional.get("com.x.y"));
        assertEquals("", lists.get(0).optional.get("com.z.z"));
    }

    @Test
    public void theModelsFolderComesFirstThenTheOverlap() {
        List<Setup.TestedList> lists = Setup.parseLists(
                "other-brand/debloat.txt\tOther\tX\tcom.a.a com.a.b com.a.c com.a.d\n"
                + "xiaomi-mitv-afmu0/debloat.txt\tXiaomi\tBox\tcom.a.a\n"
                + "xiaomi-mitv-afmu00/debloat.txt\tXiaomi\tNot this\tcom.z.z\n"
                + "tiny/debloat.txt\tOther\tY\tcom.a.a com.z.y\n");
        List<Setup.Match> m = Setup.rank(lists, "MiTV-AFMU0", "twilight", "Xiaomi",
                set("com.a.a", "com.a.b", "com.a.c", "com.a.d"), 6);
        assertEquals(2, m.size());
        assertEquals("xiaomi-mitv-afmu0/debloat.txt", m.get(0).list.id);
        assertTrue(m.get(0).model);
        assertEquals(4, m.get(1).present);
        assertEquals(1, Setup.modelMatches(m, true).size());
        assertEquals("other-brand/debloat.txt", Setup.modelMatches(m, false).get(0).list.id);
    }

    @Test
    public void pmAndBriefAnswersAreRead() {
        assertEquals(set("com.a.b", "android"), Setup.packageNames("package:com.a.b\r\npackage:android\nnoise\n"));
        assertEquals(set("com.google.android.apps.tv.launcherx", SELF), Setup.claimants(
                "priority=0 preferredOrder=0 match=0x108000 specificIndex=-1 isDefault=false\n"
                + "com.google.android.apps.tv.launcherx/.home.HomeActivity\n"
                + "  com.gathin.tvhome/.MainActivity\n"));
        assertEquals("android", Setup.homePackage("android/com.android.internal.app.ResolverActivity"));
        assertEquals("", Setup.homePackage("No activity found"));
    }

    @Test
    public void theStockLauncherIsTheOwnerOrTheOnlyStockClaimant() {
        assertEquals("com.mitv.tvhome", Setup.stockLauncher("com.mitv.tvhome", set()));
        assertEquals("com.google.android.tvlauncher",
                Setup.stockLauncher("android", set(SELF, "com.google.android.tvlauncher")));
        assertNull(Setup.stockLauncher("android",
                set("com.google.android.tvlauncher", "com.google.android.apps.tv.launcherx")));
        assertNull(Setup.stockLauncher("com.spocky.projengmenu", set()));
    }

    private static Map<String, String> ok(String... pkgs) {
        Map<String, String> m = new HashMap<>();
        for (String p : pkgs) m.put(p, "ok");
        return m;
    }

    @Test
    public void thePlanKeepsWhatTheScriptsKeep() {
        String stock = "com.google.android.apps.tv.launcherx";
        List<String> listed = Arrays.asList("com.android.systemui", "com.bloat.one", stock, Setup.SETUPWRAITH,
                "com.hdmi.driver", "com.live.tv", "com.android.bluetooth", "com.gone.app", "com.off.app",
                "com.android.providers.calendar");
        Set<String> enabled = set("com.android.systemui", "com.bloat.one", stock, Setup.SETUPWRAITH,
                "com.hdmi.driver", "com.live.tv", "com.android.bluetooth", "com.android.providers.calendar");
        Map<String, String> inputs = ok("com.bloat.one", Setup.SETUPWRAITH, "com.live.tv", "com.android.bluetooth");
        inputs.put("com.hdmi.driver", "hw");
        Setup.Plan p = Setup.plan(SELF, listed, enabled, set("com.off.app"), stock, set(stock, SELF), 1,
                Collections.singletonList("com.android.bluetooth"), "cname=com.google.android.tungsten.setupwraith",
                inputs, set("com.live.tv"), false);
        assertEquals(Setup.Home.SWITCH, p.home);
        assertEquals(stock, p.stock);
        assertEquals(Collections.singletonList("com.bloat.one"), p.disable);
        assertEquals(Setup.Why.CORE, p.kept.get("com.android.systemui"));
        assertEquals(Setup.Why.WIFI, p.kept.get(Setup.SETUPWRAITH));
        assertEquals(Setup.Why.INPUT, p.kept.get("com.hdmi.driver"));
        assertEquals(Setup.Why.HANDLER, p.kept.get("com.live.tv"));
        assertEquals(Setup.Why.KEEP, p.kept.get("com.android.bluetooth"));
        assertEquals(Setup.Why.UNCHECKED, p.kept.get("com.android.providers.calendar"));
        assertFalse(p.kept.containsKey(stock));
        assertEquals(1, p.alreadyOff);
        assertEquals(1, p.missing);
    }

    @Test
    public void unreadInputDriversKeepEverythingOn() {
        Setup.Plan p = Setup.plan(SELF, Arrays.asList("com.bloat.one"), set("com.bloat.one"), set(), SELF, set(SELF),
                1, Collections.emptyList(), null, null, set(), false);
        assertEquals(Setup.Home.OURS, p.home);
        assertTrue(p.disable.isEmpty());
        assertEquals(Setup.Why.UNCHECKED, p.kept.get("com.bloat.one"));
    }

    @Test
    public void launcherxStaysOnWithTheKeyServiceAndASecondUser() {
        String stock = Setup.LAUNCHERX;
        Setup.Plan p = Setup.plan(SELF, Arrays.asList(stock), set(stock, Setup.SMARTDEVICE), set(), stock,
                set(stock, SELF), 2, Collections.emptyList(), null, ok(stock), set(), false);
        assertEquals(Setup.Home.SWITCH_KEEP_STOCK, p.home);
        assertEquals(Setup.Why.HOME, p.kept.get(stock));
    }

    @Test
    public void anUnknownHomeIsLeftAndItsClaimantsKept() {
        Setup.Plan p = Setup.plan(SELF, Arrays.asList("com.other.launcher"), set("com.other.launcher"), set(),
                "com.other.launcher", set("com.other.launcher", SELF), 1, Collections.emptyList(), null,
                ok("com.other.launcher"), set(), false);
        assertEquals(Setup.Home.LEAVE, p.home);
        assertEquals(Setup.Why.HOME, p.kept.get("com.other.launcher"));
    }

    @Test
    public void aModelThatRedirectsHomeKeepsTheStockLauncher() {
        String stock = "com.google.android.tvlauncher";
        Setup.Plan p = Setup.plan(SELF, Arrays.asList(stock, "com.bloat.one"), set(stock, "com.bloat.one"), set(),
                stock, set(stock, SELF), 1, Collections.emptyList(), null, ok(stock, "com.bloat.one"), set(), true);
        assertEquals(Setup.Home.REDIRECT, p.home);
        assertEquals(Setup.Why.HOME, p.kept.get(stock));
        assertEquals(Collections.singletonList("com.bloat.one"), p.disable);
    }

    @Test
    public void theHeldHomeIsAddedOnlyWhenTheModelLeavesItFree() {
        assertEquals(Arrays.asList("KEYCODE_ALL_APPS:home", Setup.MEMORY_HOLD),
                Setup.forkAppKeys(Arrays.asList("KEYCODE_ALL_APPS:home")));
        assertEquals(Arrays.asList("hold:KEYCODE_HOME:notifications"),
                Setup.forkAppKeys(Arrays.asList("hold:KEYCODE_HOME:notifications")));
    }

    @Test
    public void theRecordMergesAndRejectsAnythingElse() {
        List<String> r = Setup.record(Arrays.asList("pkg com.a.b"), "com.mitv.tvhome", Arrays.asList("com.a.b", "com.c.d"));
        assertEquals(Arrays.asList("pkg com.a.b", "stock com.mitv.tvhome", "pkg com.c.d"), r);
        assertEquals(Arrays.asList("pkg com.a.b", "stock com.x.y"),
                Setup.recordLines("pkg com.a.b\nstock com.x.y\npkg rm -rf\nother com.a.b\n"));
    }

    @Test
    public void inputAnswersNeedTheirEndMarker() {
        assertNull(Setup.inputs("ok com.a.b\n"));
        assertEquals("hw", Setup.inputs("hw com.a.b\nok com.c.d\nINPUTS-READ\n").get("com.a.b"));
    }

    @Test
    public void onlyAFileOfManyListsReplacesTheAppsOwn() throws Exception {
        assertFalse(Setup.usableLists(null));
        assertFalse(Setup.usableLists("<html>404: Not Found</html>"));
        assertFalse(Setup.usableLists("a/debloat.txt\tA\tA TV\tcom.a.b com.c.d\t\n"));
        String published = new String(java.nio.file.Files.readAllBytes(
                java.nio.file.Paths.get("../../lists/debloat-lists.tsv")), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(Setup.usableLists(published));
        assertFalse(Setup.usableLists(published.substring(0, published.length() / 50)));
    }
}
