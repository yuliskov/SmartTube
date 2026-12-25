package com.liskovsoft.smartyoutubetv2.tv.ui.search.tags;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.animation.DecelerateInterpolator;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.leanback.app.RowsSupportFragment;
import androidx.leanback.widget.ArrayObjectAdapter;
import androidx.leanback.widget.ClassPresenterSelector;
import androidx.leanback.widget.HeaderItem;
import androidx.leanback.widget.ItemBridgeAdapter;
import androidx.leanback.widget.ListRow;
import androidx.leanback.widget.VerticalGridView;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.VideoGroup;
import com.liskovsoft.smartyoutubetv2.common.app.models.search.MediaServiceSearchTagProvider;
import com.liskovsoft.smartyoutubetv2.common.app.models.search.SearchTagsProvider;
import com.liskovsoft.smartyoutubetv2.common.app.models.search.vineyard.Tag;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.SearchPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.views.SearchView;
import com.liskovsoft.smartyoutubetv2.common.misc.CrashRestorer;
import com.liskovsoft.smartyoutubetv2.common.prefs.SearchData;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.smartyoutubetv2.tv.adapter.VideoGroupObjectAdapter;
import com.liskovsoft.smartyoutubetv2.tv.presenter.CustomListRowPresenter;
import com.liskovsoft.smartyoutubetv2.tv.presenter.ShortsCardPresenter;
import com.liskovsoft.smartyoutubetv2.tv.presenter.VideoCardPresenter;
import com.liskovsoft.smartyoutubetv2.tv.ui.browse.video.HeroGridHelper;
import com.liskovsoft.smartyoutubetv2.tv.ui.channel.ChannelTabPresenter;
import com.liskovsoft.smartyoutubetv2.tv.ui.channel.ChannelTabPresenter.ChannelTab;
import com.liskovsoft.smartyoutubetv2.tv.ui.common.LeanbackActivity;
import com.liskovsoft.smartyoutubetv2.tv.ui.mod.leanback.misc.ProgressBarManager;
import com.liskovsoft.smartyoutubetv2.tv.util.ViewUtil;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Search page of the modern layout (like the YouTube TV app).<br/>
 * Query on top, suggestions (history and YouTube's suggestions) left of an on-screen keyboard, result rows below.<br/>
 * The panel slides up while the results are focused. Back from the results returns to the keyboard.
 */
public class ModernSearchFragment extends Fragment implements SearchView {
    private static final int SUGGESTIONS_DELAY_MS = 250;
    private SearchPresenter mSearchPresenter;
    private SearchData mSearchData;
    private ProgressBarManager mProgressBarManager;
    private CrashRestorer mCrashRestorer;
    private boolean mIsFragmentCreated;
    private SearchTagsProvider mTagsProvider;
    private final StringBuilder mQuery = new StringBuilder();
    private String mSearchedQuery;
    private boolean mFocusResultsPending;
    private VideoCardPresenter mCardPresenter;
    private ShortsCardPresenter mShortsPresenter;
    private final Map<Integer, VideoGroupObjectAdapter> mGroupAdapters = new HashMap<>();
    private ArrayObjectAdapter mRowsAdapter;
    private RowsSupportFragment mRowsFragment;
    private ArrayObjectAdapter mSuggestions;
    private final List<Tag> mSuggestionTags = new ArrayList<>();
    private View mRoot;
    private View mColumn;
    private View mPanel;
    private View mResults;
    private TextView mQueryView;
    private ModernSearchKeyboard mKeyboard;
    private VerticalGridView mSuggestionsView;
    private View mLastPanelFocus;
    private boolean mIsCollapsed;
    private ModernVoiceInput mVoiceInput;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final Runnable mLoadSuggestions = this::loadSuggestions;
    private final ViewTreeObserver.OnGlobalFocusChangeListener mFocusListener = (oldFocus, newFocus) -> onFocusChanged(newFocus);

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(null); // Real restore takes place in the presenter

        if (getContext() == null) {
            return;
        }

        mCrashRestorer = new CrashRestorer(getContext(), savedInstanceState);
        mIsFragmentCreated = true;
        mSearchPresenter = SearchPresenter.instance(getContext());
        mSearchPresenter.setView(this);
        mSearchData = SearchData.instance(getContext());
        mProgressBarManager = new ProgressBarManager();
        mVoiceInput = new ModernVoiceInput(this, new ModernVoiceInput.Callback() {
            @Override
            public void onListening(boolean listening) {
                if (mQueryView != null) {
                    mQueryView.setHint(listening ? R.string.modern_search_listening : R.string.action_search);
                }
            }

            @Override
            public void onPartialText(String text) {
                setQuery(text);
            }

            @Override
            public void onText(String text) {
                setQuery(text);
                submit();
            }
        });
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View root = inflater.inflate(R.layout.modern_search_fragment, container, false);

        mRoot = root;
        mColumn = root.findViewById(R.id.search_column);
        mPanel = root.findViewById(R.id.search_panel);
        mResults = root.findViewById(R.id.search_results);
        mQueryView = root.findViewById(R.id.search_query);
        mKeyboard = root.findViewById(R.id.search_keyboard);
        mSuggestionsView = root.findViewById(R.id.search_suggestions);

        setupKeyboard();
        setupSuggestions();

        // Results are as tall as the screen: they fill it when the panel slides up
        root.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            ViewGroup.LayoutParams params = mResults.getLayoutParams();

            if (params.height != bottom - top) {
                params.height = bottom - top;
                mResults.setLayoutParams(params);
            }
        });

        root.getViewTreeObserver().addOnGlobalFocusChangeListener(mFocusListener);

        return root;
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        setupResults();
    }

    @Override
    public void onActivityCreated(@Nullable Bundle savedInstanceState) {
        super.onActivityCreated(savedInstanceState);

        if (getActivity() == null) {
            return;
        }

        // Don't move to onCreateView
        mProgressBarManager.setRootView((ViewGroup) getActivity().findViewById(android.R.id.content).getRootView());

        mSearchPresenter.onViewInitialized();

        mCrashRestorer.restorePlayback();
    }

    @Override
    public void onResume() {
        super.onResume();

        if (!mIsFragmentCreated) {
            mSearchPresenter.onViewResumed();
        }

        mIsFragmentCreated = false;
    }

    @Override
    public void onPause() {
        super.onPause();
        mVoiceInput.stop();
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);

        // Called when the activity is paused
        mCrashRestorer.persistVideo(outState, mSearchPresenter.getCurrentVideo());
    }

    @Override
    public void onDestroyView() {
        if (mRoot != null) {
            mRoot.getViewTreeObserver().removeOnGlobalFocusChangeListener(mFocusListener);
        }

        mHandler.removeCallbacksAndMessages(null);
        mVoiceInput.destroy();

        super.onDestroyView();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        mSearchPresenter.onViewDestroyed();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        mVoiceInput.onRequestPermissionsResult(requestCode, grantResults);
    }

    public void onFinish() {
        mSearchPresenter.onFinish();
    }

    // ---------------- Setup ----------------

    private void setupKeyboard() {
        mKeyboard.setVoiceEnabled(ModernVoiceInput.isAvailable(getContext()));
        mKeyboard.setListener(new ModernSearchKeyboard.Listener() {
            @Override
            public void onText(String text) {
                mQuery.append(text);
                onQueryChanged();
            }

            @Override
            public void onDelete() {
                if (mQuery.length() > 0) {
                    mQuery.setLength(mQuery.length() - 1);
                    onQueryChanged();
                }
            }

            @Override
            public void onClear() {
                mQuery.setLength(0);
                onQueryChanged();
            }

            @Override
            public void onSearch() {
                submit();
            }

            @Override
            public void onVoice() {
                mVoiceInput.start();
            }

            @Override
            public void onSettings() {
                mSearchPresenter.onSearchSettingsClicked();
            }
        });
    }

    private void setupSuggestions() {
        mSuggestions = new ArrayObjectAdapter(new ChannelTabPresenter(tab -> false, true));
        ItemBridgeAdapter bridgeAdapter = new ItemBridgeAdapter(mSuggestions) {
            @Override
            protected void onCreate(ViewHolder viewHolder) {
                viewHolder.itemView.setOnClickListener(v -> {
                    Tag tag = getTag(viewHolder);

                    if (tag != null) {
                        setQuery(tag.tag);
                        submit();
                    }
                });
                // History item: remove it, clear the history
                viewHolder.itemView.setOnLongClickListener(v -> {
                    Tag tag = getTag(viewHolder);

                    if (tag != null) {
                        mSearchPresenter.onTagLongClicked(tag);
                    }
                    return true;
                });
            }
        };
        mSuggestionsView.setAdapter(bridgeAdapter);
        mSuggestionsView.setVerticalSpacing(getResources().getDimensionPixelSize(R.dimen.modern_search_suggestion_spacing));
    }

    @Nullable
    private Tag getTag(ItemBridgeAdapter.ViewHolder viewHolder) {
        int position = viewHolder.getAdapterPosition();
        return position >= 0 && position < mSuggestionTags.size() ? mSuggestionTags.get(position) : null;
    }

    private void setupResults() {
        mCardPresenter = new VideoCardPresenter(true);
        mShortsPresenter = new ShortsCardPresenter(true);
        mCardPresenter.setOnItemViewLongPressedListener(this::onItemLongPressed);
        mShortsPresenter.setOnItemViewLongPressedListener(this::onItemLongPressed);

        CustomListRowPresenter rowPresenter = new CustomListRowPresenter();
        HeroGridHelper.applyHeroRows(rowPresenter, getContext());
        ClassPresenterSelector presenterSelector = new ClassPresenterSelector();
        presenterSelector.addClassPresenter(ListRow.class, rowPresenter);
        mRowsAdapter = new ArrayObjectAdapter(presenterSelector);

        mRowsFragment = new RowsSupportFragment();
        mRowsFragment.setAdapter(mRowsAdapter);
        mRowsFragment.setOnItemViewClickedListener((itemViewHolder, item, rowViewHolder, row) -> {
            if (item instanceof Video) {
                mSearchPresenter.onVideoItemClicked((Video) item);
            }
        });
        mRowsFragment.setOnItemViewSelectedListener((itemViewHolder, item, rowViewHolder, row) -> {
            if (item instanceof Video) {
                mSearchPresenter.onVideoItemSelected((Video) item);
                checkScrollEnd((Video) item);
            }
        });

        getChildFragmentManager().beginTransaction().replace(R.id.search_results, mRowsFragment).commitNow();

        mRowsFragment.setAlignment(getResources().getDimensionPixelSize(R.dimen.modern_search_rows_top));
    }

    @Override
    public void onStart() {
        super.onStart();

        // The rows view doesn't exist yet in onViewCreated (the child fragment follows this one's state)
        VerticalGridView rowsView = mRowsFragment != null ? mRowsFragment.getVerticalGridView() : null;

        if (rowsView != null) {
            rowsView.setOnKeyInterceptListener(this::onResultsKey);
        }
    }

    private void onItemLongPressed(androidx.leanback.widget.Presenter.ViewHolder itemViewHolder, Object item) {
        if (item instanceof Video) {
            mSearchPresenter.onVideoItemLongClicked((Video) item);
        }
    }

    private void checkScrollEnd(Video item) {
        for (VideoGroupObjectAdapter adapter : mGroupAdapters.values()) {
            int index = adapter.indexOf(item);

            if (index != -1) {
                int size = adapter.size();

                if (index > (size - ViewUtil.ROW_SCROLL_CONTINUE_NUM)) {
                    mSearchPresenter.onScrollEnd((Video) adapter.get(size - 1));
                }
                return;
            }
        }
    }

    // ---------------- Query ----------------

    private void setQuery(String query) {
        mQuery.setLength(0);

        if (query != null) {
            mQuery.append(query);
        }

        onQueryChanged();
    }

    private void onQueryChanged() {
        mQueryView.setText(mQuery);
        mHandler.removeCallbacks(mLoadSuggestions);
        mHandler.postDelayed(mLoadSuggestions, SUGGESTIONS_DELAY_MS);
    }

    private void loadSuggestions() {
        if (mTagsProvider == null) {
            return;
        }

        String query = mQuery.toString();
        mTagsProvider.search(query, tags -> mHandler.post(() -> {
            // Too late: the query changed meanwhile
            if (!query.equals(mQuery.toString()) || mSuggestions == null) {
                return;
            }

            mSuggestionTags.clear();
            mSuggestions.clear();

            if (tags != null) {
                for (Tag tag : tags) {
                    if (tag != null && !TextUtils.isEmpty(tag.tag)) {
                        mSuggestionTags.add(tag);
                        mSuggestions.add(new ChannelTab(ChannelTabPresenter.TYPE_ROW, mSuggestionTags.size(), tag.tag, false));
                    }
                }
            }
        }));
    }

    private void submit() {
        String query = mQuery.toString().trim();

        if (query.isEmpty()) {
            return;
        }

        mFocusResultsPending = mSearchData.isFocusOnResultsEnabled();

        if (query.equals(mSearchedQuery) && mRowsAdapter.size() > 0) {
            focusResults();
            return;
        }

        mSearchedQuery = query;
        mSearchPresenter.onSearch(query);
    }

    // ---------------- SearchView ----------------

    @Override
    public void updateSearch(VideoGroup group) {
        int action = group.getAction();

        if (action == VideoGroup.ACTION_REPLACE) {
            clearSearch();
        } else if (action == VideoGroup.ACTION_SYNC) {
            VideoGroupObjectAdapter adapter = mGroupAdapters.get(group.getId());
            if (adapter != null) {
                adapter.sync(group);
            }
            return;
        }

        if (group.isEmpty() || mRowsAdapter == null) {
            return;
        }

        VideoGroupObjectAdapter existing = mGroupAdapters.get(group.getId());

        if (existing != null) {
            existing.add(group); // continuation
            return;
        }

        VideoGroupObjectAdapter adapter = new VideoGroupObjectAdapter(group, group.isShorts() ? mShortsPresenter : mCardPresenter);
        mGroupAdapters.put(group.getId(), adapter);
        mRowsAdapter.add(new ListRow(new HeaderItem(group.getTitle()), adapter));

        if (mFocusResultsPending) {
            mFocusResultsPending = false;
            mHandler.post(this::focusResults);
        }
    }

    @Override
    public void clearSearch() {
        mGroupAdapters.clear();

        if (mRowsAdapter != null) {
            mRowsAdapter.clear();
        }
    }

    @Override
    public void clearSearchTags() {
        mSuggestionTags.clear();

        if (mSuggestions != null) {
            mSuggestions.clear();
        }
    }

    @Override
    public void removeSearchTag(Tag tag) {
        for (int i = 0; i < mSuggestionTags.size(); i++) {
            if (TextUtils.equals(mSuggestionTags.get(i).tag, tag.tag)) {
                mSuggestionTags.remove(i);
                mSuggestions.removeItems(i, 1);
                return;
            }
        }
    }

    @Override
    public void setTagsProvider(MediaServiceSearchTagProvider provider) {
        mTagsProvider = provider;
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
    public void startSearch(String searchText) {
        mSearchedQuery = null;
        setCollapsed(false);

        if (searchText != null) {
            setQuery(searchText);
            submit();
        } else {
            setQuery(mQuery.toString()); // reloads the suggestions
            mKeyboard.focusFirstKey();
        }
    }

    @Override
    public String getSearchText() {
        return mQuery.toString();
    }

    @Override
    public void startVoiceRecognition() {
        mKeyboard.focusFirstKey();
        loadSuggestions();
        mVoiceInput.start();
    }

    @Override
    public void finishReally() {
        if (getActivity() instanceof LeanbackActivity) {
            ((LeanbackActivity) getActivity()).finishReally();
        }
    }

    // ---------------- Focus ----------------

    private void focusResults() {
        if (mRowsFragment != null && mRowsFragment.getView() != null && mRowsAdapter.size() > 0) {
            mRowsFragment.setSelectedPosition(0);
            mRowsFragment.getView().requestFocus();
        }
    }

    /**
     * Back from the results: to the keyboard (the panel slides back, results go back to the top)
     */
    private boolean onResultsKey(KeyEvent event) {
        int keyCode = event.getKeyCode();

        if (keyCode != KeyEvent.KEYCODE_BACK && keyCode != KeyEvent.KEYCODE_ESCAPE) {
            return false;
        }

        if (event.getAction() == KeyEvent.ACTION_UP) {
            mRowsFragment.setSelectedPosition(0);

            if (mLastPanelFocus != null && mLastPanelFocus.isAttachedToWindow() && mLastPanelFocus.getVisibility() == View.VISIBLE) {
                mLastPanelFocus.requestFocus();
            } else {
                mKeyboard.getSearchKey().requestFocus();
            }
        }

        return true;
    }

    private void onFocusChanged(@Nullable View newFocus) {
        boolean inResults = isInside(newFocus, mResults);

        if (!inResults && isInside(newFocus, mPanel)) {
            mLastPanelFocus = newFocus;
        }

        setCollapsed(inResults);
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
     * Results focused: the panel slides up, the rows fill the screen
     */
    private void setCollapsed(boolean collapse) {
        if (mIsCollapsed == collapse || mColumn == null) {
            return;
        }

        mIsCollapsed = collapse;
        int duration = getResources().getInteger(R.integer.modern_channel_collapse_duration);
        mColumn.animate().translationY(collapse ? -mPanel.getHeight() : 0).setStartDelay(0)
                .setDuration(duration).setInterpolator(new DecelerateInterpolator()).start();
        mPanel.animate().alpha(collapse ? 0f : 1f).setStartDelay(0).setDuration(duration).start();
    }
}
