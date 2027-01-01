package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import android.content.Context;
import android.text.TextUtils;
import android.util.Pair;

import com.liskovsoft.mediaserviceinterfaces.data.CommentGroup;
import com.liskovsoft.mediaserviceinterfaces.data.CommentItem;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemMetadata;
import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.sharedutils.helpers.MessageHelpers;
import com.liskovsoft.sharedutils.locale.LocaleUtility;
import com.liskovsoft.sharedutils.mylogger.Log;
import com.liskovsoft.sharedutils.rx.RxHelper;
import com.liskovsoft.smartyoutubetv2.common.R;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.BasePlayerController;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.CommentsReceiver;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.CommentsReceiver.Backup;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.AbstractCommentsReceiver;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.AppDialogPresenter;
import java.util.List;
import java.util.Locale;
import io.reactivex.Observable;
import io.reactivex.android.schedulers.AndroidSchedulers;
import io.reactivex.disposables.Disposable;
import io.reactivex.schedulers.Schedulers;

public class CommentsController extends BasePlayerController {
    private static final String TAG = CommentsController.class.getSimpleName();
    private Disposable mCommentsAction;
    private String mLiveChatKey;
    private String mCommentsKey;
    private String mCommentCount;
    private String mTitle;
    private Pair<String, Backup> mBackup;
    private CommentsTranslator mCommentsTranslator;
    private Boolean mBackupTranslationEnabled;

    public CommentsController() {
    }

    public CommentsController(Context context, MediaItemMetadata metadata) {
        setAltContext(context);
        onInit();
        onMetadata(metadata);
    }

    @Override
    public void onMetadata(MediaItemMetadata metadata) {
        mLiveChatKey = metadata != null && metadata.getLiveChatKey() != null ? metadata.getLiveChatKey() : null;
        mCommentsKey = metadata != null && metadata.getCommentsKey() != null ? metadata.getCommentsKey() : null;
        mCommentCount = metadata != null ? metadata.getCommentCount() : null;
        mTitle = metadata != null ? metadata.getTitle() : null;
        if (mBackup != null && !Helpers.equals(mBackup.first, mCommentsKey)) {
            mBackup = null;
            mBackupTranslationEnabled = null;
        }
    }

    private void openCommentsDialog() {
        fitVideoIntoDialog();

        disposeActions();

        if (mCommentsKey == null) {
            return;
        }

        final String backupKey = mCommentsKey;

        if (getPlayer() != null) {
            getPlayer().showControls(false);
        }

        String title = getPlayer() != null && getPlayer().getVideo() != null ? getPlayer().getVideo().getTitleFull() : mTitle;

        CommentsReceiver commentsReceiver = new AbstractCommentsReceiver(getContext()) {
            @Override
            public void onLoadMore(CommentGroup commentGroup) {
                if (commentGroup == null) {
                    return;
                }

                loadComments(this, commentGroup.getNextCommentsKey());
            }

            @Override
            public void onStart() {
                // Backup holds already translated (or original) messages: reuse it
                // only when the translation setting has not changed since.
                if (mBackup != null && Helpers.equals(mBackup.first, mCommentsKey)
                        && Helpers.equals(mBackupTranslationEnabled, isCommentsTranslationEnabled())) {
                    loadBackup(mBackup.second);
                    return;
                }

                loadComments(this, mCommentsKey);
            }

            @Override
            public void onCommentClicked(CommentItem commentItem) {
                if (commentItem.isEmpty()) {
                    return;
                }

                CommentsReceiver nestedReceiver = new AbstractCommentsReceiver(getContext()) {
                    @Override
                    public void onLoadMore(CommentGroup commentGroup) {
                        loadComments(this, commentGroup.getNextCommentsKey());
                    }

                    @Override
                    public void onStart() {
                        loadComments(this, commentItem.getNestedCommentsKey());
                    }

                    @Override
                    public void onCommentLongClicked(CommentItem commentItem) {
                        toggleLike(this, commentItem);
                    }
                };

                showDialog(nestedReceiver, title);
            }

            @Override
            public void onCommentLongClicked(CommentItem commentItem) {
                toggleLike(this, commentItem);
            }

            @Override
            public void onFinish(Backup backup) {
                super.onFinish(backup);
                if (Helpers.equals(backupKey, mCommentsKey)) {
                    mBackup = new Pair<>(mCommentsKey, backup);
                    mBackupTranslationEnabled = isCommentsTranslationEnabled();
                }
            }
        };

        showDialog(commentsReceiver, title);
    }

    @Override
    public void onButtonClicked(int buttonId, int buttonState) {
        if (buttonId == R.id.action_chat) {
            if (mCommentsKey != null && mLiveChatKey == null) {
                openCommentsDialog();
            }

            if (mCommentsKey == null && mLiveChatKey == null) {
                MessageHelpers.showMessage(getContext(), R.string.comments_disabled);
            }
        }
    }

    @Override
    public void onEngineReleased() {
        disposeActions();
        mBackup = null;
        mBackupTranslationEnabled = null;
    }

    @Override
    public void onFinish() {
        disposeActions();
    }

    private void disposeActions() {
        RxHelper.disposeActions(mCommentsAction);
    }

    private void loadComments(CommentsReceiver receiver, String commentsKey) {
        disposeActions();

        Observable<CommentGroup> comments = getCommentsService().getCommentsObserve(commentsKey);

        String targetLanguage = isCommentsTranslationEnabled() ? getTargetLanguage() : null;

        if (targetLanguage != null && !targetLanguage.isEmpty()) {
            comments = comments
                    .flatMap(commentGroup -> translateCommentGroup(commentGroup, targetLanguage))
                    .observeOn(AndroidSchedulers.mainThread());
        }

        mCommentsAction = comments
                .subscribe(
                        receiver::addCommentGroup,
                        error -> {
                            Log.e(TAG, error.getMessage());
                            receiver.addCommentGroup(null); // remove loading message
                        }
                );
    }

    private boolean isCommentsTranslationEnabled() {
        return getContext() != null && getPlayerTweaksData().isCommentsTranslationEnabled();
    }

    private String getTargetLanguage() {
        try {
            Locale locale = LocaleUtility.getCurrentLocale(getContext());

            if (locale == null) {
                return null;
            }

            // Keep the country so e.g. zh-TW is not treated as zh-CN.
            String language = locale.getLanguage();
            String country = locale.getCountry();
            return CommentsTranslator.normalizeLanguage(
                    country != null && !country.isEmpty() ? language + "-" + country : language);
        } catch (Exception e) {
            Log.e(TAG, "Cannot determine comment translation language: " + e.getMessage());
            return null;
        }
    }

    private Observable<CommentGroup> translateCommentGroup(CommentGroup commentGroup, String targetLanguage) {
        List<CommentItem> comments = commentGroup != null ? commentGroup.getComments() : null;

        if (comments == null || comments.isEmpty()) {
            return Observable.just(commentGroup);
        }

        // Fail-open: any translation problem falls back to the original group.
        return Observable.fromIterable(comments)
                .concatMapEager(commentItem -> Observable
                        .fromCallable(() -> (CommentItem) MyCommentItem.from(commentItem,
                                getCommentsTranslator().translate(commentItem.getMessage(), targetLanguage)))
                        .subscribeOn(Schedulers.io()), 4, 4)
                .toList()
                .map(translatedComments -> (CommentGroup) new MyCommentGroup(
                        translatedComments, commentGroup.getNextCommentsKey()))
                .toObservable()
                .onErrorReturnItem(commentGroup);
    }

    private CommentsTranslator getCommentsTranslator() {
        if (mCommentsTranslator == null) {
            mCommentsTranslator = new CommentsTranslator();
        }
        return mCommentsTranslator;
    }

    private void showDialog(CommentsReceiver receiver, CharSequence title) {
        AppDialogPresenter appDialogPresenter = getAppDialogPresenter();

        if (mCommentCount != null) {
            title = TextUtils.concat(mCommentCount.replace(" ", Helpers.NON_BREAKING_SPACE),
                    Helpers.NON_BREAKING_SPACE, Helpers.SPEECH_BALLOON, " ", Video.TERTIARY_TEXT_DELIM, " ", title);
        }

        appDialogPresenter.appendCommentsCategory(title, UiOptionItem.from(title, receiver));
        //appDialogPresenter.enableTransparent(true);
        appDialogPresenter.showDialog();
    }

    private void toggleLike(CommentsReceiver receiver, CommentItem commentItem) {
        MyCommentItem myCommentItem = MyCommentItem.from(commentItem);
        myCommentItem.setLiked(!myCommentItem.isLiked());

        receiver.sync(myCommentItem);

        RxHelper.execute(
                getCommentsService().toggleLikeObserve(commentItem.getNestedCommentsKey()), e -> MessageHelpers.showMessage(getContext(), e.getMessage()));
    }

    private static final class MyCommentItem implements CommentItem {
        private final String mId;
        private final String mMessage;
        private final String mAuthorName;
        private final String mAuthorPhoto;
        private final String mPublishedDate;
        private final String mNestedCommentsKey;
        private boolean mIsLiked;
        private String mLikeCount;
        private final String mReplyCount;
        private final boolean mIsEmpty;

        private MyCommentItem(
                String id, String message, String authorName, String authorPhoto, String publishedDate,
                String nestedCommentsKey, boolean isLiked, String likeCount, String replyCount, boolean isEmpty) {
            mId = id;
            mMessage = message;
            mAuthorName = authorName;
            mAuthorPhoto = authorPhoto;
            mPublishedDate = publishedDate;
            mNestedCommentsKey = nestedCommentsKey;
            mIsLiked = isLiked;
            mLikeCount = likeCount;
            mReplyCount = replyCount;
            mIsEmpty = isEmpty;
        }

        @Override
        public String getId() {
            return mId;
        }

        @Override
        public String getMessage() {
            return mMessage;
        }

        @Override
        public String getAuthorName() {
            return mAuthorName;
        }

        @Override
        public String getAuthorPhoto() {
            return mAuthorPhoto;
        }

        @Override
        public String getPublishedDate() {
            return mPublishedDate;
        }

        @Override
        public String getNestedCommentsKey() {
            return mNestedCommentsKey;
        }

        @Override
        public boolean isLiked() {
            return mIsLiked;
        }

        public void setLiked(boolean isLiked) {
            if (mIsLiked == isLiked) {
                return;
            }

            mIsLiked = isLiked;

            if (mLikeCount == null) {
                mLikeCount = String.valueOf(0);
            }

            if (Helpers.isInteger(getLikeCount())) {
                int likeCount = Helpers.parseInt(getLikeCount());
                int count = isLiked ? ++likeCount : --likeCount;
                mLikeCount = count > 0 ? String.valueOf(count) : null;
            }
        }

        @Override
        public String getLikeCount() {
            return mLikeCount;
        }

        @Override
        public String getReplyCount() {
            return mReplyCount;
        }

        @Override
        public boolean isEmpty() {
            return mIsEmpty;
        }

        public static MyCommentItem from(CommentItem commentItem) {
            return from(commentItem, commentItem.getMessage());
        }

        public static MyCommentItem from(CommentItem commentItem, String message) {
            return new MyCommentItem(commentItem.getId(), message, commentItem.getAuthorName(),
                    commentItem.getAuthorPhoto(), commentItem.getPublishedDate(), commentItem.getNestedCommentsKey(),
                    commentItem.isLiked(), commentItem.getLikeCount(), commentItem.getReplyCount(), commentItem.isEmpty());
        }
    }

    private static final class MyCommentGroup implements CommentGroup {
        private final List<CommentItem> mComments;
        private final String mNextCommentsKey;

        private MyCommentGroup(List<CommentItem> comments, String nextCommentsKey) {
            mComments = comments;
            mNextCommentsKey = nextCommentsKey;
        }

        @Override
        public List<CommentItem> getComments() {
            return mComments;
        }

        @Override
        public String getNextCommentsKey() {
            return mNextCommentsKey;
        }
    }
}
