package com.example.winavf;

import com.example.winavf.input.GuestKeyboard;

import android.accessibilityservice.AccessibilityService;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;
import java.lang.ref.WeakReference;
import java.util.HashSet;
import java.util.Set;

/** Optional, user-enabled keyboard routing. No screen/text retrieval or storage. */
public final class VmKeyboardAccessibilityService extends AccessibilityService {
    private static WeakReference<MainActivity> foreground = new WeakReference<>(null);
    private static volatile boolean connected;
    private final Set<Integer> captured = new HashSet<>();
    private boolean svcCtrl, svcAlt, svcShift;

    static void foreground(MainActivity activity) { foreground = new WeakReference<>(activity); }
    static void background(MainActivity activity) {
        if (foreground.get() == activity) foreground.clear();
    }
    static boolean connected() { return connected; }
    @Override protected void onServiceConnected() {
        connected = true;
        svcCtrl = svcAlt = svcShift = false;
        try {
            var info = getServiceInfo();
            if (info != null) {
                info.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
                setServiceInfo(info);
            }
        } catch (Throwable ignored) {}
        // The system's explicit user enablement is the opt-in. Respect any
        // previously saved OFF setting; write into MainActivity's shared prefs file.
        android.content.SharedPreferences prefs = MainActivity.workspacePreferences(this, MODE_PRIVATE);
        if (!prefs.contains("linux_system_keyboard_capture"))
            prefs.edit().putBoolean("linux_system_keyboard_capture", true).apply();
        OpenAvfHost host = OpenAvfHost.active();
        if (host != null) host.onJavaStateChanged();
    }
    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        // Deliberately do not retrieve nodes, text, screenshots or other apps.
    }
    @Override public void onInterrupt() {
        captured.clear();
        svcCtrl = svcAlt = svcShift = false;
        MainActivity activity = foreground.get();
        if (activity != null) activity.releaseSystemKeyboardCapture();
    }
    @Override public void onDestroy() {
        connected = false;
        captured.clear();
        svcCtrl = svcAlt = svcShift = false;
        MainActivity activity = foreground.get();
        if (activity != null) activity.releaseSystemKeyboardCapture();
        OpenAvfHost host = OpenAvfHost.active();
        if (host != null) host.onJavaStateChanged();
        super.onDestroy();
    }
    private void trackModifier(int code, boolean down) {
        switch (code) {
            case KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_CTRL_RIGHT -> svcCtrl = down;
            case KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_ALT_RIGHT -> svcAlt = down;
            case KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT -> svcShift = down;
        }
    }
    @Override protected boolean onKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        int action = event.getAction();
        if (action == KeyEvent.ACTION_DOWN) trackModifier(code, true);
        else if (action == KeyEvent.ACTION_UP) trackModifier(code, false);

        MainActivity activity = foreground.get();
        InputDevice device = event.getDevice();
        boolean keyboardSource = device != null && !device.isVirtual()
            && event.isFromSource(InputDevice.SOURCE_KEYBOARD);
        boolean physical = keyboardSource && device.isExternal()
            && device.getKeyboardType() == InputDevice.KEYBOARD_TYPE_ALPHABETIC;

        boolean wasCaptured = captured.contains(code);
        if (action == KeyEvent.ACTION_UP && wasCaptured) {
            captured.remove(code);
            if (activity != null) activity.finishCapturedAccessibilityKey(event);
            // Never leak an orphan key-up to One UI after focus loss.
            return true;
        }
        // Always intercept Ctrl+Alt+Shift+Esc (Control Center shortcut) in an active session,
        // even when full system-key capture is toggled off or using an internal POGO/virtual keyboard.
        if (activity != null && action == KeyEvent.ACTION_DOWN
                && activity.runtimePanelShortcut(event, svcCtrl, svcAlt, svcShift)) {
            if (activity.handleAccessibilityPanelShortcut(event)) {
                captured.add(code);
                android.util.Log.i("UAVF-Keys", "Accessibility intercepted panel shortcut code=" + code);
                return true;
            }
        }
        if (!physical || activity == null || !activity.systemKeyboardCaptureActive()
                || action != KeyEvent.ACTION_DOWN) return false;
        int textMeta = event.getMetaState() &
            ~(KeyEvent.META_CTRL_MASK | KeyEvent.META_ALT_MASK | KeyEvent.META_META_MASK);
        boolean supported = GuestKeyboard.isModifier(code) ||
            GuestKeyboard.keysym(code, event.getUnicodeChar(textMeta)) != 0;
        if (!supported) return false; // Volume/power and unmapped system controls remain Android's.
        if (activity.dispatchKeyEvent(event)) {
            captured.add(code);
            return true;
        }
        return false;
    }
}
