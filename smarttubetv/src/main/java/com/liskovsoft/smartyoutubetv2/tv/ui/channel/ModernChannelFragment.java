package com.liskovsoft.smartyoutubetv2.tv.ui.channel;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.KeyEvent;
import android.view.ViewTreeObserver;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.leanback.widget.ArrayObjectAdapter;
import androidx.leanback.widget.HorizontalGridView;
import androidx.leanback.widget.ItemBridgeAdapter;
import androidx.leanback.widget.OnChildViewHolderSelectedListener;
import androidx.leanback.widget.VerticalGridPresenter;
import androidx.leanback.widget.VerticalGridView;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.DecodeFormat;
import com.bumptech.glide.request.RequestOptions;
import com.liskovsoft.mediaserviceinterfaces.MediaItemService;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemMetadata;
import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.sharedutils.helpers.MessageHelpers;
import com.liskovsoft.sharedutils.rx.RxHelper;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.VideoGroup;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.ChannelPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.views.ChannelView;
import com.liskovsoft.smartyoutubetv2.common.misc.CrashRestorer;
import com.liskovsoft.smartyoutubetv2.common.prefs.MainUIData;
import com.liskovsoft.smartyoutubetv2.common.utils.SimpleEditDialog;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.smartyoutubetv2.tv.adapter.VideoGroupObjectAdapter;
import com.liskovsoft.smartyoutubetv2.tv.presenter.CustomVerticalGridPresenter;
import com.liskovsoft.smartyoutubetv2.tv.presenter.ShortsCardPresenter;
import com.liskovsoft.smartyoutubetv2.tv.presenter.VideoCardPresenter;
import com.liskovsoft.smartyoutubetv2.tv.ui.browse.video.GridFragmentHelper;
import com.liskovsoft.smartyoutubetv2.tv.ui.browse.video.HeroGridHelper;
import com.liskovsoft.smartyoutubetv2.tv.ui.channel.ChannelTabPresenter.ChannelTab;
import com.liskovsoft.smartyoutubetv2.tv.ui.common.ModernUi;
import com.liskovsoft.smartyoutubetv2.tv.ui.mod.leanback.misc.ProgressBarManager;
import com.liskovsoft.smartyoutubetv2.tv.util.ViewUtil;
import com.liskovsoft.youtubeapi.service.YouTubeServiceManager;

import io.reactivex.disposables.Disposable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.List;
import java.util.Map;

/**
 * Channel page of the modern layout (like the YouTube TV app).<br/>
 * Header: avatar, name, subscribers, Subscribe, search and sorting buttons. Tabs: one per row of the classic page.<br/>
 * The focused tab is shown below as a grid. The header hides while the grid is scrolled down.
 */
public class ModernChannelFragment extends Fragment implements ChannelView {
    private static final String YT_THUMB_MAX_RES = "https://i.ytimg.com/vi/%s/maxresdefault.jpg";
    private static final RequestOptions BACKDROP_OPTIONS = new RequestOptions()
            .dontTransform()
            .format(DecodeFormat.PREFER_RGB_565);
    private static final int NO_TAB = Integer.MIN_VALUE;
    private ChannelPresenter mChannelPresenter;
    private ProgressBarManager mProgressBarManager;
    private CrashRestorer mCrashRestorer;
    private boolean mIsFragmentCreated;
    // Video groups of the tabs, same ids as the rows of the classic page
    private final Map<Integer, VideoGroupObjectAdapter> mTabAdapters = new HashMap<>();
    private final List<VideoGroup> mPendingUpdates = new ArrayList<>();
    private ArrayObjectAdapter mTabs;
    private int mCurrentTabId = NO_TAB;
    private VideoCardPresenter mCardPresenter;
    private VideoCardPresenter mShortsPresenter;
    private Grid mVideoGrid;
    private Grid mShortsGrid;
    private Grid mCurrentGrid;
    private View mRoot;
    private View mColumn;
    private View mHeader;
    private View mBackdropArea;
    private ImageView mBackdrop;
    private ImageView mAvatar;
    private TextView mName;
    private TextView mSubscribers;
    private TextView mSubscribe;
    private ViewGroup mHeaderActions;
    private HorizontalGridView mTabsView;
    private boolean mIsCollapsed;
    // Playlist rows: one tab, chosen from a menu (in the menu order)
    private final List<ChannelTab> mPlaylists = new ArrayList<>();
    private final Set<Integer> mShortsTabIds = new HashSet<>();
    private ChannelTab mPlaylistsTab;
    private int mCurrentPlaylistId = NO_TAB;
    private ArrayObjectAdapter mMenuItems;
    private View mMenu;
    private VerticalGridView mMenuList;
    private int mCollapseDistance;
    private boolean mIsHeaderLoaded;
    private Disposable mMetadataAction;
    private Disposable mSubscribeAction;
    private String mChannelId;
    private boolean mIsSubscribed;
    private String mSearchQuery;
    private final ViewTreeObserver.OnGlobalFocusChangeListener mFocusListener = (oldFocus, newFocus) -> onFocusChanged(newFocus);

    /**
     * Grid presenter with its view. Videos and shorts need different column counts, so there are two of them.
     */
    private static class Grid {
        final VerticalGridPresenter presenter;
        final VerticalGridPresenter.ViewHolder holder;
        VideoGroupObjectAdapter adapter;

        Grid(VerticalGridPresenter presenter, VerticalGridPresenter.ViewHolder holder) {
            this.presenter = presenter;
            this.holder = holder;
        }

        VerticalGridView getGridView() {
            return holder.getGridView();
        }

        void bind(VideoGroupObjectAdapter adapter) {
            if (this.adapter != null) {
                presenter.onUnbindViewHolder(holder);
            }

            this.adapter = adapter;

            if (adapter != null) {
                presenter.onBindViewHolder(holder, adapter);
            }
        }
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(null); // Real restore takes place in the presenter

        if (getContext() == null) {
            return;
        }

        mCrashRestorer = new CrashRestorer(getContext(), savedInstanceState);
        mIsFragmentCreated = true;
        mChannelPresenter = ChannelPresenter.instance(getContext());
        mChannelPresenter.setView(this);
        mProgressBarManager = new ProgressBarManager();
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View root = inflater.inflate(R.layout.modern_channel_fragment, container, false);

        mRoot = root;
        mColumn = root.findViewById(R.id.channel_column);
        mHeader = root.findViewById(R.id.channel_header);
        mBackdropArea = root.findViewById(R.id.channel_backdrop_area);
        mBackdrop = root.findViewById(R.id.channel_backdrop);
        mAvatar = root.findViewById(R.id.channel_avatar);
        mName = root.findViewById(R.id.channel_name);
        mSubscribers = root.findViewById(R.id.channel_subscribers);
        mSubscribe = root.findViewById(R.id.channel_subscribe);
        mTabsView = root.findViewById(R.id.channel_tabs);

        mSubscribe.setOnClickListener(v -> toggleSubscribe());

        setupHeaderActions(root.findViewById(R.id.channel_header_actions));
        setupTabs();
        setupGrids(root.findViewById(R.id.channel_grid_dock));
        setupPlaylistsMenu(root);

        // The column is taller than the screen by the header height, so the grid fills the screen when the header hides
        root.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> applyColumnHeight());

        root.getViewTreeObserver().addOnGlobalFocusChangeListener(mFocusListener);

        List<VideoGroup> pending = new ArrayList<>(mPendingUpdates);
        mPendingUpdates.clear();
        for (VideoGroup group : pending) {
            update(group);
        }

        return root;
    }

    @Override
    public void onActivityCreated(@Nullable Bundle savedInstanceState) {
        super.onActivityCreated(savedInstanceState);

        if (getActivity() == null) {
            return;
        }

        // Don't move to onCreateView
        mProgressBarManager.setRootView((ViewGroup) getActivity().findViewById(android.R.id.content).getRootView());

        applyChannelInfo();
        mChannelPresenter.onViewInitialized();

        mCrashRestorer.restorePlayback();
    }

    @Override
    public void onResume() {
        super.onResume();

        if (!mIsFragmentCreated) {
            mChannelPresenter.onViewResumed();
        }

        mIsFragmentCreated = false;
    }

    @Override
    public void onDestroyView() {
        if (mRoot != null) {
            mRoot.getViewTreeObserver().removeOnGlobalFocusChangeListener(mFocusListener);
        }

        RxHelper.disposeActions(mMetadataAction);

        super.onDestroyView();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        mChannelPresenter.onViewDestroyed();
    }

    /**
     * Search and sorting: round buttons in the header, next to Subscribe (same look as the tabs)
     */
    private void setupHeaderActions(ViewGroup actions) {
        mHeaderActions = actions;
        ChannelTabPresenter presenter = new ChannelTabPresenter(tab -> false);
        int spacing = getResources().getDimensionPixelSize(R.dimen.modern_channel_tab_spacing);

        ChannelTab[] tabs = {
                new ChannelTab(ChannelTabPresenter.TYPE_SEARCH, NO_TAB, getString(R.string.modern_channel_search), false),
                new ChannelTab(ChannelTabPresenter.TYPE_SORTING, NO_TAB, getString(R.string.search_sorting), false)
        };

        for (ChannelTab tab : tabs) {
            androidx.leanback.widget.Presenter.ViewHolder holder = presenter.onCreateViewHolder(actions);
            presenter.onBindViewHolder(holder, tab);
            holder.view.setOnClickListener(v -> onTabClicked(tab));

            if (actions.getChildCount() > 0) {
                ((ViewGroup.MarginLayoutParams) holder.view.getLayoutParams()).setMarginStart(spacing);
            }

            actions.addView(holder.view);
        }
    }

    /**
     * Back from the videos: to the tabs (header shown again, grid back on top)
     */
    private boolean onGridKey(KeyEvent event) {
        int keyCode = event.getKeyCode();

        if (keyCode != KeyEvent.KEYCODE_BACK && keyCode != KeyEvent.KEYCODE_ESCAPE) {
            return false;
        }

        if (event.getAction() == KeyEvent.ACTION_UP) {
            for (int i = 0; i < mTabs.size(); i++) {
                if (isCurrentTab((ChannelTab) mTabs.get(i))) {
                    mTabsView.setSelectedPosition(i);
                    break;
                }
            }

            if (mCurrentGrid != null) {
                mCurrentGrid.getGridView().setSelectedPosition(0);
            }

            mTabsView.requestFocus();
        }

        return true;
    }

    private void setupTabs() {
        mTabs = new ArrayObjectAdapter(new ChannelTabPresenter(this::isCurrentTab));
        ItemBridgeAdapter bridgeAdapter = new ItemBridgeAdapter(mTabs) {
            @Override
            protected void onCreate(ViewHolder viewHolder) {
                viewHolder.itemView.setOnClickListener(v -> onTabClicked((ChannelTab) viewHolder.getItem()));
            }
        };
        mTabsView.setAdapter(bridgeAdapter);
        mTabsView.setHorizontalSpacing(getResources().getDimensionPixelSize(R.dimen.modern_channel_tab_spacing));
        mTabsView.setOnChildViewHolderSelectedListener(new OnChildViewHolderSelectedListener() {
            @Override
            public void onChildViewHolderSelected(RecyclerView parent, RecyclerView.ViewHolder child, int position, int subposition) {
                // Like the YouTube TV app: the focused tab is shown right away
                if (child != null && mTabsView.hasFocus()) {
                    ChannelTab tab = (ChannelTab) ((ItemBridgeAdapter.ViewHolder) child).getItem();

                    if (tab.type == ChannelTabPresenter.TYPE_PLAYLISTS) {
                        showTab(getCurrentPlaylistId());
                    } else if (tab.isRow()) {
                        showTab(tab.groupId);
                    }
                }
            }
        });
    }

    private void setupGrids(FrameLayout dock) {
        Context context = dock.getContext();
        float scale = MainUIData.instance(context).getVideoGridScale();

        mCardPresenter = new VideoCardPresenter(true);
        mShortsPresenter = new ShortsCardPresenter(true);
        mCardPresenter.setOnItemViewLongPressedListener(this::onItemLongPressed);
        mShortsPresenter.setOnItemViewLongPressedListener(this::onItemLongPressed);

        CustomVerticalGridPresenter videoPresenter = new CustomVerticalGridPresenter();
        HeroGridHelper.applyHeroGrid(videoPresenter, context); // home cards, three per row
        mVideoGrid = createGrid(dock, videoPresenter);

        CustomVerticalGridPresenter shortsPresenter = new CustomVerticalGridPresenter();
        HeroGridHelper.applyHeroGrid(shortsPresenter, context);
        shortsPresenter.setNumberOfColumns(GridFragmentHelper.getMaxColsNum(context, R.dimen.shorts_card_width, scale));
        mShortsGrid = createGrid(dock, shortsPresenter);
    }

    private Grid createGrid(FrameLayout dock, VerticalGridPresenter presenter) {
        presenter.setOnItemViewClickedListener((itemViewHolder, item, rowViewHolder, row) -> {
            if (item instanceof Video) {
                mChannelPresenter.onVideoItemClicked((Video) item);
            }
        });
        presenter.setOnItemViewSelectedListener((itemViewHolder, item, rowViewHolder, row) -> {
            if (item instanceof Video) {
                mChannelPresenter.onVideoItemSelected((Video) item);
                checkScrollEnd((Video) item);
            }
            updateCollapse();
        });

        VerticalGridPresenter.ViewHolder holder = presenter.onCreateViewHolder(dock);
        VerticalGridView gridView = holder.getGridView();
        int marginStart = getResources().getDimensionPixelSize(R.dimen.modern_hero_content_margin_start);
        gridView.setPadding(marginStart, gridView.getPaddingTop(), marginStart, 0);
        HeroGridHelper.applyRowAlignment(gridView, getResources().getDimensionPixelSize(R.dimen.modern_channel_grid_rows_top));
        gridView.setOnKeyInterceptListener(this::onGridKey);

        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT);
        dock.addView(holder.view, params);
        holder.view.setVisibility(View.GONE);

        return new Grid(presenter, holder);
    }

    private void onItemLongPressed(androidx.leanback.widget.Presenter.ViewHolder itemViewHolder, Object item) {
        if (item instanceof Video) {
            mChannelPresenter.onVideoItemLongClicked((Video) item);
        }
    }

    private void checkScrollEnd(Video item) {
        if (mCurrentGrid == null || mCurrentGrid.adapter == null) {
            return;
        }

        VideoGroupObjectAdapter adapter = mCurrentGrid.adapter;
        int size = adapter.size();
        int index = adapter.indexOf(item);
        int continueNum = mCurrentGrid == mShortsGrid ? ViewUtil.GRID_SCROLL_CONTINUE_NUM * 2 : ViewUtil.GRID_SCROLL_CONTINUE_NUM;

        if (index > (size - continueNum)) {
            mChannelPresenter.onScrollEnd((Video) adapter.get(size - 1));
        }
    }

    private void onTabClicked(ChannelTab tab) {
        if (tab.type == ChannelTabPresenter.TYPE_SEARCH) {
            SimpleEditDialog.show(getContext(), getString(R.string.modern_channel_search), mSearchQuery, query -> {
                if (TextUtils.isEmpty(query)) {
                    return false;
                }

                mSearchQuery = query;
                return mChannelPresenter.onSearchSubmit(query);
            });
        } else if (tab.type == ChannelTabPresenter.TYPE_SORTING) {
            mChannelPresenter.onSearchSettingsClicked();
        } else if (tab.type == ChannelTabPresenter.TYPE_PLAYLISTS) {
            openPlaylistsMenu();
        } else if (mCurrentGrid != null) {
            mCurrentGrid.getGridView().requestFocus();
        }
    }

    // ---------------- ChannelView ----------------

    @Override
    public void update(VideoGroup group) {
        if (mTabs == null) {
            mPendingUpdates.add(group);
            return;
        }

        int action = group.getAction();
        VideoGroupObjectAdapter existing = mTabAdapters.get(group.getId());

        if (action == VideoGroup.ACTION_REPLACE) {
            if (group.getPosition() == -1) {
                clear();
            } else {
                removeTab(group.getId());
            }
            existing = null;
        } else if (action == VideoGroup.ACTION_REMOVE) {
            if (existing != null) {
                existing.remove(group);
            }
            return;
        } else if (action == VideoGroup.ACTION_REMOVE_AUTHOR) {
            if (existing != null) {
                existing.removeAuthor(group);
            }
            return;
        } else if (action == VideoGroup.ACTION_SYNC) {
            if (existing != null) {
                existing.sync(group);
            }
            return;
        }

        if (group.isEmpty()) {
            return;
        }

        if (existing != null) {
            existing.add(group); // continuation
            return;
        }

        addTab(group);
        loadHeader(group);
    }

    @Override
    public void setPosition(int index) {
        // NOP: search and sorting results are selected when they arrive (see addTab)
    }

    @Override
    public void showProgressBar(boolean show) {
        if (show) {
            mProgressBarManager.show();
        } else {
            mProgressBarManager.hide();
        }
    }

    @Override
    public void clear() {
        if (mTabs == null) {
            return;
        }

        mTabAdapters.clear();
        mTabs.clear();
        mCurrentTabId = NO_TAB;
        mVideoGrid.bind(null);
        mShortsGrid.bind(null);
        mVideoGrid.holder.view.setVisibility(View.GONE);
        mShortsGrid.holder.view.setVisibility(View.GONE);
        mCurrentGrid = null;
        mSearchQuery = null;
        closePlaylistsMenu(false);
        mPlaylists.clear();
        mMenuItems.clear();
        mPlaylistsTab = null;
        mCurrentPlaylistId = NO_TAB;
        mShortsTabIds.clear();
        setCollapsed(false);

        // Another channel may be opened from this page
        RxHelper.disposeActions(mMetadataAction);
        mIsHeaderLoaded = false;
        mChannelId = null;
        mBackdrop.animate().cancel();
        mBackdrop.setAlpha(0f);
        mAvatar.setImageDrawable(null);
        mSubscribe.setVisibility(View.INVISIBLE);
        mHeaderActions.setVisibility(View.INVISIBLE);
        applyChannelInfo();
    }

    // ---------------- Tabs ----------------

    private void addTab(VideoGroup group) {
        int id = group.getId();
        boolean isShorts = group.isShorts();
        VideoGroupObjectAdapter adapter = new VideoGroupObjectAdapter(group, isShorts ? mShortsPresenter : mCardPresenter);
        mTabAdapters.put(id, adapter);

        if (isShorts) {
            mShortsTabIds.add(id);
        }

        mHeaderActions.setVisibility(View.VISIBLE); // search and sorting need the loaded channel

        // Search and sorting results come with the position (on top of the classic page)
        boolean isResult = group.getPosition() != -1;
        ChannelTab tab = new ChannelTab(ChannelTabPresenter.TYPE_ROW, id, getTabTitle(group, isResult), isShorts);
        int index;

        if (!isResult && isPlaylistRow(group)) {
            addPlaylist(tab, isPlaylistList(group));
            index = mTabs.indexOf(mPlaylistsTab);
            id = getCurrentPlaylistId();
        } else {
            // Row tabs first, then Playlists
            int rowsEnd = getRowTabsEnd();
            index = isResult ? Math.min(group.getPosition(), rowsEnd) : rowsEnd;
            mTabs.add(index, tab);
        }

        if (mCurrentTabId == NO_TAB || isResult) {
            showTab(id);
            mTabsView.setSelectedPosition(index);

            if (isResult && mCurrentGrid != null) {
                mCurrentGrid.getGridView().requestFocus();
            } else if (mRoot != null && mRoot.findFocus() == null) {
                mTabsView.requestFocus();
            }
        }
    }

    private String getTabTitle(VideoGroup group, boolean isResult) {
        if (!TextUtils.isEmpty(group.getTitle())) {
            return group.getTitle();
        }

        if (isResult && mSearchQuery != null) {
            return mSearchQuery;
        }

        return getString(R.string.uploads_row_name);
    }

    private void removeTab(int groupId) {
        mTabAdapters.remove(groupId);
        mShortsTabIds.remove(groupId);
        removeById(mTabs, groupId);

        if (removeById(mMenuItems, groupId)) {
            mPlaylists.remove(findById(mPlaylists, groupId));

            if (mPlaylists.isEmpty()) {
                closePlaylistsMenu(false);
                mTabs.remove(mPlaylistsTab);
                mPlaylistsTab = null;
            }
        }

        if (mCurrentPlaylistId == groupId) {
            mCurrentPlaylistId = NO_TAB;
        }

        if (mCurrentTabId == groupId) {
            mCurrentTabId = NO_TAB;
        }
    }

    private static boolean removeById(ArrayObjectAdapter adapter, int groupId) {
        for (int i = 0; i < adapter.size(); i++) {
            ChannelTab tab = (ChannelTab) adapter.get(i);
            if (tab.isRow() && tab.groupId == groupId) {
                adapter.removeItems(i, 1);
                return true;
            }
        }

        return false;
    }

    @Nullable
    private static ChannelTab findById(List<ChannelTab> tabs, int groupId) {
        for (ChannelTab tab : tabs) {
            if (tab.groupId == groupId) {
                return tab;
            }
        }

        return null;
    }

    /**
     * Index of the first tab that isn't a row (Playlists, search, sorting)
     */
    private int getRowTabsEnd() {
        for (int i = 0; i < mTabs.size(); i++) {
            if (!((ChannelTab) mTabs.get(i)).isRow()) {
                return i;
            }
        }

        return mTabs.size();
    }

    private boolean isCurrentTab(ChannelTab tab) {
        if (tab.type == ChannelTabPresenter.TYPE_PLAYLISTS) {
            return findById(mPlaylists, mCurrentTabId) != null;
        }

        return tab.isRow() && tab.groupId == mCurrentTabId;
    }

    // ---------------- Playlists ----------------

    /**
     * Every video of the row comes from one playlist (the channel's playlist shelves).<br/>
     * Shelves like "For You" or "Collaborations" have only the same params, not the playlist id.
     */
    private static boolean isPlaylistRow(VideoGroup group) {
        if (isPlaylistList(group)) {
            return true;
        }

        if (group.getSize() < 2) {
            return false;
        }

        Video first = group.get(0);
        Video second = group.get(1);

        return first.videoId != null && first.playlistId != null && first.playlistId.equals(second.playlistId);
    }

    /**
     * Row of the channel's playlists (cards open a playlist)
     */
    private static boolean isPlaylistList(VideoGroup group) {
        Video first = group.getSize() > 0 ? group.get(0) : null;
        return first != null && first.videoId == null && first.playlistId != null;
    }

    private void addPlaylist(ChannelTab tab, boolean isList) {
        if (isList) {
            // The list of all playlists goes first
            tab = new ChannelTab(ChannelTabPresenter.TYPE_ROW, tab.groupId, getString(R.string.modern_channel_all_playlists), tab.isShorts);
            mPlaylists.add(0, tab);
            mMenuItems.add(0, tab);
        } else {
            mPlaylists.add(tab);
            mMenuItems.add(tab);
        }

        if (mPlaylistsTab == null) {
            mPlaylistsTab = new ChannelTab(ChannelTabPresenter.TYPE_PLAYLISTS, NO_TAB, getString(R.string.modern_channel_playlists), false);
            mTabs.add(getRowTabsEnd(), mPlaylistsTab);
        }
    }

    /**
     * Chosen in the menu, the first one until then
     */
    private int getCurrentPlaylistId() {
        if (mCurrentPlaylistId != NO_TAB || mPlaylists.isEmpty()) {
            return mCurrentPlaylistId;
        }

        return mPlaylists.get(0).groupId;
    }

    private void setupPlaylistsMenu(View root) {
        Context context = root.getContext();
        mMenu = root.findViewById(R.id.channel_playlists_menu);
        mMenuList = root.findViewById(R.id.channel_playlists_menu_list);

        GradientDrawable background = new GradientDrawable();
        background.setColor(ContextCompat.getColor(context, R.color.modern_channel_rail_bg));
        background.setCornerRadius(getResources().getDimension(R.dimen.modern_channel_menu_corner_radius));
        background.setStroke(getResources().getDimensionPixelSize(R.dimen.modern_nav_glass_stroke_width),
                ContextCompat.getColor(context, R.color.modern_nav_panel_stroke));
        mMenu.setBackground(background);

        mMenuItems = new ArrayObjectAdapter(new ChannelTabPresenter(tab -> tab.groupId == mCurrentTabId, true));
        ItemBridgeAdapter bridgeAdapter = new ItemBridgeAdapter(mMenuItems) {
            @Override
            protected void onCreate(ViewHolder viewHolder) {
                viewHolder.itemView.setOnClickListener(v -> {
                    // Chosen: close the menu, go to the videos
                    showTab(((ChannelTab) viewHolder.getItem()).groupId);
                    closePlaylistsMenu(false);

                    if (mCurrentGrid != null) {
                        mCurrentGrid.getGridView().requestFocus();
                    }
                });
            }
        };
        mMenuList.setAdapter(bridgeAdapter);
        mMenuList.setVerticalSpacing(getResources().getDimensionPixelSize(R.dimen.modern_channel_menu_spacing));
        mMenuList.setOnChildViewHolderSelectedListener(new OnChildViewHolderSelectedListener() {
            @Override
            public void onChildViewHolderSelected(RecyclerView parent, RecyclerView.ViewHolder child, int position, int subposition) {
                // Same as the tabs: the focused playlist is shown right away
                if (child != null && mMenuList.hasFocus()) {
                    showTab(((ChannelTab) ((ItemBridgeAdapter.ViewHolder) child).getItem()).groupId);
                }
            }
        });
        mMenuList.setOnKeyInterceptListener(event -> {
            int keyCode = event.getKeyCode();

            if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) {
                if (event.getAction() == KeyEvent.ACTION_UP) {
                    closePlaylistsMenu(true);
                }
                return true;
            }

            // Keep the focus inside the menu
            int position = mMenuList.getSelectedPosition();
            return keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ||
                    (keyCode == KeyEvent.KEYCODE_DPAD_UP && position <= 0) ||
                    (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && position >= mMenuItems.size() - 1);
        });
    }

    /**
     * Drops down below the Playlists tab
     */
    private void openPlaylistsMenu() {
        int tabIndex = mTabs.indexOf(mPlaylistsTab);
        RecyclerView.ViewHolder tabHolder = tabIndex != -1 ? mTabsView.findViewHolderForAdapterPosition(tabIndex) : null;

        if (tabHolder == null || mPlaylists.isEmpty()) {
            return;
        }

        View tabView = tabHolder.itemView;
        int[] rootLocation = new int[2];
        int[] tabLocation = new int[2];
        mRoot.getLocationInWindow(rootLocation);
        tabView.getLocationInWindow(tabLocation);

        int margin = getResources().getDimensionPixelSize(R.dimen.modern_channel_menu_margin);
        int padding = mMenu.getPaddingTop() + mMenu.getPaddingBottom();
        int itemHeight = getResources().getDimensionPixelSize(R.dimen.modern_channel_tab_height);
        int spacing = getResources().getDimensionPixelSize(R.dimen.modern_channel_menu_spacing);
        int menuWidth = getResources().getDimensionPixelSize(R.dimen.modern_channel_menu_width);
        int top = tabLocation[1] - rootLocation[1] + tabView.getHeight() + margin;
        int left = Math.min(tabLocation[0] - rootLocation[0], mRoot.getWidth() - menuWidth - margin);
        int count = mMenuItems.size();
        int listHeight = Math.min(count * itemHeight + (count - 1) * spacing, mRoot.getHeight() - top - margin - padding);

        ViewGroup.LayoutParams listParams = mMenuList.getLayoutParams();
        listParams.height = listHeight;
        mMenuList.setLayoutParams(listParams);

        FrameLayout.LayoutParams menuParams = (FrameLayout.LayoutParams) mMenu.getLayoutParams();
        menuParams.leftMargin = Math.max(margin, left);
        menuParams.topMargin = top;
        mMenu.setLayoutParams(menuParams);

        ChannelTab current = findById(mPlaylists, getCurrentPlaylistId());
        mMenuList.setSelectedPosition(Math.max(0, mMenuItems.indexOf(current)));

        mMenu.setVisibility(View.VISIBLE);
        mMenu.setAlpha(0f);
        mMenu.setTranslationY(-margin);
        mMenu.animate().alpha(1f).translationY(0).setStartDelay(0)
                .setDuration(getResources().getInteger(R.integer.modern_channel_collapse_duration))
                .setInterpolator(new DecelerateInterpolator()).start();
        mMenuList.requestFocus();
    }

    /**
     * @param focusTab back to the Playlists tab (Back key)
     */
    private void closePlaylistsMenu(boolean focusTab) {
        if (mMenu == null || mMenu.getVisibility() != View.VISIBLE) {
            return;
        }

        // The last shown playlist stays chosen
        if (findById(mPlaylists, mCurrentTabId) != null) {
            mCurrentPlaylistId = mCurrentTabId;
        }

        mMenu.animate().cancel();
        mMenu.setVisibility(View.GONE);

        if (focusTab) {
            int tabIndex = mTabs.indexOf(mPlaylistsTab);
            if (tabIndex != -1) {
                mTabsView.setSelectedPosition(tabIndex);
            }
            mTabsView.requestFocus();
        }
    }

    private void showTab(int groupId) {
        VideoGroupObjectAdapter adapter = mTabAdapters.get(groupId);

        if (adapter == null || groupId == mCurrentTabId) {
            return;
        }

        mCurrentTabId = groupId;
        Grid grid = mShortsTabIds.contains(groupId) ? mShortsGrid : mVideoGrid;
        Grid other = grid == mVideoGrid ? mShortsGrid : mVideoGrid;

        other.bind(null);
        other.holder.view.setVisibility(View.GONE);
        grid.bind(adapter);
        grid.holder.view.setVisibility(View.VISIBLE);
        mCurrentGrid = grid;

        updateTabStates();
    }

    private void updateTabStates() {
        for (int i = 0; i < mTabsView.getChildCount(); i++) {
            View child = mTabsView.getChildAt(i);
            ItemBridgeAdapter.ViewHolder holder = (ItemBridgeAdapter.ViewHolder) mTabsView.getChildViewHolder(child);
            ChannelTab tab = (ChannelTab) holder.getItem();
            child.setActivated(isCurrentTab(tab));
        }

        // Playlists menu: the shown playlist
        for (int i = 0; i < mMenuList.getChildCount(); i++) {
            View child = mMenuList.getChildAt(i);
            ItemBridgeAdapter.ViewHolder holder = (ItemBridgeAdapter.ViewHolder) mMenuList.getChildViewHolder(child);
            child.setActivated(((ChannelTab) holder.getItem()).groupId == mCurrentTabId);
        }
    }

    // ---------------- Header ----------------

    /**
     * What is known before the channel's videos are loaded
     */
    private void applyChannelInfo() {
        Video channel = mChannelPresenter.getChannel();
        String name = null;
        String subscribers = null;

        if (channel != null) {
            name = channel.isChannel() ? Helpers.firstNonNull(channel.getTitle(), channel.getAuthor()) : channel.getAuthor();
            subscribers = channel.subscriberCount;

            if (channel.isChannel() && channel.cardImageUrl != null) {
                loadAvatar(channel.cardImageUrl);
            }
        } else if (Helpers.startsWith(mChannelPresenter.getChannelId(), "@")) {
            name = mChannelPresenter.getChannelId();
        }

        mName.setText(name);
        setTextOrHide(mSubscribers, subscribers);
    }

    /**
     * Channel info from the metadata of its first video (the channel API has no header)
     */
    private void loadHeader(VideoGroup group) {
        if (mIsHeaderLoaded) {
            return;
        }

        Video first = null;

        for (Video video : group.getVideos()) {
            if (video.hasVideo()) {
                first = video;
                break;
            }
        }

        if (first == null) {
            return;
        }

        mIsHeaderLoaded = true;
        loadBackdrop(first);

        MediaItemService service = YouTubeServiceManager.instance().getMediaItemService();
        mMetadataAction = service.getMetadataObserve(first.videoId).subscribe(
                this::applyMetadata,
                error -> {
                    // Subscribe still works with the id known from the presenter
                    mIsSubscribed = false;
                    showSubscribeButton();
                });
    }

    private void applyMetadata(MediaItemMetadata metadata) {
        if (getContext() == null) {
            return;
        }

        if (metadata.getAuthor() != null) {
            mName.setText(metadata.getAuthor());
        }

        if (metadata.getSubscriberCount() != null) {
            setTextOrHide(mSubscribers, metadata.getSubscriberCount());
        }

        if (metadata.getAuthorImageUrl() != null) {
            loadAvatar(metadata.getAuthorImageUrl());
        }

        mChannelId = metadata.getChannelId();
        mIsSubscribed = metadata.isSubscribed();

        // Opened by a handle link (@name): search and sorting need the real id
        if (mChannelId != null && mChannelPresenter.getChannel() == null && Helpers.startsWith(mChannelPresenter.getChannelId(), "@")) {
            mChannelPresenter.setChannelId(mChannelId);
        }
        showSubscribeButton();
    }

    private void loadAvatar(String url) {
        Glide.with(mAvatar)
                .load(url)
                .apply(ViewUtil.glideOptions().circleCrop())
                .into(mAvatar);
    }

    private void loadBackdrop(Video video) {
        String url = String.format(YT_THUMB_MAX_RES, video.videoId);

        Glide.with(mBackdrop)
                .load(url)
                .apply(BACKDROP_OPTIONS)
                .error(Glide.with(mBackdrop).load(video.getCardImageUrl()).apply(BACKDROP_OPTIONS))
                .into(new com.bumptech.glide.request.target.DrawableImageViewTarget(mBackdrop) {
                    @Override
                    public void onResourceReady(@NonNull Drawable resource, @Nullable com.bumptech.glide.request.transition.Transition<? super Drawable> transition) {
                        super.onResourceReady(resource, transition);
                        mBackdrop.animate().alpha(1f).setStartDelay(0)
                                .setDuration(getResources().getInteger(R.integer.modern_hero_fade_duration)).start();
                    }
                });
    }

    private void showSubscribeButton() {
        Context context = getContext();

        if (context == null) {
            return;
        }

        float radius = context.getResources().getDimension(R.dimen.modern_channel_tab_corner_radius);
        int white = ContextCompat.getColor(context, R.color.modern_hero_text_title);

        GradientDrawable focused = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[] {ModernUi.getAccentColor(context), ModernUi.getAccentDarkColor(context)});
        focused.setCornerRadius(radius);

        // Like YouTube: white button to subscribe, faint one when already subscribed
        GradientDrawable normal = new GradientDrawable();
        normal.setColor(ContextCompat.getColor(context, mIsSubscribed ? R.color.modern_channel_subscribed_bg : R.color.modern_channel_subscribe_bg));
        normal.setCornerRadius(radius);

        StateListDrawable background = new StateListDrawable();
        background.setEnterFadeDuration(120);
        background.setExitFadeDuration(120);
        background.addState(new int[] {android.R.attr.state_focused}, focused);
        background.addState(new int[] {}, normal);

        mSubscribe.setBackground(background);
        background.jumpToCurrentState(); // the view may be hidden: the fade in wouldn't run
        mSubscribe.setTextColor(new ColorStateList(
                new int[][] {{android.R.attr.state_focused}, {}},
                new int[] {white, mIsSubscribed ? white : ContextCompat.getColor(context, R.color.modern_channel_subscribe_text)}));
        mSubscribe.setText(mIsSubscribed ? R.string.subscribed_to_channel : R.string.action_subscribe);
        mSubscribe.setVisibility(View.VISIBLE);
    }

    private void toggleSubscribe() {
        String channelId = mChannelId != null ? mChannelId : mChannelPresenter.getChannelId();

        if (channelId == null || Helpers.startsWith(channelId, "@")) {
            MessageHelpers.showMessage(getContext(), R.string.wait_data_loading);
            return;
        }

        MediaItemService service = YouTubeServiceManager.instance().getMediaItemService();
        RxHelper.disposeActions(mSubscribeAction);
        mSubscribeAction = RxHelper.execute(mIsSubscribed ? service.unsubscribeObserve(channelId) : service.subscribeObserve(channelId));

        mIsSubscribed = !mIsSubscribed;
        showSubscribeButton();
        MessageHelpers.showMessage(getContext(), mIsSubscribed ? R.string.subscribed_to_channel : R.string.unsubscribed_from_channel);
    }

    // ---------------- Collapsing header ----------------

    private void applyColumnHeight() {
        if (mRoot == null || mTabsView == null) {
            return;
        }

        int collapsedTop = getResources().getDimensionPixelSize(R.dimen.modern_channel_tabs_collapsed_top);
        int distance = Math.max(0, mTabsView.getTop() - collapsedTop);
        int height = mRoot.getHeight() + distance;
        ViewGroup.LayoutParams params = mColumn.getLayoutParams();

        if (distance == mCollapseDistance && params.height == height) {
            return;
        }

        mCollapseDistance = distance;
        params.height = height;
        mColumn.setLayoutParams(params);

        if (mIsCollapsed) {
            mColumn.setTranslationY(-distance);
            mBackdropArea.setTranslationY(-distance);
        }
    }

    private void onFocusChanged(View newFocus) {
        // Focus left the playlists menu some other way (e.g. touch): close it
        if (mMenu != null && mMenu.getVisibility() == View.VISIBLE && !isInside(newFocus, mMenu)) {
            closePlaylistsMenu(false);
        }

        updateCollapse();
    }

    private static boolean isInside(@Nullable View view, View parent) {
        while (view != null) {
            if (view == parent) {
                return true;
            }
            view = view.getParent() instanceof View ? (View) view.getParent() : null;
        }

        return false;
    }

    /**
     * Header hides while the grid is focused below its first row
     */
    private void updateCollapse() {
        if (mCurrentGrid == null || mTabs == null) {
            return;
        }

        VerticalGridView gridView = mCurrentGrid.getGridView();
        int columns = mCurrentGrid.presenter.getNumberOfColumns();
        boolean collapse = gridView.hasFocus() && gridView.getSelectedPosition() >= columns;

        setCollapsed(collapse);
    }

    private void setCollapsed(boolean collapse) {
        if (mIsCollapsed == collapse || mColumn == null) {
            return;
        }

        mIsCollapsed = collapse;
        int duration = getResources().getInteger(R.integer.modern_channel_collapse_duration);
        float translation = collapse ? -mCollapseDistance : 0;

        mColumn.animate().translationY(translation).setStartDelay(0).setDuration(duration).setInterpolator(new DecelerateInterpolator()).start();
        mBackdropArea.animate().translationY(translation).setStartDelay(0).setDuration(duration).setInterpolator(new DecelerateInterpolator()).start();
        mHeader.animate().alpha(collapse ? 0f : 1f).setStartDelay(0).setDuration(duration).start();
    }

    private static void setTextOrHide(TextView view, CharSequence text) {
        view.setText(text);
        view.setVisibility(TextUtils.isEmpty(text) ? View.GONE : View.VISIBLE);
    }
}
