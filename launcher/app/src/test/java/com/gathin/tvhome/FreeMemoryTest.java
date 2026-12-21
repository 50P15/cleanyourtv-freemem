package com.gathin.tvhome;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.pm.ApplicationInfo;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class FreeMemoryTest {
    private static final String PS = String.join("\n",
            "0 init",
            "0 [kthreadd]",
            "1000 system_server",
            "10061 com.google.android.katniss:interactor",
            "10061 com.google.android.katniss:search",
            "10150 com.nuvio.tv",
            "10151 org.smarttube.stable:background",
            "10152 some_native_helper",
            "10153 shared_helper",
            "1002 com.android.bluetooth",
            "");

    @Test public void runningPackagesFromPs() {
        Set<String> installed = new HashSet<>(Arrays.asList("com.google.android.katniss", "com.nuvio.tv",
                "org.smarttube.stable", "com.android.bluetooth", "com.app.native", "com.netflix.ninja"));
        Set<String> found = FreeMemory.runningPackages(PS, installed,
                uid -> uid == 10152 ? "com.app.native" : null);
        assertEquals(new LinkedHashSet<>(Arrays.asList("com.google.android.katniss", "com.nuvio.tv",
                "org.smarttube.stable", "com.app.native", "com.android.bluetooth")), found);
    }

    @Test public void toStopKeepsProtectedApps() {
        Map<String, Integer> flags = new HashMap<>();
        flags.put("com.nuvio.tv", 0);
        flags.put("org.smarttube.stable", 0);
        flags.put("com.gathin.tvhome", 0);
        flags.put("com.google.android.katniss", ApplicationInfo.FLAG_SYSTEM);
        flags.put("com.mitv.tvplayer", ApplicationInfo.FLAG_SYSTEM);
        flags.put("com.android.bluetooth", ApplicationInfo.FLAG_SYSTEM);
        flags.put("com.mediatek.tvinput", ApplicationInfo.FLAG_SYSTEM);
        flags.put("com.user.persistent", ApplicationInfo.FLAG_PERSISTENT);
        Set<String> running = new LinkedHashSet<>(flags.keySet());
        running.add("com.gone.app");
        List<String> stop = FreeMemory.toStop(running, flags,
                Collections.singleton("com.google.android.katniss"),
                new HashSet<>(Arrays.asList("com.gathin.tvhome", "org.smarttube.stable", "com.android.bluetooth")));
        Collections.sort(stop);
        assertEquals(Arrays.asList("com.google.android.katniss", "com.nuvio.tv"), stop);
    }

    @Test public void foregroundFromDumpsys() {
        assertEquals("com.nuvio.tv", FreeMemory.foreground(
                "    mResumedActivity: ActivityRecord{1ab2c3 u0 com.nuvio.tv/.MainActivity t42}\n"));
        assertNull(FreeMemory.foreground(""));
    }

    @Test public void accessibilityPackages() {
        Set<String> pkgs = FreeMemory.accessibilityPackages(
                "com.gathin.tvhome/.InputKeyService:com.gathin.tvhome/.HomeKeyService:flar2.homebutton/a.i");
        assertEquals(new HashSet<>(Arrays.asList("com.gathin.tvhome", "flar2.homebutton")), pkgs);
        assertTrue(FreeMemory.accessibilityPackages(null).isEmpty());
    }

    @Test public void freeMemoryIsAnActionWord() {
        assertTrue(RemoteKeys.isAction("memory"));
    }
}
