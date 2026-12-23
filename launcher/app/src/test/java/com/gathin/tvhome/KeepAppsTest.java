package com.gathin.tvhome;

import static org.junit.Assert.assertEquals;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

public class KeepAppsTest {
    @Test
    public void theTvsChoicesAndTheThemesAreJoined() {
        assertEquals(Arrays.asList("com.a", "com.b", "com.c"),
                Arrays.asList(KeepApps.union(Arrays.asList("com.c", "com.a"), Arrays.asList("com.b", "com.a"))
                        .toArray(new String[0])));
        assertEquals(Collections.emptySet(), KeepApps.union(Collections.emptyList(), Collections.emptyList()));
    }
}
