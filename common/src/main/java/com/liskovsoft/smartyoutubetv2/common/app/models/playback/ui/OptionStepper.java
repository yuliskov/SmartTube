package com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui;

/**
 * A list of values that can be changed step by step without opening a nested dialog
 */
public interface OptionStepper {
    int getCount();
    int getIndex();
    void setIndex(int index);
    /**
     * Title of the current value
     */
    CharSequence getTitle();
}
