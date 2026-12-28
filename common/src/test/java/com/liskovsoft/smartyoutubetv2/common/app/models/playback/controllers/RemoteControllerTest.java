package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class RemoteControllerTest {
    @Test
    public void onlyResumeTheMatchingVideoWithinFifteenMinutes() {
        assertTrue(RemoteController.canResume("a", "a", 10_000, 100, 200));
        assertFalse(RemoteController.canResume("a", "b", 10_000, 100, 200));
        assertFalse(RemoteController.canResume("a", "a", 900_000, 100, 200));
        assertFalse(RemoteController.canResume("a", "a", -1, 100, 200));
    }

    @Test
    public void neverResumeAnInvalidOrFinishedTimeline() {
        assertFalse(RemoteController.canResume(null, null, 0, 0, 1));
        assertFalse(RemoteController.canResume("a", "a", 0, -1, 200));
        assertFalse(RemoteController.canResume("a", "a", 0, 0, 0));
        assertFalse(RemoteController.canResume("a", "a", 0, 200, 200));
    }
}
