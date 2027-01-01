package com.liskovsoft.smartyoutubetv2.tv.presenter;

import android.app.Application;
import android.content.Context;
import android.util.Pair;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.liskovsoft.smartyoutubetv2.common.prefs.MainUIData;
import com.liskovsoft.smartyoutubetv2.common.utils.Utils;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.smartyoutubetv2.tv.ui.browse.video.GridFragmentHelper;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = Application.class, qualifiers = "w960dp-h540dp-land-xhdpi")
public class VideoCardPresenterTest {
    @After
    public void tearDown() {
        Utils.sHandler.removeCallbacksAndMessages(null);
        ReflectionHelpers.setStaticField(MainUIData.class, "sInstance", null);
        ReflectionHelpers.callStaticMethod(GridFragmentHelper.class, "invalidate");
    }

    @Test
    public void cardSizeScalesThumbnailsAndTextTogether() {
        Context context = new ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.App_Theme_Leanback_Browse);
        MainUIData settings = MainUIData.instance(context);
        assertEquals(MainUIData.CARD_SIZE_MEDIUM, settings.getCardSize());
        Pair<Integer, Integer> medium = checkCard(context, 4, 1.0f);

        settings.setCardSize(MainUIData.CARD_SIZE_SMALL);
        Pair<Integer, Integer> small = checkCard(context, 5, 0.75f);
        assertTrue(small.first < medium.first && small.second < medium.second);

        settings.setCardSize(MainUIData.CARD_SIZE_LARGE);
        Pair<Integer, Integer> large = checkCard(context, 3, 1.25f);
        assertTrue(large.first > medium.first && large.second > medium.second);

        settings.onProfileChanged();
        assertEquals(medium, checkCard(context, 4, 1.0f));
    }

    @Test
    public void presetsStayWithinTheSupportedGridRange() {
        Context context = RuntimeEnvironment.getApplication();
        MainUIData settings = MainUIData.instance(context);
        settings.setVideoGridScaleSetting(1.5f);
        settings.setCardSize(MainUIData.CARD_SIZE_LARGE);
        assertEquals(4, GridFragmentHelper.getMaxColsNum(context, R.dimen.shorts_card_width,
                settings.getVideoGridScale()));

        settings.setUIScale(1.25f);
        assertEquals(1.5f, settings.getVideoGridScale(), 0.001f);
        settings.setVideoGridScaleSetting(1.1f);
        assertEquals(1.2f, settings.getVideoGridScale(), 0.001f);

        settings.setVideoGridScaleSetting(0.5f);
        settings.setCardSize(MainUIData.CARD_SIZE_SMALL);
        assertEquals(0.5f, settings.getVideoGridScale(), 0.001f);
    }

    @Test
    public void returningToMediumRestoresTheCustomGridScale() {
        MainUIData settings = MainUIData.instance(RuntimeEnvironment.getApplication());
        settings.setVideoGridScaleSetting(1.2f);
        settings.setCardSize(MainUIData.CARD_SIZE_SMALL);
        assertEquals(1.2f, settings.getVideoGridScaleSetting(), 0.001f);
        assertEquals(0.9f, settings.getVideoGridScale(), 0.001f);

        settings.setCardSize(MainUIData.CARD_SIZE_MEDIUM);
        assertEquals(1.2f, settings.getVideoGridScale(), 0.001f);
    }

    private Pair<Integer, Integer> checkCard(Context context, int columns, float scale) {
        VideoCardPresenter presenter = new VideoCardPresenter();
        View card = presenter.onCreateViewHolder(new FrameLayout(context)).view;
        TextView title = card.findViewById(R.id.title_text);
        TextView content = card.findViewById(R.id.content_text);
        assertEquals(context.getResources().getDimension(R.dimen.lb_basic_card_title_text_size) * scale,
                title.getTextSize(), 0.01f);
        assertEquals(context.getResources().getDimension(R.dimen.lb_basic_card_content_text_size) * scale,
                content.getTextSize(), 0.01f);
        float gridScale = MainUIData.instance(context).getVideoGridScale();
        assertEquals(columns, GridFragmentHelper.getMaxColsNum(context, R.dimen.card_width, gridScale));
        return presenter.getCardDimensPx(context);
    }
}
