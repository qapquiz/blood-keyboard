package com.bloodkeyboard;

import android.os.Handler;
import android.os.Looper;
import java.nio.charset.StandardCharsets;

/**
 * Static JNI receiver invoked from Blood's render thread (keyboard_bridge.c).
 * Dispatches every action onto Android's main Looper for safe InputConnection access.
 */
public final class KeyboardBridge {
    public interface Host {
        void onCommitText(String text);
        void onCommitSwipedWord(String word);
        void onReplaceSwipedWord(String word);
        void onDeleteBackward(int count);
        void onDeleteWordBackward();
        void onEnter();
        void onSwitchIme();
        void onHaptic();
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile boolean loaded = false;
    private static volatile Host activeHost = null;

    private KeyboardBridge() {}

    public static synchronized void ensureLoaded() {
        if (!loaded) {
            System.loadLibrary("blood_keyboard");
            loaded = true;
        }
    }

    public static void setHost(Host host) {
        activeHost = host;
    }

    public static void clearHost(Host host) {
        if (activeHost == host) {
            activeHost = null;
        }
    }

    // Called from JNI (keyboard_bridge.c)
    public static void onCommitText(byte[] utf8) {
        if (utf8 == null || utf8.length == 0) return;
        final String text = new String(utf8, StandardCharsets.UTF_8);
        MAIN.post(() -> {
            Host host = activeHost;
            if (host != null) host.onCommitText(text);
        });
    }

    // Called from JNI (keyboard_bridge.c)
    public static void onCommitSwipedWord(byte[] utf8) {
        if (utf8 == null || utf8.length == 0) return;
        final String word = new String(utf8, StandardCharsets.UTF_8);
        MAIN.post(() -> {
            Host host = activeHost;
            if (host != null) host.onCommitSwipedWord(word);
        });
    }

    // Called from JNI (keyboard_bridge.c)
    public static void onReplaceSwipedWord(byte[] utf8) {
        if (utf8 == null || utf8.length == 0) return;
        final String word = new String(utf8, StandardCharsets.UTF_8);
        MAIN.post(() -> {
            Host host = activeHost;
            if (host != null) host.onReplaceSwipedWord(word);
        });
    }

    // Called from JNI (keyboard_bridge.c)
    public static void onDeleteBackward(int count) {
        if (count <= 0) return;
        MAIN.post(() -> {
            Host host = activeHost;
            if (host != null) host.onDeleteBackward(count);
        });
    }

    // Called from JNI (keyboard_bridge.c)
    public static void onDeleteWordBackward() {
        MAIN.post(() -> {
            Host host = activeHost;
            if (host != null) host.onDeleteWordBackward();
        });
    }

    // Called from JNI (keyboard_bridge.c)
    public static void onEnter() {
        MAIN.post(() -> {
            Host host = activeHost;
            if (host != null) host.onEnter();
        });
    }

    // Called from JNI (keyboard_bridge.c)
    public static void onSwitchIme() {
        MAIN.post(() -> {
            Host host = activeHost;
            if (host != null) host.onSwitchIme();
        });
    }

    // Called from JNI (keyboard_bridge.c)
    public static void onHaptic() {
        MAIN.post(() -> {
            Host host = activeHost;
            if (host != null) host.onHaptic();
        });
    }
}
