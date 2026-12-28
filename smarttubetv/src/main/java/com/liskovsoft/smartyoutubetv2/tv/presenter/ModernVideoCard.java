package com.liskovsoft.smartyoutubetv2.tv.presenter;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.util.Pair;
import android.view.ContextThemeWrapper;
import androidx.core.content.ContextCompat;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.prefs.MainUIData;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.smartyoutubetv2.tv.ui.browse.video.GridFragmentHelper;
import com.liskovsoft.smartyoutubetv2.tv.ui.widgets.complexcardview.ComplexImageCardView;

/**
 * Modern layout video card: image only, title over the thumbnail, rounded corners and focus ring
 * (see {@link com.liskovsoft.smartyoutubetv2.tv.ui.common.ModernUi})
 */
final class ModernVideoCard {
    private Context mCardContext;

    /**
     * ImageOnly card style through the theme (no text area under the image)
     */
    Context getCardContext(Context context) {
        // One wrapper per activity (creating one per card is expensive)
        if (mCardContext == null || ((ContextThemeWrapper) mCardContext).getBaseContext() != context) {
            mCardContext = new ContextThemeWrapper(context, R.style.ModernCardTheme);
        }

        return mCardContext;
    }

    void applyStyle(ComplexImageCardView cardView) {
        cardView.enableModernStyle(cardView.getResources().getDimension(R.dimen.modern_card_corner_radius));
    }

    int getBadgeColor(Context context, Video video) {
        boolean isHighlighted = video.hasNewContent || video.isLive || video.isUpcoming;
        return ContextCompat.getColor(context, isHighlighted ? R.color.modern_card_badge_live_bg : R.color.modern_card_badge_bg);
    }

    Pair<Integer, Integer> getCardDimensPx(Context context) {
        return GridFragmentHelper.getCardDimensPx(context, R.dimen.modern_card_width, R.dimen.modern_card_height,
                MainUIData.instance(context).getVideoGridScale());
    }

    /**
     * Card context is wrapped (card theme). Glide and the destroyed check need the activity.
     */
    static Context unwrap(Context context) {
        Context result = context;

        while (!(result instanceof Activity) && result instanceof ContextWrapper && ((ContextWrapper) result).getBaseContext() != null) {
            result = ((ContextWrapper) result).getBaseContext();
        }

        return result instanceof Activity ? result : context;
    }
}
