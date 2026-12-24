package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import com.liskovsoft.mediaserviceinterfaces.LiveChatService;
import com.liskovsoft.mediaserviceinterfaces.data.ChatItem;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemMetadata;
import com.liskovsoft.sharedutils.mylogger.Log;
import com.liskovsoft.sharedutils.rx.RxHelper;
import com.liskovsoft.smartyoutubetv2.common.R;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.BasePlayerController;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.manager.PlayerUI;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.ChatReceiver;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.ChatReceiverImpl;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionItem;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.AppDialogPresenter;
import com.liskovsoft.youtubeapi.service.YouTubeServiceManager;
import io.reactivex.disposables.Disposable;

import java.util.ArrayList;
import java.util.List;

public class ChatController extends BasePlayerController {
    private static final String TAG = ChatController.class.getSimpleName();
    /**
     * NOTE: Don't remove duplicates! They contain different chars.
     */
    private static final String[] BLACK_LIST = {". XYZ", ". ХYZ", "⠄XYZ", "⠄ХYZ", "Ricardo Merlino", "⠄СОM", ".COM", ".СОM", ". COM"};
    private LiveChatService mChatService;
    private Disposable mChatAction;
    private String mLiveChatKey;
    private String mTitle;

    @Override
    public void onInit() {
        mChatService = YouTubeServiceManager.instance().getLiveChatService();
    }

    @Override
    public void onMetadata(MediaItemMetadata metadata) {
        if (getPlayer() == null) {
            return;
        }

        mLiveChatKey = metadata != null ? metadata.getLiveChatKey() : null;
        mTitle = metadata != null ? metadata.getTitle() : null;

        if (mLiveChatKey != null) {
            getPlayer().setButtonState(R.id.action_chat, getPlayerData().isLiveChatEnabled() ? PlayerUI.BUTTON_ON : PlayerUI.BUTTON_OFF);
        }

        if (getPlayerData().isLiveChatEnabled()) {
            openLiveChat();
        }
    }

    private void openLiveChat() {
        disposeActions();

        if (mLiveChatKey == null || getPlayer() == null) {
            return;
        }

        ChatReceiver chatReceiver = new ChatReceiverImpl();
        if (isChatSidePanel()) {
            openChatDialog(chatReceiver);
        } else {
            getPlayer().setChatReceiver(chatReceiver);
        }

        mChatAction = mChatService.openLiveChatObserve(mLiveChatKey)
                .subscribe(
                        chatItem -> {
                            Log.d(TAG, chatItem.getMessage());
                            if (checkItem(chatItem)) {
                                chatReceiver.addChatItem(chatItem);
                            }
                        },
                        error -> {
                            Log.e(TAG, error.getMessage());
                            error.printStackTrace();
                        },
                        () -> Log.e(TAG, "Live chat session has been closed")
                );
    }

    private void openChatDialog(ChatReceiver chatReceiver) {
        getPlayer().setChatReceiver(null);
        getPlayer().showControls(false);
        fitVideoIntoDialog();

        AppDialogPresenter appDialogPresenter = getAppDialogPresenter();
        String title = getPlayer().getVideo() != null ? getPlayer().getVideo().getTitleFull() : mTitle;
        if (title == null) {
            title = getContext().getString(R.string.chat);
        }

        appDialogPresenter.appendChatCategory(title, UiOptionItem.from(title, chatReceiver));
        appDialogPresenter.setOnFinish(() -> {
            if (!isChatSidePanel()) {
                return;
            }
            disposeActions();
            getPlayerData().setLiveChatEnabled(false);
            if (getPlayer() != null && mLiveChatKey != null) {
                getPlayer().setButtonState(R.id.action_chat, PlayerUI.BUTTON_OFF);
            }
        });
        appDialogPresenter.showDialog();
    }

    @Override
    public void onButtonClicked(int buttonId, int buttonState) {
        if (buttonId == R.id.action_chat) {
            if (mLiveChatKey != null) {
                enableLiveChat(buttonState != PlayerUI.BUTTON_ON);
            }
        }
    }

    @Override
    public void onButtonLongClicked(int buttonId, int buttonState) {
        if (buttonId == R.id.action_chat) {
            String chatCategoryTitle = getContext().getString(mLiveChatKey != null ? R.string.chat : R.string.comments);

            AppDialogPresenter settingsPresenter = AppDialogPresenter.instance(getContext());

            List<OptionItem> options = new ArrayList<>();

            options.add(UiOptionItem.from(getContext().getString(R.string.option_disabled),
                    optionItem -> {
                        enableLiveChat(false);
                        settingsPresenter.closeDialog();
                    },
                    !getPlayerData().isLiveChatEnabled()));

            options.add(UiOptionItem.from(getContext().getString(R.string.chat_left),
                    optionItem -> {
                        placeChatLeft(true);
                        settingsPresenter.closeDialog();
                        enableLiveChat(true);
                    },
                    getPlayerData().isLiveChatEnabled() && isChatPlacedLeft()));

            options.add(UiOptionItem.from(getContext().getString(R.string.chat_right),
                    optionItem -> {
                        placeChatLeft(false);
                        settingsPresenter.closeDialog();
                        enableLiveChat(true);
                    },
                    getPlayerData().isLiveChatEnabled() && !isChatPlacedLeft()));

            settingsPresenter.appendRadioCategory(chatCategoryTitle, options);

            if (mLiveChatKey != null) {
                List<OptionItem> layoutOptions = new ArrayList<>();

                layoutOptions.add(UiOptionItem.from(getContext().getString(R.string.chat_layout_overlay),
                        optionItem -> {
                            setChatSidePanelEnabled(false);
                            settingsPresenter.closeDialog();
                            if (getPlayerData().isLiveChatEnabled()) {
                                openLiveChat();
                            }
                        },
                        !isChatSidePanel()));

                layoutOptions.add(UiOptionItem.from(getContext().getString(R.string.chat_layout_side_panel),
                        optionItem -> {
                            setChatSidePanelEnabled(true);
                            settingsPresenter.closeDialog();
                            if (getPlayerData().isLiveChatEnabled()) {
                                openLiveChat();
                            }
                        },
                        isChatSidePanel()));

                settingsPresenter.appendRadioCategory(getContext().getString(R.string.chat_layout), layoutOptions);
            }

            settingsPresenter.showDialog(chatCategoryTitle);
        }
    }

    @Override
    public void onEngineReleased() {
        disposeActions();
    }

    @Override
    public void onFinish() {
        disposeActions();
    }

    private void disposeActions() {
        if (RxHelper.isAnyActionRunning(mChatAction)) {
            RxHelper.disposeActions(mChatAction);
            if (getPlayer() != null) {
                getPlayer().setChatReceiver(null);
            }
        }
    }

    private boolean checkItem(ChatItem chatItem) {
        if (chatItem == null || chatItem.getAuthorName() == null) {
            return false;
        }

        String authorName = chatItem.getAuthorName();

        for (String spammer : BLACK_LIST) {
            if (authorName.toLowerCase().contains(spammer.toLowerCase())) {
                return false;
            }
        }

        return true;
    }

    private void enableLiveChat(boolean enabled) {
        if (enabled) {
            openLiveChat();
        } else {
            disposeActions();
        }
        getPlayerData().setLiveChatEnabled(enabled);

        if (mLiveChatKey != null) {
            getPlayer().setButtonState(R.id.action_chat, enabled ? PlayerUI.BUTTON_ON : PlayerUI.BUTTON_OFF);
        }
    }

    private void placeChatLeft(boolean left) {
        if (mLiveChatKey != null) {
            getPlayerTweaksData().setChatPlacedLeft(left);
        } else {
            getPlayerTweaksData().setCommentsPlacedLeft(left);
        }
    }

    private boolean isChatPlacedLeft() {
        return mLiveChatKey != null ? getPlayerTweaksData().isChatPlacedLeft() : getPlayerTweaksData().isCommentsPlacedLeft();
    }

    private boolean isChatSidePanel() {
        return getPlayerTweaksData().isChatSidePanelEnabled();
    }

    private void setChatSidePanelEnabled(boolean enable) {
        getPlayerTweaksData().setChatSidePanelEnabled(enable);
    }
}
