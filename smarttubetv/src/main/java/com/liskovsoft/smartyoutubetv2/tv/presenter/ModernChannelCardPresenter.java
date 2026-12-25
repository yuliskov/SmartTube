package com.liskovsoft.smartyoutubetv2.tv.presenter;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.Build.VERSION;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.core.content.ContextCompat;
import com.bumptech.glide.Glide;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.prefs.MainUIData;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.smartyoutubetv2.tv.presenter.base.LongClickPresenter;
import com.liskovsoft.smartyoutubetv2.tv.ui.common.ModernUi;
import com.liskovsoft.smartyoutubetv2.tv.util.ViewUtil;

/**
 * Modern layout: round avatar item of the channel rail (see {@link com.liskovsoft.smartyoutubetv2.tv.ui.widgets.ChannelRailView})
 */
public class ModernChannelCardPresenter extends LongClickPresenter {
    @Override
    public ViewHolder onCreateViewHolder(ViewGroup parent) {
        Context context = parent.getContext();

        @SuppressLint("InflateParams")
        View container = LayoutInflater.from(context).inflate(R.layout.modern_channel_card, null);
        // Inflated without a parent: the size from the layout is lost
        container.setLayoutParams(new ViewGroup.LayoutParams(
                context.getResources().getDimensionPixelSize(R.dimen.modern_channel_item_width),
                context.getResources().getDimensionPixelSize(R.dimen.modern_channel_item_height)));

        ImageView imageView = container.findViewById(R.id.channel_image);
        if (VERSION.SDK_INT >= 21) {
            imageView.setClipToOutline(true); // circle of the background
        }

        // Accent dot: channel has new videos
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(ModernUi.getAccentColor(context));
        dot.setStroke(context.getResources().getDimensionPixelSize(R.dimen.modern_channel_new_dot_stroke),
                ContextCompat.getColor(context, R.color.modern_channel_new_dot_stroke));
        container.findViewById(R.id.channel_new_dot).setBackground(dot);

        TextView textView = container.findViewById(R.id.channel_title);
        int focusedColor = ContextCompat.getColor(context, R.color.modern_nav_item_text_focused);
        int normalColor = ContextCompat.getColor(context, R.color.modern_nav_item_text_normal);
        MainUIData mainUIData = MainUIData.instance(context);
        boolean autoScrollEnabled = mainUIData.isCardTextAutoScrollEnabled();
        if (autoScrollEnabled) {
            ViewUtil.setTextScrollSpeed(textView, mainUIData.getCardTextScrollSpeed());
        }

        container.setOnFocusChangeListener((v, hasFocus) -> {
            textView.setTextColor(hasFocus ? focusedColor : normalColor);

            if (!autoScrollEnabled) {
                return;
            }

            if (hasFocus) {
                ViewUtil.enableMarquee(textView);
            } else {
                ViewUtil.disableMarquee(textView);
            }
        });

        return new ViewHolder(container);
    }

    @Override
    public void onBindViewHolder(ViewHolder viewHolder, Object item) {
        super.onBindViewHolder(viewHolder, item);

        Video video = (Video) item;

        TextView textView = viewHolder.view.findViewById(R.id.channel_title);
        textView.setText(video.getTitle());

        viewHolder.view.findViewById(R.id.channel_new_dot).setVisibility(video.hasNewContent ? View.VISIBLE : View.GONE);

        ImageView imageView = viewHolder.view.findViewById(R.id.channel_image);

        Glide.with(viewHolder.view.getContext())
                .load(video.cardImageUrl)
                .apply(ViewUtil.glideOptions())
                .into(imageView);
    }

    @Override
    public void onUnbindViewHolder(ViewHolder viewHolder) {
        // Remove references to images so that the garbage collector can free up memory.
        ImageView imageView = viewHolder.view.findViewById(R.id.channel_image);
        imageView.setImageDrawable(null);
    }
}
