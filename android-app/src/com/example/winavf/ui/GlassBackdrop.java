// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf.ui;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.FrameLayout;

/** Clips a blurred snapshot of the app page to the measured popup bounds. */
final class GlassBackdrop {
    private GlassBackdrop() {}

    static View wrap(Context context, View content, int radius) {
        View backdrop = capture(context, radius);
        if (backdrop == null) return content;
        FrameLayout layers = new FrameLayout(context) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                super.onMeasure(widthSpec, heightSpec);
                backdrop.measure(MeasureSpec.makeMeasureSpec(getMeasuredWidth(), MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(getMeasuredHeight(), MeasureSpec.EXACTLY));
            }
        };
        layers.addView(backdrop, new FrameLayout.LayoutParams(-1, -1));
        layers.addView(content, new FrameLayout.LayoutParams(-1, -2));
        return layers;
    }

    private static View capture(Context context, int radius) {
        if (!(context instanceof android.app.Activity activity)) return null;
        View scene = activity.getWindow().getDecorView();
        int width = scene.getWidth(), height = scene.getHeight();
        if (width <= 0 || height <= 0 || !scene.isHardwareAccelerated()) return null;
        // Capture the app page before the popup is attached. The bitmap stays local to the window.
        var pixels = android.graphics.Bitmap.createBitmap((width + 3) / 4, (height + 3) / 4,
                android.graphics.Bitmap.Config.ARGB_8888);
        var capture = new android.graphics.Canvas(pixels);
        capture.scale((float) pixels.getWidth() / width, (float) pixels.getHeight() / height);
        try {
            scene.draw(capture);
        } catch (IllegalArgumentException unsupported) {
            return null;
        }
        int[] origin = new int[2];
        scene.getLocationOnScreen(origin);
        View backdrop = new View(context) {
            private final int[] location = new int[2];
            private final android.graphics.RectF area = new android.graphics.RectF();
            private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);

            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                // The glass follows the size selected by the content card.
                setMeasuredDimension(resolveSize(0, widthSpec), resolveSize(0, heightSpec));
            }

            @Override protected void onDraw(android.graphics.Canvas canvas) {
                getLocationOnScreen(location);
                float left = origin[0] - location[0], top = origin[1] - location[1];
                area.set(left, top, left + width, top + height);
                canvas.drawBitmap(pixels, null, area, paint);
            }
        };
        backdrop.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        var outline = new GradientDrawable();
        outline.setColor(0x01000000);
        outline.setCornerRadius(radius);
        backdrop.setBackground(outline);
        backdrop.setClipToOutline(true);
        float blurRadius = 18 * context.getResources().getDisplayMetrics().density;
        backdrop.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(blurRadius, blurRadius,
                android.graphics.Shader.TileMode.CLAMP));
        return backdrop;
    }
}
