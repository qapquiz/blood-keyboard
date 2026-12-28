package com.bloodkeyboard;

import android.content.res.Configuration;
import android.inputmethodservice.InputMethodService;
import android.os.Build;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.bloodlang.ui.BloodView;

public final class BloodKeyboardService extends InputMethodService implements KeyboardBridge.Host {
    private static final String TAG = "BloodKeyboard";
    private static final float BASE_KEYBOARD_HEIGHT_DP = 276f;
    private static final float IME_NAV_BAR_MIN_DP = 48f;
    private static final int EV_CODE_EDITOR_INFO = 1;
    private static final int EV_CODE_THEME = 2;
    private static final int EV_CODE_INSETS = 3;
    private static final int EV_CODE_DICT = 4;
    private static final int EV_CODE_CONTEXT = 5;
    private static final int EV_CODE_BIGRAMS = 6;
    private static final int EV_CODE_AUTO_CAP = 7;

    private static volatile byte[] cachedDictBytes;
    private static volatile byte[] cachedBigramBytes;

    private FrameLayout container;
    private BloodView bloodView;
    private int baseHeightPx;
    private int systemNavBarHeightPx;
    private int currentNavBottomPx;
    private boolean dictSentForView;
    private boolean bigramsSentForView;
    private int lastSwipedTotalChars;
    private boolean lastSwipedHadLeadingSpace;
    private boolean ignoreNextSelectionReset;

    @Override
    public void onCreate() {
        super.onCreate();
        KeyboardBridge.ensureLoaded();
    }

    @Override
    public boolean onEvaluateFullscreenMode() {
        return false;
    }

    @Override
    public View onCreateInputView() {
        KeyboardBridge.setHost(this);
        baseHeightPx = dpToPx(BASE_KEYBOARD_HEIGHT_DP);
        systemNavBarHeightPx = resolveSystemNavBarHeightPx();
        currentNavBottomPx = systemNavBarHeightPx;
        dictSentForView = false;
        bigramsSentForView = false;
        resetSwipeUndo();

        // InputMethodService.setInputView() replaces the root view's LayoutParams with
        // (MATCH_PARENT, WRAP_CONTENT). Enforce exact keyboard height here and on bloodView
        // so the SurfaceView never expands to fill the screen.
        container = new FrameLayout(this) {
            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                int targetHeight = baseHeightPx + currentNavBottomPx;
                super.onMeasure(
                        widthMeasureSpec,
                        MeasureSpec.makeMeasureSpec(targetHeight, MeasureSpec.EXACTLY));
            }
        };

        bloodView = new BloodView(this, BloodView.Blending.SRGB);
        bloodView.setHapticFeedbackEnabled(true);
        bloodView.setKeyboardTouchMode(true);
        container.addView(bloodView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                baseHeightPx + currentNavBottomPx));

        bloodView.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                applySystemBarAppearance(isNightMode(getResources().getConfiguration()));
                sendBottomInset(currentNavBottomPx);
                sendEditorInfo(getCurrentInputEditorInfo());
                sendDictionaryIfNeeded();
                sendPreviousWordContext();
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                dictSentForView = false;
                bigramsSentForView = false;
            }
        });

        container.setOnApplyWindowInsetsListener((v, insets) -> {
            int effectiveBottom = computeEffectiveBottomInsetPx(insets);
            if (effectiveBottom != currentNavBottomPx) {
                currentNavBottomPx = effectiveBottom;
                updateHeights();
            }
            sendBottomInset(currentNavBottomPx);
            return bloodView.onApplyWindowInsets(insets);
        });

        return container;
    }

    private void updateHeights() {
        int totalHeight = baseHeightPx + currentNavBottomPx;
        if (bloodView != null) {
            ViewGroup.LayoutParams blp = bloodView.getLayoutParams();
            if (blp != null && blp.height != totalHeight) {
                blp.height = totalHeight;
                bloodView.setLayoutParams(blp);
            }
        }
        if (container != null) {
            container.requestLayout();
        }
    }

    @Override
    public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        KeyboardBridge.setHost(this);
        resetSwipeUndo();
        applySystemBarAppearance(isNightMode(getResources().getConfiguration()));
        sendBottomInset(currentNavBottomPx);
        sendEditorInfo(info);
        sendDictionaryIfNeeded();
        sendPreviousWordContext();
    }

    @Override
    public void onUpdateSelection(
            int oldSelStart, int oldSelEnd,
            int newSelStart, int newSelEnd,
            int candidatesStart, int candidatesEnd) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd);
        // Avoid synchronous Binder getTextBeforeCursor() IPC on every single typed char;
        // only refresh context when the cursor jumps non-contiguously (e.g., user tapped elsewhere).
        int delta = Math.abs(newSelStart - oldSelStart);
        if (ignoreNextSelectionReset) {
            ignoreNextSelectionReset = false;
            return;
        }
        if (delta > 1 || newSelStart != newSelEnd) {
            resetSwipeUndo();
            sendPreviousWordContext();
            syncAutoCap();
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        boolean dark = isNightMode(newConfig);
        applySystemBarAppearance(dark);
        if (bloodView != null) {
            bloodView.postEvent(EV_CODE_THEME, new byte[] { dark ? (byte) 1 : (byte) 0 });
        }
    }

    @Override
    public void onDestroy() {
        KeyboardBridge.clearHost(this);
        bloodView = null;
        container = null;
        super.onDestroy();
    }

    private void resetSwipeUndo() {
        lastSwipedTotalChars = 0;
        lastSwipedHadLeadingSpace = false;
    }

    private byte[] loadAssetBytes(String assetName) {
        try (InputStream in = getAssets().open(assetName);
             ByteArrayOutputStream out = new ByteArrayOutputStream(160_000)) {
            byte[] buf = new byte[16_384];
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n > 0) out.write(buf, 0, n);
            }
            return out.toByteArray();
        } catch (IOException e) {
            Log.e(TAG, "Failed to load asset " + assetName, e);
            return null;
        }
    }

    private void sendDictionaryIfNeeded() {
        if (bloodView == null) return;
        if (!dictSentForView) {
            byte[] dict = cachedDictBytes;
            if (dict == null) {
                dict = loadAssetBytes("en_words.zlib");
                if (dict != null) cachedDictBytes = dict;
            }
            if (dict != null && dict.length > 0 && bloodView.postEvent(EV_CODE_DICT, dict)) {
                dictSentForView = true;
            }
        }
        if (!bigramsSentForView) {
            byte[] bg = cachedBigramBytes;
            if (bg == null) {
                bg = loadAssetBytes("en_bigrams.zlib");
                if (bg != null) cachedBigramBytes = bg;
            }
            if (bg != null && bg.length > 0 && bloodView.postEvent(EV_CODE_BIGRAMS, bg)) {
                bigramsSentForView = true;
            }
        }
    }

    private void sendPreviousWordContext() {
        if (bloodView == null) return;
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        CharSequence before = ic.getTextBeforeCursor(40, 0);
        String prev = extractPreviousWord(before);
        byte[] bytes = prev.isEmpty() ? null : prev.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        bloodView.postEvent(EV_CODE_CONTEXT, bytes);
    }

    private static String extractPreviousWord(CharSequence before) {
        if (before == null || before.length() == 0) return "";
        int end = before.length();
        // Skip trailing horizontal whitespace between previous word and cursor.
        while (end > 0) {
            char c = before.charAt(end - 1);
            if (c == ' ' || c == '\t') end--;
            else break;
        }
        if (end == 0) return "";
        int start = end;
        while (start > 0) {
            char c = before.charAt(start - 1);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '\'') start--;
            else break;
        }
        if (start == end) return "";
        StringBuilder sb = new StringBuilder(end - start);
        for (int i = start; i < end; i++) {
            char c = before.charAt(i);
            if (c >= 'A' && c <= 'Z') sb.append((char) (c + 32));
            else if (c >= 'a' && c <= 'z') sb.append(c);
        }
        return sb.toString();
    }

    private int dpToPx(float dp) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, dp, getResources().getDisplayMetrics()));
    }

    private int resolveSystemNavBarHeightPx() {
        int resId = getResources().getIdentifier("navigation_bar_height", "dimen", "android");
        int fromRes = resId > 0 ? getResources().getDimensionPixelSize(resId) : 0;
        return Math.max(fromRes, dpToPx(IME_NAV_BAR_MIN_DP));
    }

    private int computeEffectiveBottomInsetPx(WindowInsets insets) {
        if (insets == null) return systemNavBarHeightPx;
        if (Build.VERSION.SDK_INT >= 30) {
            int nav = insets.getInsets(WindowInsets.Type.navigationBars()).bottom;
            int mandatory = insets.getInsets(WindowInsets.Type.mandatorySystemGestures()).bottom;
            int tappable = insets.getInsets(WindowInsets.Type.tappableElement()).bottom;
            int reported = Math.max(nav, Math.max(mandatory, tappable));
            // On gesture nav, navigationBars().bottom only reports the thin pill (~16-24dp),
            // while SystemUI still draws the 48dp IME dismiss/globe bar above it.
            return reported > 0 ? Math.max(reported, systemNavBarHeightPx) : 0;
        }
        @SuppressWarnings("deprecation")
        int legacy = insets.getSystemWindowInsetBottom();
        return legacy > 0 ? Math.max(legacy, systemNavBarHeightPx) : 0;
    }

    private void sendBottomInset(int bottomPx) {
        if (bloodView == null) return;
        float density = getResources().getDisplayMetrics().density;
        if (!(density > 0f)) return;
        int fixed16 = Math.max(0, Math.round(16f * bottomPx / density));
        byte[] payload = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(fixed16).array();
        bloodView.postEvent(EV_CODE_INSETS, payload);
    }

    private void applySystemBarAppearance(boolean dark) {
        if (getWindow() == null) return;
        Window window = getWindow().getWindow();
        if (window == null) return;
        if (Build.VERSION.SDK_INT >= 29) {
            window.setNavigationBarContrastEnforced(false);
        }
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController controller = window.getInsetsController();
            if (controller != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(dark ? 0 : mask, mask);
            }
        }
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

    private void syncAutoCap() {
        if (bloodView == null) return;
        EditorInfo info = getCurrentInputEditorInfo();
        InputConnection ic = getCurrentInputConnection();
        if (info == null || ic == null) return;
        if ((info.inputType & InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT) return;
        int capFlags = InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                | InputType.TYPE_TEXT_FLAG_CAP_WORDS
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES;
        if ((info.inputType & capFlags) == 0) return;
        byte wantCap = ic.getCursorCapsMode(info.inputType) != 0 ? (byte) 1 : (byte) 0;
        bloodView.postEvent(EV_CODE_AUTO_CAP, new byte[] { wantCap });
    }

    private boolean wantsSentenceCap() {
        EditorInfo info = getCurrentInputEditorInfo();
        if (info == null) return false;
        if ((info.inputType & InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT) return false;
        return (info.inputType & InputType.TYPE_TEXT_FLAG_CAP_SENTENCES) != 0;
    }

    private static String capitalizeFirst(String word) {
        if (word == null || word.isEmpty()) return word;
        char c = word.charAt(0);
        if (c >= 'a' && c <= 'z') {
            return (char) (c - 32) + word.substring(1);
        }
        return word;
    }

    private static boolean isNightMode(Configuration config) {
        return (config.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    private static boolean needsAutoSpaceAfter(char c) {
        if (Character.isLetterOrDigit(c)) return true;
        return c == '.' || c == ',' || c == '!' || c == '?' || c == ';' || c == ':'
                || c == ')' || c == ']' || c == '}';
    }

    @Override
    public void onCommitText(String text) {
        resetSwipeUndo();
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        ic.commitText(text, 1);
        if (" ".equals(text) || "\n".equals(text)) {
            sendPreviousWordContext();
            syncAutoCap();
        } else {
            EditorInfo info = getCurrentInputEditorInfo();
            if (info != null && (info.inputType & InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS) != 0) {
                syncAutoCap();
            }
        }
    }

    @Override
    public void onCommitSwipedWord(String word) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null || word == null || word.isEmpty()) return;
        CharSequence before = ic.getTextBeforeCursor(1, 0);
        char prevChar = (before != null && before.length() > 0) ? before.charAt(0) : 0;
        boolean needSpace = prevChar != 0 && needsAutoSpaceAfter(prevChar);
        String finalWord = word;
        if (needSpace && (prevChar == '.' || prevChar == '!' || prevChar == '?') && wantsSentenceCap()) {
            finalWord = capitalizeFirst(word);
        }
        String out = needSpace ? (" " + finalWord) : finalWord;
        ic.commitText(out, 1);
        lastSwipedTotalChars = out.length();
        lastSwipedHadLeadingSpace = needSpace;
        ignoreNextSelectionReset = true;
    }

    @Override
    public void onReplaceSwipedWord(String word) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null || word == null || word.isEmpty()) return;
        if (lastSwipedTotalChars <= 0) {
            onCommitSwipedWord(word);
            return;
        }
        String out = lastSwipedHadLeadingSpace ? (" " + word) : word;
        ic.beginBatchEdit();
        ic.deleteSurroundingText(lastSwipedTotalChars, 0);
        ic.commitText(out, 1);
        ic.endBatchEdit();
        lastSwipedTotalChars = out.length();
        ignoreNextSelectionReset = true;
    }

    @Override
    public void onDeleteBackward(int count) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        CharSequence selected = ic.getSelectedText(0);
        if (!TextUtils.isEmpty(selected)) {
            resetSwipeUndo();
            ic.commitText("", 1);
        } else if (lastSwipedTotalChars > 0 && count == 1) {
            int toDelete = lastSwipedTotalChars;
            resetSwipeUndo();
            ic.deleteSurroundingText(toDelete, 0);
        } else {
            resetSwipeUndo();
            ic.deleteSurroundingText(count, 0);
        }
        syncAutoCap();
    }

    @Override
    public void onDeleteWordBackward() {
        resetSwipeUndo();
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        CharSequence selected = ic.getSelectedText(0);
        if (!TextUtils.isEmpty(selected)) {
            ic.commitText("", 1);
            syncAutoCap();
            return;
        }
        CharSequence before = ic.getTextBeforeCursor(64, 0);
        if (before == null || before.length() == 0) {
            syncAutoCap();
            return;
        }
        int len = before.length();
        int i = len;
        // Consume trailing spaces/tabs first.
        while (i > 0 && (before.charAt(i - 1) == ' ' || before.charAt(i - 1) == '\t')) {
            i--;
        }
        if (i == 0) {
            ic.deleteSurroundingText(len, 0);
            syncAutoCap();
            return;
        }
        // Stop at newline if that's the only thing left; otherwise consume the preceding word/token.
        if (before.charAt(i - 1) == '\n') {
            i--;
        } else if (Character.isLetterOrDigit(before.charAt(i - 1)) || before.charAt(i - 1) == '\'') {
            while (i > 0 && (Character.isLetterOrDigit(before.charAt(i - 1)) || before.charAt(i - 1) == '\'')) {
                i--;
            }
        } else {
            i--;
        }
        int toDelete = Math.max(1, len - i);
        ic.deleteSurroundingText(toDelete, 0);
        syncAutoCap();
    }

    @Override
    public void onEnter() {
        resetSwipeUndo();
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
        if (bloodView != null) {
            bloodView.postDelayed(this::syncAutoCap, 30);
        }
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
