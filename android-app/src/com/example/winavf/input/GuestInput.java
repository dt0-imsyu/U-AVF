// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf.input;

import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

/** Translates Android input into guest events. Android views own focus and hit testing. */
public final class GuestInput {
    public static final int POINTER = 1;
    public static final int BUTTON = 2;
    public static final int KEY = 3;
    public static final int SCROLL = 4;
    public static final int START_INSTALLER = 5;
    public static final int RELATIVE_POINTER = 6;

    public interface Sink { void send(int kind, int state, int first, int second); }
    public record Focus(boolean keyboard, boolean shortcut, boolean transitioning) {}

    private final Sink sink;
    private final GuestKeyboard keys;
    private boolean ctrl, alt, shift;
    private int consumedShortcut = KeyEvent.KEYCODE_UNKNOWN;
    private int x = -1, y = -1;
    private long lastMove;

    public GuestInput(Sink sink) {
        this.sink = sink;
        keys = new GuestKeyboard((keysym, down) -> sink.send(KEY, down ? 1 : 0, keysym, 0));
    }

    private static volatile boolean vhfResolved;
    private static java.lang.reflect.Method vhfHandleKey;
    private static java.lang.reflect.Method vhfReleaseAll;
    private static java.lang.reflect.Method vhfSendCad;

    private static void resolveVhf() {
        if (vhfResolved) return;
        try {
            Class<?> cls = Class.forName("com.example.winavf.WindowsVhfKeyboard");
            vhfHandleKey = cls.getMethod("tryHandleKey", KeyEvent.class);
            vhfReleaseAll = cls.getMethod("tryReleaseAll");
            vhfSendCad = cls.getMethod("trySendCtrlAltDel");
        } catch (Throwable ignored) {}
        vhfResolved = true;
    }

    public static boolean tryVhfCtrlAltDel() {
        resolveVhf();
        if (vhfSendCad == null) return false;
        try { return Boolean.TRUE.equals(vhfSendCad.invoke(null)); } catch (Throwable ignored) { return false; }
    }

    private static boolean tryVhfKey(KeyEvent event) {
        resolveVhf();
        if (vhfHandleKey == null) return false;
        try { return Boolean.TRUE.equals(vhfHandleKey.invoke(null, event)); } catch (Throwable ignored) { return false; }
    }

    private static void tryVhfReleaseAll() {
        resolveVhf();
        if (vhfReleaseAll == null) return;
        try { vhfReleaseAll.invoke(null); } catch (Throwable ignored) {}
    }

    public boolean isPanelShortcut(KeyEvent event, int preferredKey) {
        return false;
    }

    public boolean handleKey(KeyEvent event, Focus focus, int preferredKey, Runnable togglePanel) {
        int key = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        boolean up = event.getAction() == KeyEvent.ACTION_UP;
        if (!down && !up) return false;
        updateModifiers(key, down);

        if (up && consumedShortcut == key) {
            consumedShortcut = KeyEvent.KEYCODE_UNKNOWN;
            return true;
        }
        if (key == KeyEvent.KEYCODE_BACK) {
            if (!focus.keyboard() || focus.transitioning() || !isPhysicalKeyboardBack(event)) return false;
            return keys.handle(key, down, event.getMetaState(), 0);
        }
        if (focus.shortcut() && !focus.transitioning() && down && isPanelShortcut(event, preferredKey)) {
            if (event.getRepeatCount() == 0) {
                consumedShortcut = key;
                releaseKeys();
                togglePanel.run();
            }
            return true;
        }
        if (!focus.keyboard() || isPanelShortcut(event, preferredKey)) return false;

        // Route Windows physical & system keys through kernel VHF HID keyboard when connected.
        if (tryVhfKey(event)) return true;

        int meta = event.getMetaState();
        int textMeta = meta & ~(KeyEvent.META_CTRL_MASK | KeyEvent.META_ALT_MASK | KeyEvent.META_META_MASK);
        if (keys.handle(key, down, meta, event.getUnicodeChar(textMeta))) return true;
        // Some layouts only supply a character when the full modifier state is used.
        int fallback = event.getUnicodeChar();
        if (fallback <= 0) return false;
        sink.send(KEY, down ? 1 : 0, fallback, 0);
        return true;
    }

    public void accessibilityKeyReleased(int key) {
        updateModifiers(key, false);
        if (consumedShortcut == key) consumedShortcut = KeyEvent.KEYCODE_UNKNOWN;
        releaseKeys();
    }

    private void updateModifiers(int key, boolean down) {
        switch (key) {
            case KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_CTRL_RIGHT -> ctrl = down;
            case KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_ALT_RIGHT -> alt = down;
            case KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT -> shift = down;
        }
    }

    private static boolean isPhysicalKeyboardBack(KeyEvent event) {
        InputDevice device = event.getDevice();
        return device != null && !device.isVirtual() && device.isExternal()
                && device.getKeyboardType() == InputDevice.KEYBOARD_TYPE_ALPHABETIC
                && event.isFromSource(InputDevice.SOURCE_KEYBOARD);
    }

    public void releaseKeys() {
        keys.releaseAll();
        tryVhfReleaseAll();
    }

    public void captureEnded() {
        releaseKeys();
        ctrl = alt = shift = false;
        consumedShortcut = KeyEvent.KEYCODE_UNKNOWN;
    }

    public void resetPointer() { x = y = -1; }

    public void pointer(int x, int y, int action, long now, long moveInterval) {
        if (action == MotionEvent.ACTION_MOVE) {
            if (x == this.x && y == this.y) return;
            // Zero artificial throttling: forward every unbuffered/historical sample 1:1.
            lastMove = now;
        }
        this.x = x;
        this.y = y;
        sink.send(POINTER, 0, x, y);
        if (action == MotionEvent.ACTION_DOWN) sink.send(BUTTON, 1, 0, 0);
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) sink.send(BUTTON, 0, 0, 0);
    }

    public void relativePointerRaw(int dx, int dy) {
        if (dx == 0 && dy == 0) return;
        sink.send(RELATIVE_POINTER, 0, dx, dy);
    }

    public void relativePointer(int dx, int dy, int width, int height) {
        if (width <= 0 || height <= 0) return;
        if (x < 0 || y < 0) {
            x = width / 2;
            y = height / 2;
        }
        x = Math.max(0, Math.min(width - 1, x + dx));
        y = Math.max(0, Math.min(height - 1, y + dy));
        sink.send(POINTER, 0, x, y);
    }
}
