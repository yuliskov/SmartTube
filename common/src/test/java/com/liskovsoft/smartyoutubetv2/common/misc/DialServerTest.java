package com.liskovsoft.smartyoutubetv2.common.misc;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class DialServerTest {
    @Test
    public void musicAppIsDetectedByUserAgent() {
        assertEquals("m", DialServer.getTheme("com.google.android.apps.youtube.music/9.50.51(Linux; U; Android 17) gzip", "cl"));
        assertEquals("cl", DialServer.getTheme("com.google.android.youtube/21.13.164(Linux; U; Android 17) gzip", "cl"));
        assertEquals("m", DialServer.getTheme(null, "m"));
    }
}
