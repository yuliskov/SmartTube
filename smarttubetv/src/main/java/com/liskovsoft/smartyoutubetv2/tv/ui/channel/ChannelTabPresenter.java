package com.liskovsoft.smartyoutubetv2.tv.ui.channel;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.core.content.ContextCompat;
import androidx.core.widget.ImageViewCompat;
import androidx.core.widget.TextViewCompat;
import androidx.leanback.widget.Presenter;

import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.smartyoutubetv2.tv.ui.common.ModernUi;

/**
 * Tab of the modern channel page: focused - accent pill, current (shown in the grid) - faint pill, other - dimmed text
 */
public class ChannelTabPresenter extends Presenter {
    public static final int TYPE_ROW = 0;
    public static final int TYPE_SEARCH = 1;
    public static final int TYPE_SORTING = 2;
    /**
     * All playlist rows of the channel in one tab, chosen from a menu
     */
    public static final int TYPE_PLAYLISTS = 3;

    public static class ChannelTab {
        public final int type;
        public final int groupId;
        public final String title;
        public final boolean isShorts;

        public ChannelTab(int type, int groupId, String title, boolean isShorts) {
            this.type = type;
            this.groupId = groupId;
            this.title = title;
            this.isShorts = isShorts;
        }

        public boolean isRow() {
            return type == TYPE_ROW;
        }
    }

    public interface CurrentTabProvider {
        boolean isCurrent(ChannelTab tab);
    }

    private final CurrentTabProvider mCurrentTabProvider;
    private final boolean mIsMenu;

    public ChannelTabPresenter(CurrentTabProvider currentTabProvider) {
        this(currentTabProvider, false);
    }

    /**
     * @param isMenu items of the playlists menu: full width, text aligned to the start
     */
    public ChannelTabPresenter(CurrentTabProvider currentTabProvider, boolean isMenu) {
        mCurrentTabProvider = currentTabProvider;
        mIsMenu = isMenu;
    }

    @Override
    public ViewHolder onCreateViewHolder(ViewGroup parent) {
        Context context = parent.getContext();
        View view = LayoutInflater.from(context).inflate(R.layout.modern_channel_tab, parent, false);
        view.setBackground(createBackground(context));

        ColorStateList textColors = createTextColors(context);
        TextView title = view.findViewById(R.id.channel_tab_title);
        title.setTextColor(textColors);
        TextViewCompat.setCompoundDrawableTintList(title, textColors);
        ImageViewCompat.setImageTintList(view.findViewById(R.id.channel_tab_icon), textColors);

        if (mIsMenu) {
            ViewGroup.LayoutParams params = view.getLayoutParams();
            params.width = ViewGroup.LayoutParams.MATCH_PARENT;
            view.setLayoutParams(params);
            FrameLayout.LayoutParams titleParams = (FrameLayout.LayoutParams) title.getLayoutParams();
            titleParams.width = ViewGroup.LayoutParams.MATCH_PARENT;
            titleParams.gravity = Gravity.CENTER_VERTICAL | Gravity.START;
            title.setLayoutParams(titleParams);
            title.setEllipsize(TextUtils.TruncateAt.END);
        }

        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(ViewHolder viewHolder, Object item) {
        ChannelTab tab = (ChannelTab) item;
        TextView title = viewHolder.view.findViewById(R.id.channel_tab_title);
        ImageView icon = viewHolder.view.findViewById(R.id.channel_tab_icon);

        if (tab.isRow() || tab.type == TYPE_PLAYLISTS) {
            title.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, tab.type == TYPE_PLAYLISTS ? R.drawable.modern_channel_ic_dropdown : 0, 0);
            title.setText(tab.title);
            title.setVisibility(View.VISIBLE);
            icon.setVisibility(View.GONE);
        } else {
            icon.setImageResource(tab.type == TYPE_SEARCH ? R.drawable.lb_ic_in_app_search : R.drawable.search_bar_settings_orb);
            icon.setContentDescription(tab.title);
            icon.setVisibility(View.VISIBLE);
            title.setVisibility(View.GONE);
        }

        viewHolder.view.setActivated(mCurrentTabProvider.isCurrent(tab));
    }

    @Override
    public void onUnbindViewHolder(ViewHolder viewHolder) {
        viewHolder.view.setActivated(false);
    }

    private static StateListDrawable createBackground(Context context) {
        float radius = context.getResources().getDimension(R.dimen.modern_channel_tab_corner_radius);

        GradientDrawable focused = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[] {ModernUi.getAccentColor(context), ModernUi.getAccentDarkColor(context)});
        focused.setCornerRadius(radius);

        GradientDrawable current = new GradientDrawable();
        current.setColor(ContextCompat.getColor(context, R.color.modern_channel_tab_current_bg));
        current.setCornerRadius(radius);

        StateListDrawable background = new StateListDrawable();
        background.setEnterFadeDuration(120);
        background.setExitFadeDuration(120);
        background.addState(new int[] {android.R.attr.state_focused}, focused);
        background.addState(new int[] {android.R.attr.state_activated}, current);
        background.addState(new int[] {}, new ColorDrawable(Color.TRANSPARENT));

        return background;
    }

    private static ColorStateList createTextColors(Context context) {
        int white = ContextCompat.getColor(context, R.color.modern_hero_text_title);

        return new ColorStateList(
                new int[][] {{android.R.attr.state_focused}, {android.R.attr.state_activated}, {}},
                new int[] {white, white, ContextCompat.getColor(context, R.color.modern_channel_tab_text)});
    }
}
