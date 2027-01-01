package com.liskovsoft.smartyoutubetv2.tv.ui.dialogs.other;

import android.annotation.SuppressLint;
import android.content.Context;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

import androidx.preference.Preference;
import androidx.preference.PreferenceGroup;
import androidx.preference.PreferenceViewHolder;

import com.liskovsoft.sharedutils.helpers.KeyHelpers;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionStepper;

/**
 * Changes the value in place with the left/right keys (or by touching the left/right half)
 */
public class StepperPreference extends Preference {
    private static final String LTR_MARK = "\u200E"; // the arrows should match the keys in the rtl languages too
    private final OptionStepper mStepper;

    public StepperPreference(Context context, OptionStepper stepper) {
        super(context);
        mStepper = stepper;
        updateSummary();
    }

    public static boolean isStepper(View view) {
        return view != null && view.getTag() instanceof StepperPreference;
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public void onBindViewHolder(PreferenceViewHolder holder) {
        super.onBindViewHolder(holder);

        holder.itemView.setTag(this);
        holder.itemView.setOnKeyListener((view, keyCode, event) -> {
            if (!KeyHelpers.isLeftRightKey(keyCode)) {
                return false;
            }

            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                step(keyCode == KeyEvent.KEYCODE_DPAD_RIGHT);
            }

            return true;
        });

        holder.itemView.setOnTouchListener((view, event) -> {
            if (event.getAction() == MotionEvent.ACTION_UP) {
                step(event.getX() > view.getWidth() / 2f);
            }

            return true;
        });
    }

    private void step(boolean isRight) {
        setIndex(mStepper.getIndex() + (isRight ? 1 : -1));
    }

    /**
     * Switches between the values if there are only two of them
     */
    public boolean toggle() {
        if (mStepper.getCount() != 2) {
            return false;
        }

        setIndex(1 - mStepper.getIndex());
        return true;
    }

    private void setIndex(int index) {
        if (index < 0 || index >= mStepper.getCount()) {
            return;
        }

        mStepper.setIndex(index);

        // The values may depend on each other
        PreferenceGroup parent = getParent();

        for (int i = 0; parent != null && i < parent.getPreferenceCount(); i++) {
            Preference preference = parent.getPreference(i);

            if (preference instanceof StepperPreference) {
                ((StepperPreference) preference).updateSummary();
            }
        }
    }

    private void updateSummary() {
        String start = mStepper.getIndex() > 0 ? "◀  " : "";
        String end = mStepper.getIndex() < mStepper.getCount() - 1 ? "  ▶" : "";

        setSummary(LTR_MARK + start + mStepper.getTitle() + end);
    }
}
