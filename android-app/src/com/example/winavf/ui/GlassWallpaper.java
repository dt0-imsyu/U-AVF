// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.view.View;

/** Draws one cached, blurred copy of the page wallpaper beneath neutral surfaces. */
final class GlassWallpaper extends BitmapDrawable {
    private static final java.util.WeakHashMap<Bitmap, Bitmap> BLURRED = new java.util.WeakHashMap<>();
    private static final int[] WEIGHTS = {1, 4, 6, 4, 1};
    private final RectF area = new RectF();
    private Bitmap previous;
    private long fadeStarted;
    private static final long FADE_MS = 260;

    GlassWallpaper(Context context, Bitmap bitmap) {
        super(context.getResources(), bitmap);
        setFilterBitmap(true);
    }

    void fadeFrom(Bitmap bitmap) {
        previous = bitmap;
        fadeStarted = android.os.SystemClock.uptimeMillis();
        invalidateSelf();
    }

    @Override public void draw(Canvas canvas) {
        Rect bounds = getBounds();
        int saved = canvas.save();
        canvas.clipRect(bounds);
        canvas.drawColor(0xff101113);
        int alpha = getPaint().getAlpha();
        if (previous != null) {
            float progress = Math.min(1f, (android.os.SystemClock.uptimeMillis() - fadeStarted) / (float) FADE_MS);
            if (progress < 1f) {
                fit(area, previous, bounds.left, bounds.top, bounds.width(), bounds.height());
                canvas.drawBitmap(previous, null, area, getPaint());
                getPaint().setAlpha(Math.round(alpha * progress));
                invalidateSelf();
            } else previous = null;
        }
        fit(area, getBitmap(), bounds.left, bounds.top, bounds.width(), bounds.height());
        canvas.drawBitmap(getBitmap(), null, area, getPaint());
        getPaint().setAlpha(alpha);
        canvas.restoreToCount(saved);
    }

    static Drawable behind(View surface, Drawable tint, float radius) {
        return new LayerDrawable(new Drawable[]{new Frost(surface, radius), tint}) {
            @Override public void getOutline(Outline outline) { tint.getOutline(outline); }
        };
    }

    private static void fit(RectF result, Bitmap bitmap, float x, float y, int width, int height) {
        float scale = Math.max((float) width / bitmap.getWidth(), (float) height / bitmap.getHeight());
        float w = bitmap.getWidth() * scale, h = bitmap.getHeight() * scale;
        float left = x + (width - w) / 2f, top = y + (height - h) / 2f;
        result.set(left, top, left + w, top + h);
    }

    private static Bitmap blur(Bitmap original) {
        int width = Math.min(192, original.getWidth());
        int height = Math.max(1, Math.round((float) original.getHeight() * width / original.getWidth()));
        Bitmap sample = Bitmap.createScaledBitmap(original, width, height, true);
        int[] pixels = new int[width * height], horizontal = new int[pixels.length];
        sample.getPixels(pixels, 0, width, 0, 0, width, height);
        smooth(pixels, horizontal, width, height, true);
        smooth(horizontal, pixels, width, height, false);
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888);
    }

    private static void smooth(int[] from, int[] to, int width, int height, boolean alongX) {
        for (int y = 0; y < height; ++y) {
            for (int x = 0; x < width; ++x) {
                int red = 0, green = 0, blue = 0;
                for (int tap = -2; tap <= 2; ++tap) {
                    int px = alongX ? Math.max(0, Math.min(width - 1, x + tap)) : x;
                    int py = alongX ? y : Math.max(0, Math.min(height - 1, y + tap));
                    int color = from[py * width + px], weight = WEIGHTS[tap + 2];
                    red += ((color >> 16) & 255) * weight;
                    green += ((color >> 8) & 255) * weight;
                    blue += (color & 255) * weight;
                }
                to[y * width + x] = 0xff000000 | (red / 16 << 16) | (green / 16 << 8) | blue / 16;
            }
        }
    }

    private static final class Frost extends Drawable {
        private final View surface;
        private final float radius;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint underlay = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF area = new RectF();
        private final Path clip = new Path();
        private final Matrix transform = new Matrix();
        private final int[] location = new int[2], origin = new int[2];
        private Bitmap sample;
        private BitmapShader shader;

        Frost(View surface, float radius) {
            this.surface = surface;
            this.radius = radius;
            // The guest display has no wallpaper to sample and can be entirely white.
            underlay.setColor(0xb8000000);
        }

        @Override protected void onBoundsChange(Rect bounds) {
            clip.reset();
            clip.addRoundRect(bounds.left, bounds.top, bounds.right, bounds.bottom, radius, radius, Path.Direction.CW);
        }

        @Override public void draw(Canvas canvas) {
            View page = surface;
            while (!(page.getBackground() instanceof GlassWallpaper)) {
                if (!(page.getParent() instanceof View parent)) {
                    canvas.drawPath(clip, underlay);
                    return;
                }
                page = parent;
            }
            GlassWallpaper wallpaper = (GlassWallpaper) page.getBackground();
            Bitmap softened = BLURRED.computeIfAbsent(wallpaper.getBitmap(), GlassWallpaper::blur);
            if (sample != softened) {
                sample = softened;
                shader = new BitmapShader(sample, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                paint.setShader(shader);
            }
            page.getLocationInWindow(origin);
            surface.getLocationInWindow(location);
            Rect bounds = wallpaper.getBounds();
            fit(area, wallpaper.getBitmap(), origin[0] - location[0] + bounds.left,
                    origin[1] - location[1] + bounds.top, bounds.width(), bounds.height());
            transform.setScale(area.width() / sample.getWidth(), area.height() / sample.getHeight());
            transform.postTranslate(area.left, area.top);
            shader.setLocalMatrix(transform);
            canvas.drawPath(clip, paint);
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
