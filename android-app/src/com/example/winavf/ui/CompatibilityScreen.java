// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf.ui;

import com.example.winavf.diagnostics.CompatibilityChecks;
import com.example.winavf.diagnostics.CompatibilityChecks.Section;
import com.example.winavf.diagnostics.CompatibilityStatus;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.View;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.widget.TextView;
import android.widget.LinearLayout;

/** Local AVF check and results of the disposable guest. */
public final class CompatibilityScreen extends ScreenLayout {
    private static final int TEXT=0xfff5f5f7, MUTED=0xffa6a7af, BLUE=0xff0a84ff;
    private static final int LEFT=Gravity.START|Gravity.CENTER_VERTICAL;
    private static final int RIGHT=Gravity.END|Gravity.CENTER_VERTICAL;
    private final TextView[] values=new TextView[CompatibilityChecks.LABELS.size()];
    private final TextView[] details=new TextView[CompatibilityChecks.LABELS.size()];
    private final CheckMark[] marks=new CheckMark[CompatibilityChecks.LABELS.size()];
    private final java.util.EnumMap<Section, SectionHeader> headers = new java.util.EnumMap<>(Section.class);
    private final TextView summary;
    private record SectionHeader(TextView status, CheckMark mark, ProgressCard card) {}

    public CompatibilityScreen(Context context,boolean running,CompatibilityStatus status,boolean hasPermissions,
            boolean shareResults,java.util.function.Consumer<Boolean> setSharing,
            Runnable repeat,Runnable proceed,Runnable back,Runnable skip,Runnable permission,Runnable diagnostics) {
        super(context);
        backLink(160,56,back);
        String title=switch(status) {
            case COMPATIBLE -> "Проверенные возможности доступны";
            case NEEDS_WORK -> "Требуется доработка";
            case INCOMPATIBLE -> "Несовместимо";
            case INSUFFICIENT_DATA -> "Недостаточно данных";
        };
        text(running?"Проверка устройства":title,
                160,228,2240,76,64,TEXT,true,LEFT);
        summary=text("Проверка AVF и загрузочной платформы",320,366,1920,72,26,MUTED,false,LEFT);
        shape(320,456,1920,620,0x50181922,0x20ffffff,32);
        var scroll=new android.widget.ScrollView(context);
        scroll.setFillViewport(false);
        var rows=new android.widget.LinearLayout(context);
        rows.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad=(int)(9*getResources().getDisplayMetrics().density);
        rows.setPadding(pad,pad,pad,pad);
        scroll.addView(rows);
        widget(scroll,344,468,1872,596);
        for (Section section : Section.values()) {
            var card=new ProgressCard(context, pad * 1.5f);
            card.setOrientation(android.widget.LinearLayout.VERTICAL);
            card.setPadding(pad,pad/3,pad,pad/3);
            var motion=new android.animation.LayoutTransition();
            motion.setDuration(160);
            motion.setAnimateParentHierarchy(false);
            card.setLayoutTransition(motion);
            var header = new LinearLayout(context);
            header.setGravity(Gravity.CENTER_VERTICAL);
            header.setPadding(0,pad/2,0,pad/2);
            var sectionMark = new CheckMark(context);
            header.addView(sectionMark,new LinearLayout.LayoutParams(pad*2,pad*2));
            var titleView = new TextView(context);
            titleView.setText(UiLanguage.text(section.title));
            titleView.setTextColor(TEXT);titleView.setTextSize(15);
            titleView.setPadding(pad,0,pad,0);
            header.addView(titleView,new LinearLayout.LayoutParams(0,-2,1));
            var statusView = new TextView(context);
            statusView.setTextSize(12);statusView.setTextColor(MUTED);
            header.addView(statusView,new LinearLayout.LayoutParams(-2,-2));
            var disclosure = new DisclosureIcon(context);
            header.addView(disclosure,new LinearLayout.LayoutParams(pad*3,pad*2));
            card.addView(header,new LinearLayout.LayoutParams(-1,-2));
            headers.put(section,new SectionHeader(statusView,sectionMark,card));
            var body = new LinearLayout(context);
            body.setOrientation(LinearLayout.VERTICAL);
            body.setVisibility(GONE);
            click(header,()->{
                boolean expanded=body.getVisibility()!=VISIBLE;
                body.setVisibility(expanded?VISIBLE:GONE);
                header.setSelected(expanded);
                disclosure.setExpanded(expanded);
            });
            for (int i : section.checks) addCheck(body, i, pad, hasPermissions, permission);
            card.addView(body,new LinearLayout.LayoutParams(-1,-2));
            var cardParams=new LinearLayout.LayoutParams(-1,-2);
            cardParams.bottomMargin=pad/2;
            rows.addView(card,cardParams);
        }
        if(!running) {
            String label="Отправлять результаты";
            text(label,1440,1092,680,80,28,TEXT,false,RIGHT);
            ToggleView toggle=new ToggleView(context,shareResults);
            widget(toggle,2150,1104,90,56);
            View target=new View(context);
            target.setContentDescription(label);
            target.setSelected(shareResults);
            target.setStateDescription(UiLanguage.text(shareResults?"Включено":"Выключено"));
            widget(target,1440,1092,800,80);
            click(target,()->{
                boolean enabled=!target.isSelected();
                setSharing.accept(enabled);
                target.setSelected(enabled);
                target.setStateDescription(UiLanguage.text(enabled?"Включено":"Выключено"));
                toggle.checked(enabled);
            });
        }
        if(!running && status==CompatibilityStatus.COMPATIBLE) {
            action("На главную","c4173",320,300,proceed);
            button("Повторить",660,1208,320,96,34,TEXT,0,0,0,repeat);
        }
        else if(!running) {
            action("Повторить","955ba",320,300,repeat);
            button("Пропустить проверку…",660,1208,480,96,34,TEXT,0,0,0,skip);
        }
        if(!running)outlineAction("Диагностика",1840,1208,400,96,32,diagnostics);
    }

    private void addCheck(LinearLayout body, int index, int pad, boolean hasPermissions, Runnable permission) {
        Context context = getContext();
        var row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0,pad/2,0,pad/2);
        marks[index] = new CheckMark(context);
        row.addView(marks[index],new LinearLayout.LayoutParams(pad*2,pad*2));
        var name = new TextView(context);
        name.setText(UiLanguage.text(CompatibilityChecks.LABELS.get(index)));
        name.setTextColor(TEXT);name.setTextSize(13);name.setPadding(pad,0,pad,0);
        row.addView(name,new LinearLayout.LayoutParams(0,-2,1));
        values[index] = new TextView(context);
        values[index].setTextColor(MUTED);values[index].setTextSize(12);
        values[index].setGravity(Gravity.END);
        row.addView(values[index],new LinearLayout.LayoutParams(-2,-2));
        if (index == CompatibilityChecks.AVF_PERMISSIONS && !hasPermissions) {
            click(row, permission);
            row.setContentDescription(UiLanguage.text("Доступ к виртуализации"));
        }
        var detail = new TextView(context);
        details[index] = detail;
        detail.setTextColor(MUTED);detail.setTextSize(12);
        detail.setPadding(pad*3,0,pad,pad/2);
        detail.setVisibility(GONE);
        body.addView(row,new LinearLayout.LayoutParams(-1,-2));
        body.addView(detail,new LinearLayout.LayoutParams(-1,-2));
    }

    private static boolean passed(String value) {
        return value.startsWith("Passed") || value.startsWith("PASS");
    }

    private static boolean failed(String value) {
        return value.startsWith("Failed") || value.startsWith("FAIL") || value.startsWith("TIMEOUT")
                || value.startsWith("UNSUPPORTED");
    }

    public void results(boolean running, String[] results) {
        for (Section section : Section.values()) {
            int observed = 0;
            boolean hasFailure = false;
            for (int index : section.checks) {
                String value = results[index];
                boolean passed = passed(value), failed = failed(value);
                if (passed || failed) observed++;
                hasFailure |= failed;
                marks[index].show(passed ? 1 : failed ? -1 : 0);
                String label = value.startsWith("UNSUPPORTED") ? "Не поддерживается" : passed ? "Пройдено"
                        : failed ? (index == CompatibilityChecks.AVF_PERMISSIONS ? "Нужен доступ"
                            : value.startsWith("TIMEOUT") ? "Время истекло" : "Ошибка")
                        : running && value.equals("Waiting") ? "Ожидание" : "Не проверена";
                values[index].setText(UiLanguage.text(label));
                int separator = value.indexOf(" · ");
                String evidence = separator < 0 || value.endsWith("NOT_YET_OBSERVED")
                        ? "" : value.substring(separator + 3);
                details[index].setText(evidence);
                details[index].setVisibility(evidence.isEmpty() ? GONE : VISIBLE);
            }
            int total = section.checks.length;
            boolean checked = total != 0 && observed == total;
            var header = headers.get(section);
            header.mark().show(hasFailure ? -1 : checked ? 1 : 0);
            String label = hasFailure ? "Ошибка" : checked ? "Пройдено" : observed > 0
                    ? running ? "Проверяем…" : "Частично проверено"
                    : running && total > 0 ? "Ожидание" : "Не проверено";
            String progress = total == 0 ? "" : "  " + observed + "/" + total;
            header.status().setText(UiLanguage.text(label) + progress);
            header.card().setProgress(total == 0 ? 0f : (float) observed / total, hasFailure);
        }
    }

    public void summary(String value) { summary.setText(value); }

    private static final class ProgressCard extends LinearLayout {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF bounds = new RectF();
        private final Path outline = new Path();
        private final ValueAnimator animation = new ValueAnimator();
        private final float radius;
        private final int accent;
        private float progress;
        private float target;
        private boolean failed;

        ProgressCard(Context context, float radius) {
            super(context);
            this.radius = radius;
            accent = ProductAppearance.accent(context);
            var glass = ProductAppearance.matte(ProductAppearance.theme(context), 0xff27282e);
            glass.setCornerRadius(radius);
            setBackground(GlassWallpaper.behind(this, glass, radius));
            setWillNotDraw(false);
            animation.setDuration(220);
            animation.setInterpolator(new AccelerateDecelerateInterpolator());
            animation.addUpdateListener(animator -> {
                progress = (float) animator.getAnimatedValue();
                invalidate();
            });
        }

        void setProgress(float fraction, boolean failed) {
            if (this.failed != failed) {
                this.failed = failed;
                invalidate();
            }
            if (target == fraction) return;
            animation.cancel();
            target = fraction;
            if (!isAttachedToWindow()) {
                progress = target;
                invalidate();
                return;
            }
            animation.setFloatValues(progress, target);
            animation.start();
        }

        @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            super.onSizeChanged(width, height, oldWidth, oldHeight);
            bounds.set(.5f, .5f, width - .5f, height - .5f);
            outline.reset();
            outline.addRoundRect(bounds, radius, radius, Path.Direction.CW);
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            paint.setStyle(Paint.Style.FILL);
            if (progress > 0f) {
                int clipped = canvas.save();
                canvas.clipPath(outline);
                float width = getWidth() * progress;
                int color = failed ? 0xfff9a9b8 : accent;
                paint.setColor((color & 0x00ffffff) | 0x46000000);
                if (getLayoutDirection() == LAYOUT_DIRECTION_RTL)
                    canvas.drawRect(getWidth() - width, 0, getWidth(), getHeight(), paint);
                else
                    canvas.drawRect(0, 0, width, getHeight(), paint);
                canvas.restoreToCount(clipped);
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1f);
            paint.setColor(0x32ffffff);
            canvas.drawPath(outline, paint);
        }

        @Override protected void onDetachedFromWindow() {
            animation.cancel();
            progress = target;
            super.onDetachedFromWindow();
        }
    }

    private static final class DisclosureIcon extends View {
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path chevron = new Path();
        private final ValueAnimator rotation = new ValueAnimator();
        private float angle;
        private float targetAngle;

        DisclosureIcon(Context context) {
            super(context);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            stroke.setColor(MUTED);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
            rotation.setDuration(180);
            rotation.setInterpolator(new AccelerateDecelerateInterpolator());
            rotation.addUpdateListener(animator -> {
                angle = (float) animator.getAnimatedValue();
                invalidate();
            });
        }

        void setExpanded(boolean expanded) {
            rotation.cancel();
            targetAngle = expanded ? 180f : 0f;
            rotation.setFloatValues(angle, targetAngle);
            rotation.start();
        }

        @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            float size = Math.min(width, height);
            float dx = size * .23f, dy = size * .125f;
            stroke.setStrokeWidth(size * .085f);
            chevron.reset();
            chevron.moveTo(-dx, -dy);
            chevron.lineTo(0, dy);
            chevron.lineTo(dx, -dy);
        }

        @Override protected void onDraw(Canvas canvas) {
            int saved = canvas.save();
            canvas.translate(getWidth() / 2f, getHeight() / 2f);
            canvas.rotate(angle);
            canvas.drawPath(chevron, stroke);
            canvas.restoreToCount(saved);
        }

        @Override protected void onDetachedFromWindow() {
            rotation.cancel();
            angle = targetAngle;
            super.onDetachedFromWindow();
        }
    }

    private static final class CheckMark extends View {
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        private int state;

        CheckMark(Context context) {
            super(context);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            paint.setStrokeCap(Paint.Cap.ROUND);
        }

        void show(int value) {
            if(state!=value) {state=value;invalidate();}
        }

        @Override protected void onDraw(Canvas canvas) {
            float size=Math.min(getWidth(),getHeight());
            float x=getWidth()/2f,y=getHeight()/2f;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(state==1?0xff203a34:state==-1?0xff482e37:0xff2b2d33);
            canvas.drawCircle(x,y,size*.47f,paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(size*.062f);
            paint.setColor(state==1?0xff82dfba:state==-1?0xfff9a9b8:0xff9297a3);
            if(state==1) {
                canvas.drawLine(x-size*.19f,y,x-size*.05f,y+size*.13f,paint);
                canvas.drawLine(x-size*.05f,y+size*.13f,x+size*.21f,y-size*.16f,paint);
            } else if(state==-1) {
                float d=size*.145f;
                canvas.drawLine(x-d,y-d,x+d,y+d,paint);
                canvas.drawLine(x-d,y+d,x+d,y-d,paint);
            } else {
                canvas.drawLine(x-size*.13f,y,x+size*.13f,y,paint);
            }
        }
    }

    private void action(String label,String glyph,int x,int width,Runnable action) {
        shape(x,1208,width,96,BLUE,0,48);
        asset("v12/"+glyph+"-svg.png",x+36,1236,40,40);
        text(label,x+92,1208,width-104,96,32,TEXT,true,LEFT);
        View target=new View(getContext());
        target.setContentDescription(label);
        widget(target,x,1208,width,96);
        click(target,action);
    }
}
