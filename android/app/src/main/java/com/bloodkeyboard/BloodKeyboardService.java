package com.bloodkeyboard;

import android.content.res.Configuration;
import android.inputmethodservice.InputMethodService;
import android.os.Build;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import org.bloodlang.ui.BloodView;

public final class BloodKeyboardService extends InputMethodService implements KeyboardBridge.Host {
    private static final float BASE_KEYBOARD_HEIGHT_DP = 276f;
    private static final int EV_CODE_EDITOR_INFO = 1;
    private static final int EV_CODE_THEME = 2;

    private FrameLayout container;
    private BloodView bloodView;
    private int baseHeightPx;
    private int currentNavBottomPx;

    @Override
    public void onCreate() {
        super.onCreate();
        KeyboardBridge.ensureLoaded();
    }

    @Override
    public View onCreateInputView() {
        KeyboardBridge.setHost(this);
        baseHeightPx = Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                BASE_KEYBOARD_HEIGHT_DP,
                getResources().getDisplayMetrics()));
        currentNavBottomPx = 0;

        container = new FrameLayout(this);
        container.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                baseHeightPx));

        bloodView = new BloodView(this, BloodView.Blending.SRGB);
        bloodView.setHapticFeedbackEnabled(true);
        container.addView(bloodView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        container.setOnApplyWindowInsetsListener((v, insets) -> {
            int navBottom = 0;
            if (Build.VERSION.SDK_INT >= 30) {
                navBottom = insets.getInsets(WindowInsets.Type.navigationBars()).bottom;
            }
            if (navBottom != currentNavBottomPx) {
                currentNavBottomPx = navBottom;
                ViewGroup.LayoutParams lp = container.getLayoutParams();
                if (lp != null) {
                    lp.height = baseHeightPx + navBottom;
                    container.setLayoutParams(lp);
                }
            }
            return bloodView.onApplyWindowInsets(insets);
        });

        return container;
    }

    @Override
    public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        KeyboardBridge.setHost(this);
        sendEditorInfo(info);
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (bloodView != null) {
            byte dark = isNightMode(newConfig) ? (byte) 1 : (byte) 0;
            bloodView.postEvent(EV_CODE_THEME, new byte[] { dark });
        }
    }

    @Override
    public void onDestroy() {
        KeyboardBridge.clearHost(this);
        bloodView = null;
        container = null;
        super.onDestroy();
    }

    private void sendEditorInfo(EditorInfo info) {
        if (bloodView == null) return;
        byte actionCode = 0;
        byte autoCap = 0;
        if (info != null) {
            int imeAction = info.imeOptions & EditorInfo.IME_MASK_ACTION;
            boolean noEnterAction = (info.imeOptions & EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0;
            if (!noEnterAction) {
                switch (imeAction) {
                    case EditorInfo.IME_ACTION_GO: actionCode = 1; break;
                    case EditorInfo.IME_ACTION_SEARCH: actionCode = 2; break;
                    case EditorInfo.IME_ACTION_SEND: actionCode = 3; break;
                    case EditorInfo.IME_ACTION_NEXT: actionCode = 4; break;
                    case EditorInfo.IME_ACTION_DONE: actionCode = 5; break;
                    default: actionCode = 0; break;
                }
            }
            InputConnection ic = getCurrentInputConnection();
            if (ic != null && (info.inputType & InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT) {
                int caps = ic.getCursorCapsMode(info.inputType);
                if (caps != 0) autoCap = 1;
            }
        }
        byte dark = isNightMode(getResources().getConfiguration()) ? (byte) 1 : (byte) 0;
        bloodView.postEvent(EV_CODE_EDITOR_INFO, new byte[] { actionCode, autoCap, dark });
    }

    private static boolean isNightMode(Configuration config) {
        return (config.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    @Override
    public void onCommitText(String text) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        ic.commitText(text, 1);
    }

    @Override
    public void onDeleteBackward(int count) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        CharSequence selected = ic.getSelectedText(0);
        if (!TextUtils.isEmpty(selected)) {
            ic.commitText("", 1);
        } else {
            ic.deleteSurroundingText(count, 0);
        }
    }

    @Override
    public void onEnter() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        EditorInfo info = getCurrentInputEditorInfo();
        if (info != null) {
            int action = info.imeOptions & EditorInfo.IME_MASK_ACTION;
            boolean noEnterAction = (info.imeOptions & EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0;
            if (!noEnterAction && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
                if (ic.performEditorAction(action)) {
                    return;
                }
            }
        }
        sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER);
    }

    @Override
    public void onSwitchIme() {
        if (!switchToNextInputMethod(false)) {
            InputMethodManager imm = getSystemService(InputMethodManager.class);
            if (imm != null) {
                imm.showInputMethodPicker();
            }
        }
    }

    @Override
    public void onHaptic() {
        if (bloodView != null) {
            bloodView.performHapticFeedback(
                    HapticFeedbackConstants.KEYBOARD_TAP,
                    HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING);
        }
    }
}
