package com.liskovsoft.smartyoutubetv2.tv.ui.widgets.complexcardview;

import android.content.res.Resources;
import android.graphics.Outline;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build.VERSION;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.RelativeLayout;
import android.widget.TextView;

import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.smartyoutubetv2.tv.ui.common.ModernUi;

/**
 * Modern layout card: title drawn over the bottom of the thumbnail, badge as a rounded pill in the top corner,
 * rounded corners and an accent focus ring.
 */
final class ModernCardStyle {
    private final TextView mTitle;
    private final GradientDrawable mBadgeBackground;

    /**
     * Restyles the image part of the card. Call once, right after the view is created.
     */
    ModernCardStyle(RelativeLayout imageView, TextView badgeText, View progressContainer) {
        Resources res = imageView.getResources();

        // Title above the image/preview, below the progress bar
        View.inflate(imageView.getContext(), R.layout.modern_card_overlay, imageView);
        mTitle = imageView.findViewById(R.id.modern_card_title);
        progressContainer.bringToFront();

        // Badge: from the bottom (next to the progress) to the top end corner
        if (badgeText != null) {
            ((ViewGroup) badgeText.getParent()).removeView(badgeText);

            mBadgeBackground = new GradientDrawable();
            mBadgeBackground.setCornerRadius(res.getDimension(R.dimen.modern_card_badge_corner_radius));
            mBadgeBackground.setColor(res.getColor(R.color.modern_card_badge_bg));
            badgeText.setBackground(mBadgeBackground);

            int padH = res.getDimensionPixelSize(R.dimen.modern_card_badge_padding_horizontal);
            int padV = res.getDimensionPixelSize(R.dimen.modern_card_badge_padding_vertical);
            badgeText.setPadding(padH, padV, padH, padV);
            badgeText.setTextSize(TypedValue.COMPLEX_UNIT_PX, res.getDimension(R.dimen.modern_card_badge_text_size));
            badgeText.setTextColor(res.getColor(R.color.modern_card_title));

            int margin = res.getDimensionPixelSize(R.dimen.modern_card_badge_margin);
            RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.addRule(RelativeLayout.ALIGN_PARENT_TOP);
            // NOTE: ALIGN_PARENT_END doesn't work here: the image view is measured as wrap content
            lp.addRule(RelativeLayout.ALIGN_END, R.id.main_image);
            lp.setMargins(margin, margin, margin, margin);
            imageView.addView(badgeText, lp);
        } else {
            mBadgeBackground = null;
        }
    }

    void setTitle(CharSequence title) {
        mTitle.setText(title);
        mTitle.setVisibility(title != null && title.length() > 0 ? View.VISIBLE : View.GONE);
    }

    /**
     * @return false if the badge isn't restyled
     */
    boolean setBadgeColor(int color) {
        if (mBadgeBackground == null) {
            return false;
        }

        mBadgeBackground.setColor(color); // keep rounded corners
        return true;
    }

    void setWidth(int width) {
        ViewGroup.LayoutParams titleLp = mTitle.getLayoutParams();
        titleLp.width = width;
        mTitle.setLayoutParams(titleLp);
    }

    /**
     * Rounded corners of the whole card
     */
    static void roundCorners(View card, float cornerRadius) {
        if (VERSION.SDK_INT >= 21) {
            card.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), cornerRadius);
                }
            });
            card.setClipToOutline(true);
        }
    }

    /**
     * Rounded ring in the accent of the active color scheme.<br/>
     * BaseCardView filters focus states out of the drawable state, so a state selector won't work: set it on focus change.
     */
    static Drawable createFocusRing(View card) {
        Resources res = card.getResources();
        int width = res.getDimensionPixelSize(R.dimen.modern_card_focus_ring_width);
        GradientDrawable ring = new GradientDrawable();
        ring.setShape(GradientDrawable.RECTANGLE);
        // The stroke is centered on the inset rect: its outer corner is rounder by half the width.
        // Smaller radius: the outer edge matches the card's rounded clip (no thumbnail corner outside the ring).
        ring.setCornerRadius(Math.max(0, res.getDimension(R.dimen.modern_card_corner_radius) - width / 2f));
        ring.setStroke(width, ModernUi.getAccentColor(card.getContext()));
        return ring;
    }
}
