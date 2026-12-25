package com.liskovsoft.smartyoutubetv2.tv.ui.search.tags;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;

import java.util.List;

/**
 * Voice search of the modern search page: the system speech recognizer (same as the classic search bar).
 */
final class ModernVoiceInput implements RecognitionListener {
    static final int PERMISSION_REQUEST_CODE = 0x5EA;

    interface Callback {
        void onListening(boolean listening);
        void onPartialText(String text);
        void onText(String text);
    }

    private final Fragment mFragment;
    private final Callback mCallback;
    private SpeechRecognizer mRecognizer;
    private boolean mIsListening;

    ModernVoiceInput(Fragment fragment, Callback callback) {
        mFragment = fragment;
        mCallback = callback;
    }

    static boolean isAvailable(@Nullable Context context) {
        try {
            return context != null && SpeechRecognizer.isRecognitionAvailable(context);
        } catch (NullPointerException e) {
            return false;
        }
    }

    void start() {
        Context context = mFragment.getContext();

        if (!isAvailable(context)) {
            return;
        }

        if (Build.VERSION.SDK_INT >= 23 &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            mFragment.requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, PERMISSION_REQUEST_CODE);
            return;
        }

        if (mRecognizer == null) {
            mRecognizer = SpeechRecognizer.createSpeechRecognizer(context);
            mRecognizer.setRecognitionListener(this);
        }

        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        mRecognizer.startListening(intent);
        setListening(true);
    }

    void onRequestPermissionsResult(int requestCode, int[] grantResults) {
        if (requestCode == PERMISSION_REQUEST_CODE && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            start();
        }
    }

    void stop() {
        if (mRecognizer != null) {
            mRecognizer.cancel();
        }
        setListening(false);
    }

    void destroy() {
        if (mRecognizer != null) {
            mRecognizer.destroy();
            mRecognizer = null;
        }
        mIsListening = false;
    }

    boolean isListening() {
        return mIsListening;
    }

    private void setListening(boolean listening) {
        if (mIsListening != listening) {
            mIsListening = listening;
            mCallback.onListening(listening);
        }
    }

    @Nullable
    private static String firstResult(Bundle results) {
        List<String> texts = results != null ? results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) : null;
        return texts != null && !texts.isEmpty() ? texts.get(0) : null;
    }

    @Override
    public void onPartialResults(Bundle partialResults) {
        String text = firstResult(partialResults);

        if (text != null) {
            mCallback.onPartialText(text);
        }
    }

    @Override
    public void onResults(Bundle results) {
        setListening(false);
        String text = firstResult(results);

        if (text != null) {
            mCallback.onText(text);
        }
    }

    @Override
    public void onError(int error) {
        setListening(false);
    }

    @Override
    public void onReadyForSpeech(Bundle params) {
    }

    @Override
    public void onBeginningOfSpeech() {
    }

    @Override
    public void onRmsChanged(float rmsdB) {
    }

    @Override
    public void onBufferReceived(byte[] buffer) {
    }

    @Override
    public void onEndOfSpeech() {
    }

    @Override
    public void onEvent(int eventType, Bundle params) {
    }
}
