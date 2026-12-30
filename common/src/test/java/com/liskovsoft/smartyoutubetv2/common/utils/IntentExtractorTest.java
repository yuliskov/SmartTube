package com.liskovsoft.smartyoutubetv2.common.utils;

import android.content.Intent;
import android.net.Uri;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class IntentExtractorTest {
    private Intent view(String url) {
        return new Intent(Intent.ACTION_VIEW, Uri.parse(url));
    }

    @Test
    public void assistantVqOnlyProvidesSearchText() {
        Intent intent = view("https://www.youtube.com/?command_id=test&launch=voice&vq=android%20tv%20settings");
        assertEquals("android tv settings", IntentExtractor.extractSearchText(intent));
    }

    @Test
    public void ordinarySearchQueryStillWorks() {
        Intent intent = view("https://www.youtube.com/results?search_query=android%20tv");
        assertEquals("android tv", IntentExtractor.extractSearchText(intent));
    }

    @Test
    public void assistantVideoTargetIsNotReplacedByVq() {
        Intent intent = view("https://www.youtube.com/watch?v=abcdefghijk&launch=voice&vq=android%20tv");
        assertNull(IntentExtractor.extractSearchText(intent));
        assertEquals("abcdefghijk", IntentExtractor.extractVideoId(intent));
    }

    @Test
    public void assistantVqIsUrlDecoded() {
        Intent intent = view("https://www.youtube.com/?launch=voice&vq=xin%20ch%C3%A0o");
        assertEquals("xin ch\u00e0o", IntentExtractor.extractSearchText(intent));
    }

    @Test
    public void blankVqDoesNotBecomeSearchText() {
        Intent intent = view("https://www.youtube.com/?launch=voice&vq=%20");
        assertNull(IntentExtractor.extractSearchText(intent));
    }

    @Test
    public void explicitPlaylistAndChannelTargetsTakePrecedence() {
        assertNull(IntentExtractor.extractSearchText(view("https://www.youtube.com/playlist?list=PL123&launch=voice&vq=test")));
        assertNull(IntentExtractor.extractSearchText(view("https://www.youtube.com/channel/UC123?launch=voice&vq=test")));
    }

    @Test
    public void opaqueCommandHasNoSearchTextButRemainsVoiceLaunch() {
        Intent intent = view("https://www.youtube.com/?command_id=test&launch=voice&vs=1");
        assertNull(IntentExtractor.extractSearchText(intent));
        assertTrue(IntentExtractor.isStartVoiceCommand(intent));
    }
}
