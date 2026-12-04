// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf.ui;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;

final class StrokeIcon extends Drawable {
    enum Kind { CHECKLIST, FILE_CHECK, LOCK, INFO, MESSAGE, EXTERNAL, RENAME, SETTINGS, REINSTALL, DELETE, CLOSE,
        PLAY, FOLDER, DOWNLOAD, MEMORY, CPU, CHECK, CHOICE }

    private final Kind kind;
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);

    StrokeIcon(Kind kind,int color) {
        this.kind=kind;
        paint.setColor(color);
        paint.setStrokeWidth(1.75f);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
    }

    @Override public void draw(Canvas canvas) {
        int save=canvas.save();
        var bounds=getBounds();
        canvas.translate(bounds.left,bounds.top);
        canvas.scale(bounds.width()/24f,bounds.height()/24f);
        switch(kind) {
            case CHECKLIST -> {
                canvas.drawRoundRect(4,3,20,21,2,2,paint);
                line(canvas,7.5f,9,9,10.5f,11,8);
                line(canvas,7.5f,15,9,16.5f,11,14);
                line(canvas,14,9,17,9);
                line(canvas,14,15,17,15);
            }
            case FILE_CHECK -> {
                line(canvas,17.5f,7,13,2.5f,5,2.5f,5,21.5f,19,21.5f,19,8,13,8,13,2.5f);
                line(canvas,8.5f,15,11,17.5f,15.5f,12);
            }
            case LOCK -> {
                canvas.drawRoundRect(4.5f,10,19.5f,21,2.5f,2.5f,paint);
                line(canvas,8,10,8,7);
                canvas.drawArc(8,3,16,11,180,180,false,paint);
                line(canvas,16,7,16,10);
                line(canvas,12,14.5f,12,17);
            }
            case INFO -> {
                canvas.drawCircle(12,12,9,paint);
                line(canvas,12,11,12,16);
                canvas.drawPoint(12,7.8f,paint);
            }
            case MESSAGE -> {
                line(canvas,4,4,20,4,20,17,10,17,4,21,4,4);
                line(canvas,8,8.5f,16,8.5f);
                line(canvas,8,12.5f,13,12.5f);
            }
            case EXTERNAL -> line(canvas,6,18,18,6,10,6,18,6,18,14);
            case RENAME -> {
                line(canvas,4,20,5,15,16,4,20,8,9,19,4,20);
                line(canvas,14,6,18,10);
            }
            case SETTINGS -> {
                line(canvas,4,6,9,6); line(canvas,13,6,20,6);
                line(canvas,4,12,14,12); line(canvas,18,12,20,12);
                line(canvas,4,18,6,18); line(canvas,10,18,20,18);
                canvas.drawCircle(11,6,2,paint);
                canvas.drawCircle(16,12,2,paint);
                canvas.drawCircle(8,18,2,paint);
            }
            case REINSTALL -> {
                canvas.drawArc(4,4,20,20,-145,305,false,paint);
                line(canvas,4,4,4,9,9,9);
            }
            case DELETE -> {
                line(canvas,4,6,20,6); line(canvas,9,6,9,3,15,3,15,6);
                line(canvas,6,7,7,21,17,21,18,7);
                line(canvas,10,10,10,17); line(canvas,14,10,14,17);
            }
            case CLOSE -> {
                line(canvas,6,6,18,18);
                line(canvas,18,6,6,18);
            }
            case PLAY -> line(canvas,8,4,20,12,8,20,8,4);
            case CHECK -> line(canvas,5,12,10,17,19,7);
            case CHOICE -> canvas.drawCircle(12,12,6,paint);
            case FOLDER -> line(canvas,3,20,3,5,10,5,13,8,21,8,21,20,3,20);
            case DOWNLOAD -> {
                line(canvas,12,3,12,15); line(canvas,7,10,12,15,17,10);
                line(canvas,4,15,4,21,20,21,20,15);
            }
            case MEMORY -> {
                canvas.drawRoundRect(3,6,21,16,2,2,paint);
                line(canvas,7,10,10,10); line(canvas,14,10,17,10);
                for (int x=6; x<=18; x+=4) line(canvas,x,16,x,20);
            }
            case CPU -> {
                canvas.drawRoundRect(6,6,18,18,2,2,paint);
                canvas.drawRect(10,10,14,14,paint);
                for (int n=9; n<=15; n+=3) {
                    line(canvas,n,3,n,6); line(canvas,n,18,n,21);
                    line(canvas,3,n,6,n); line(canvas,18,n,21,n);
                }
            }
        }
        canvas.restoreToCount(save);
    }

    private void line(Canvas canvas,float... points) {
        Path path=new Path();
        path.moveTo(points[0],points[1]);
        for(int i=2;i<points.length;i+=2) path.lineTo(points[i],points[i+1]);
        canvas.drawPath(path,paint);
    }

    @Override public void setAlpha(int alpha) { paint.setAlpha(alpha);invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter);invalidateSelf(); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
