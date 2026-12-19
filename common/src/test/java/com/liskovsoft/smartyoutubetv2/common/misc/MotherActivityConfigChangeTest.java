package com.liskovsoft.smartyoutubetv2.common.misc;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.res.Configuration;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class MotherActivityConfigChangeTest {
    @Test
    public void keyboardChangeOnly_isKeyboardOnlyChange() {
        Configuration oldConfig = new Configuration();
        oldConfig.keyboard = Configuration.KEYBOARD_NOKEYS;

        Configuration newConfig = new Configuration();
        newConfig.keyboard = Configuration.KEYBOARD_QWERTY;
        newConfig.keyboardHidden = Configuration.KEYBOARDHIDDEN_YES;
        newConfig.navigation = Configuration.NAVIGATION_DPAD;

        assertTrue(MotherActivity.isKeyboardOnlyChange(oldConfig, newConfig));
    }

    @Test
    public void keyboardChangeWithHardKeyboardHidden_isKeyboardOnlyChange() {
        Configuration oldConfig = new Configuration();
        oldConfig.keyboard = Configuration.KEYBOARD_NOKEYS;
        oldConfig.hardKeyboardHidden = Configuration.HARDKEYBOARDHIDDEN_YES;

        Configuration newConfig = new Configuration();
        newConfig.keyboard = Configuration.KEYBOARD_QWERTY;
        newConfig.hardKeyboardHidden = Configuration.HARDKEYBOARDHIDDEN_NO;

        assertTrue(MotherActivity.isKeyboardOnlyChange(oldConfig, newConfig));
    }

    @Test
    public void navigationChangeWithNavigationHidden_isKeyboardOnlyChange() {
        Configuration oldConfig = new Configuration();
        oldConfig.navigation = Configuration.NAVIGATION_NONAV;
        oldConfig.navigationHidden = Configuration.NAVIGATIONHIDDEN_YES;

        Configuration newConfig = new Configuration();
        newConfig.navigation = Configuration.NAVIGATION_DPAD;
        newConfig.navigationHidden = Configuration.NAVIGATIONHIDDEN_NO;

        assertTrue(MotherActivity.isKeyboardOnlyChange(oldConfig, newConfig));
    }

    @Test
    public void keyboardPlusOther_isNotKeyboardOnlyChange() {
        Configuration oldConfig = new Configuration();
        oldConfig.keyboard = Configuration.KEYBOARD_NOKEYS;

        Configuration newConfig = new Configuration();
        newConfig.keyboard = Configuration.KEYBOARD_QWERTY;
        newConfig.orientation = Configuration.ORIENTATION_LANDSCAPE;

        assertFalse(MotherActivity.isKeyboardOnlyChange(oldConfig, newConfig));
    }

    @Test
    public void otherOnly_isNotKeyboardOnlyChange() {
        Configuration oldConfig = new Configuration();

        Configuration newConfig = new Configuration();
        newConfig.orientation = Configuration.ORIENTATION_LANDSCAPE;

        assertFalse(MotherActivity.isKeyboardOnlyChange(oldConfig, newConfig));
    }
}
