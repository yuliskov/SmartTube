package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class CommentsTranslatorTest {
    @Test
    public void parseResponse_joinsSentences() {
        String response = "{\"sentences\":[{\"trans\":\"Ciao \"},{\"trans\":\"mondo\"}],\"src\":\"en\"}";

        assertEquals("Ciao mondo", CommentsTranslator.parseResponse(response, "Hello world", "it"));
    }

    @Test
    public void parseResponse_sameLanguageKeepsOriginal() {
        String response = "{\"sentences\":[{\"trans\":\"Ciao mondo\"}],\"src\":\"it\"}";

        assertEquals("Ciao mondo!", CommentsTranslator.parseResponse(response, "Ciao mondo!", "it"));
    }

    @Test
    public void parseResponse_malformedReturnsNull() {
        assertNull(CommentsTranslator.parseResponse("not json", "Hello", "it"));
        assertNull(CommentsTranslator.parseResponse("{\"src\":\"en\"}", "Hello", "it"));
        assertNull(CommentsTranslator.parseResponse(
                "{\"sentences\":[{\"trans\":\"\"}],\"src\":\"en\"}", "Hello", "it"));
    }

    @Test
    public void shouldTranslate_skipsEmptyAndNonLetterText() {
        assertFalse(CommentsTranslator.shouldTranslate(null));
        assertFalse(CommentsTranslator.shouldTranslate(""));
        assertFalse(CommentsTranslator.shouldTranslate("   "));
        assertFalse(CommentsTranslator.shouldTranslate("123 !!! 👍👍"));
        assertTrue(CommentsTranslator.shouldTranslate("Hello!"));
        assertTrue(CommentsTranslator.shouldTranslate("123 ciao"));
    }

    @Test
    public void normalizeLanguage_handlesRegionsAndChinese() {
        assertEquals("it", CommentsTranslator.normalizeLanguage("it-IT"));
        assertEquals("en", CommentsTranslator.normalizeLanguage("en_US"));
        assertEquals("zh-CN", CommentsTranslator.normalizeLanguage("zh"));
        assertEquals("zh-TW", CommentsTranslator.normalizeLanguage("zh-TW"));
        assertEquals("", CommentsTranslator.normalizeLanguage(null));
    }

    @Test
    public void buildUrl_encodesTextAndTarget() throws Exception {
        String url = CommentsTranslator.buildUrl("ciao mondo & co", "en");

        assertTrue(url.startsWith("https://translate.googleapis.com/translate_a/single?client=gtx"));
        assertTrue(url.contains("tl=en"));
        assertTrue(url.contains("q=ciao+mondo+%26+co"));
    }
}
