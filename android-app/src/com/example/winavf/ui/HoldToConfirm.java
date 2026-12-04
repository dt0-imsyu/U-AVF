// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.TextView;

/** Confirms an action only after a sustained press. */
final class HoldToConfirm {
    private static final long HOLD_MS = 500;
    final Label view;
    private final Runnable finish;
    private ValueAnimator animator;
    private boolean holding;

    HoldToConfirm(Label view, Runnable action) {
        this.view = view;
        finish = () -> {
            boolean confirmed = holding && view.isShown() && view.isEnabled() && view.isAttachedToWindow();
            cancel();
            if (confirmed) {
                view.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM);
                action.run();
            }
        };
        view.setOnClickListener(null);
        view.setFocusable(true);
        view.setOnLongClickListener(widget -> { start(); return true; });
        view.setOnTouchListener((widget, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> start();
                case MotionEvent.ACTION_MOVE -> {
                    if (event.getX() < 0 || event.getX() >= view.getWidth()
                            || event.getY() < 0 || event.getY() >= view.getHeight()) cancel();
                }
                case MotionEvent.ACTION_UP -> release();
                case MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> cancel();
                default -> { }
            }
            return true;
        });
        view.setOnKeyListener((widget, key, event) -> {
            if (key != KeyEvent.KEYCODE_ENTER && key != KeyEvent.KEYCODE_DPAD_CENTER
                    && key != KeyEvent.KEYCODE_SPACE) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) start();
            if (event.getAction() == KeyEvent.ACTION_UP) release();
            return true;
        });
        view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View widget) {}
            @Override public void onViewDetachedFromWindow(View widget) { cancel(); }
        });
        view.setOnFocusChangeListener((widget, focused) -> { if (!focused) cancel(); });
    }

    private void start() {
        if (holding || !view.isEnabled()) return;
        holding = true;
        if (animator != null) animator.cancel();
        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setInterpolator(new android.view.animation.LinearInterpolator());
        animator.setDuration(HOLD_MS);
        animator.addUpdateListener(value -> view.setProgress((float) value.getAnimatedValue()));
        animator.start();
        view.postDelayed(finish, HOLD_MS);
    }

    private void release() {
        if (!holding) return;
        holding = false;
        view.removeCallbacks(finish);
        animator.cancel();
        animator = ValueAnimator.ofFloat(view.progress, 0f);
        animator.setDuration(150);
        animator.addUpdateListener(value -> view.setProgress((float) value.getAnimatedValue()));
        animator.start();
    }

    void cancel() {
        holding = false;
        view.removeCallbacks(finish);
        if (animator != null) animator.cancel();
        view.setProgress(0f);
    }

    static final class Label extends TextView {
        private final android.graphics.Path capsule = new android.graphics.Path();
        private final android.graphics.RectF bounds = new android.graphics.RectF();
        private final android.graphics.Paint fill = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private float progress;

        Label(Context context) {
            super(context);
            fill.setColor(0xffa43849);
        }

        void setProgress(float value) {
            progress = value;
            invalidate();
        }

        @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            super.onSizeChanged(width, height, oldWidth, oldHeight);
            bounds.set(0, 0, width, height);
            capsule.reset();
            capsule.addRoundRect(bounds, height/2f, height/2f, android.graphics.Path.Direction.CW);
        }

        @Override protected void onDraw(android.graphics.Canvas canvas) {
            if (progress > 0f) {
                int save = canvas.save();
                canvas.clipPath(capsule);
                canvas.clipRect(0, 0, getWidth()*progress, getHeight());
                canvas.drawRect(bounds, fill);
                canvas.restoreToCount(save);
            }
            super.onDraw(canvas);
        }
    }

}
