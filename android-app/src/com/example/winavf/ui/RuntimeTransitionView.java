// SPDX-License-Identifier: LicenseRef-UAVF-1.0
// Copyright (c) 2026 U-AVF project owner (GitHub: dt0-imsyu).
package com.example.winavf.ui;

import com.example.winavf.runtime.RuntimeTransition;

import android.content.Context;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** Boot and power transitions driven by observed runtime events. */
public final class RuntimeTransitionView extends FrameLayout {
    private static final int CANVAS=0xff101113, SURFACE=0xff1c1d20, LINE=0xff3a3c42;
    private static final int PRIMARY=0xfff5f5f7, SECONDARY=0xffa6a7af, ACCENT=0xff0a84ff;
    private static final int START=Gravity.START|Gravity.CENTER_VERTICAL;
    private static final String[] BOOT_EVENTS={"Start requested","Virtual machine created","UEFI started",
        "Linux kernel","systemd userspace","GDM started","Display connected","Desktop presented"};
    private static final String[] BOOT_LABELS={"Запрос отправлен","Создание виртуальной машины","Запуск UEFI",
        "Загрузка ядра","Запуск служб","Подключение дисплея…","Ожидание первого кадра…","Рабочий стол готов"};
    private final RuntimeTransition model;
    private final BooleanSupplier windows;
    private final Runnable stopGuest,returnHome,reportAndExit;
    private ScreenLayout canvas;
    private TextView heading,detail;
    private StepProgressView progress;
    private View bootCard;
    private TextView waitAction,launchStop,waitHint;
    private HoldToConfirm.Label cancelAction;
    private View powerIcon;
    private HoldToConfirm holdAction;
    private boolean confirmingStop;
    private boolean bootActionsVisible;
    private String currentLayout="";
    private boolean forceAllowed=true;
    private boolean hiding;

    public RuntimeTransitionView(Context context,RuntimeTransition model,BooleanSupplier windows,
                          Runnable stopGuest,Runnable returnHome,Runnable reportAndExit) {
        super(context);
        this.model=model;this.windows=windows;this.returnHome=returnHome;
        this.stopGuest=stopGuest;
        this.reportAndExit=reportAndExit;
        setBackgroundColor(CANVAS);setClickable(true);setFocusable(true);
        setVisibility(GONE);
    }

    public void refresh() {
        if(!model.visible()){hide();return;}
        boolean opening=getVisibility()!=VISIBLE || hiding;
        if(hiding){animate().cancel();hiding=false;}
        setAlpha(1f);
        setVisibility(VISIBLE);bringToFront();
        long now=SystemClock.elapsedRealtime();
        boolean win=windows.getAsBoolean();
        String os=win?"Windows":"Ubuntu";
        RuntimeTransition.Mode mode=model.mode(), operation=model.operation();
        boolean waiting=model.waiting(now,win);
        boolean reconnect=operation==RuntimeTransition.Mode.DISPLAY_RECONNECT;
        String layout=mode==RuntimeTransition.Mode.ERROR?"error":
            reconnect?"reconnect":
            operation==RuntimeTransition.Mode.SHUTDOWN?"shutdown":
            "boot";
        boolean storageFailure=mode==RuntimeTransition.Mode.ERROR && RuntimeTransition.isStorageFailure(model.detail());
        String key=layout+":"+operation+":"+os+":"+ProductAppearance.theme(getContext())+":"+model.generation()+":"+storageFailure;
        if(!key.equals(currentLayout)){currentLayout=key;build(layout,win,storageFailure);opening=true;}
        if(opening) PageMotion.showPanel(canvas);
        Map<String,String> events=model.events();
        if("shutdown".equals(layout)) {
            update(heading,UiLanguage.format("Завершаем %s",os));
            boolean stopped=events.containsKey("VM stopped");
            progress.complete(stopped);
            String stage=stopped?UiLanguage.text("VM остановлена"):waiting
                    ?UiLanguage.format("%s завершает работу дольше обычного",os):UiLanguage.text("Остановка гостя");
            update(detail,stage);
            return;
        }
        if("boot".equals(layout) || "reconnect".equals(layout)) {
            boolean complete=mode==RuntimeTransition.Mode.COMPLETE;
            boolean reboot=operation==RuntimeTransition.Mode.REBOOT;
            boolean reconnecting=reconnect || (win && events.containsKey("Windows display reconnecting"));
            boolean install=win && events.containsKey("Windows installation");
            boolean setup=install || (win && events.containsKey("Windows setup"));
            boolean waitingForWindowsFrame=win && events.containsKey("Windows kernel")
                    && !events.containsKey("Display connected");
            String ready=setup?"Экран установки подключён":win?"Экран Windows подключён":"Рабочий стол готов";
            String title=complete?ready:reboot?"Перезапускаем %s":reconnecting?"Подключаем экран %s":
                    install?"Установка Windows":setup?"Запускаем WinPE":"Запускаем %s";
            update(heading,title.contains("%s")?UiLanguage.format(title,os):UiLanguage.text(title));
            int last=-1;
            for(int i=0;i<BOOT_EVENTS.length;i++)if(events.containsKey(BOOT_EVENTS[i]))last=i;
            progress.complete(complete);
            String stage=complete?ready:reconnect
                    ?waiting?"Подключение экрана занимает больше времени":"Ожидание первого кадра…"
                    :waitingForWindowsFrame
                    ?waiting?"Видеопоток Windows ещё не подключён":"Ожидание изображения Windows…"
                    :waiting
                    ?reboot?"%s перезапускается дольше обычного":reconnecting?"Подключение экрана занимает больше времени":
                     install?"Подготовка установки занимает больше времени":"%s запускается дольше обычного"
                    :win && events.containsKey("Virtual machine created") && !events.containsKey("Windows kernel")
                    ?"Ожидание запуска Windows…":last<0?"Подготовка запуска…":BOOT_LABELS[last];
            waitHint.setText(win && model.windowsPostInstall() && !complete
                    ? UiLanguage.text("Первые запуски после установки могут занять 5–10 минут.") : "");
            boolean canStop = !complete && forceAllowed;
            if (!canStop) confirmingStop = false;
            launchStop.setVisibility(canStop ? VISIBLE : GONE);
            powerIcon.setVisibility(canStop ? VISIBLE : GONE);
            update(waitAction, UiLanguage.text(confirmingStop ? "Отмена" : "Ждать"));
            update(detail, confirmingStop ? UiLanguage.text("Вы хотите остановить запуск?")
                    : stage.contains("%s") ? UiLanguage.format(stage,os) : UiLanguage.text(stage));
            showBootActions(canStop && (waiting || confirmingStop));
            return;
        }
        if("error".equals(layout)) {
            update(heading,UiLanguage.format(reconnect?"Не удалось восстановить изображение %s":
                operation==RuntimeTransition.Mode.SHUTDOWN?"Не удалось завершить %s":
                operation==RuntimeTransition.Mode.REBOOT?"Не удалось перезапустить %s":"Не удалось запустить %s",os));
            update(detail,model.detail());
            if (holdAction != null) holdAction.view.setEnabled(forceAllowed);
            return;
        }
    }

    private void build(String layout,boolean win,boolean storageFailure) {
        closeStopConfirmation();
        holdAction = null;
        removeAllViews();
        canvas=new ScreenLayout(getContext());
        setBackground(ScreenLayout.wallpaper(getContext()));
        addView(canvas,new LayoutParams(-1,-1));
        boolean shuttingDown="shutdown".equals(layout);
        if("boot".equals(layout)||"reconnect".equals(layout)||shuttingDown) {
            bootCard=canvas.shape(800,580,960,440,SURFACE,LINE,40);
            canvas.asset(win?"v12/efef3-svg.png":"v12/d6129-svg.png",1232,628,96,96)
                .setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            heading=canvas.text("",848,748,864,58,46,PRIMARY,true,Gravity.CENTER);
            progress=new StepProgressView(getContext());
            canvas.widget(progress,848,846,864,16);
            detail=canvas.text("",848,894,864,42,26,SECONDARY,false,Gravity.CENTER);
            if (!shuttingDown) {
                bootActionsVisible=false;
                waitHint=canvas.text("",848,944,864,56,25,SECONDARY,false,Gravity.CENTER);
                launchStop=canvas.button("",1644,608,84,82,42,PRIMARY,0xff303238,LINE,26,this::confirmStop);
                launchStop.setContentDescription(UiLanguage.text("Остановить запуск"));
                powerIcon=new PowerIcon(getContext());
                canvas.widget(powerIcon,1666,629,40,40);
                powerIcon.setOnClickListener(view -> confirmStop());
                waitAction=canvas.button("Ждать",848,1012,420,82,30,PRIMARY,ACCENT,0,28,()->{
                    if (!confirmingStop) model.keepWaiting(SystemClock.elapsedRealtime());
                    confirmingStop=false;
                    refresh();
                });
                cancelAction=holdButton(1292,1012,420,82);
                holdAction=new HoldToConfirm(cancelAction,this::stopCurrentGuest);
                waitAction.setVisibility(INVISIBLE);
                cancelAction.setVisibility(INVISIBLE);
            }
            return;
        }
        bootCard=canvas.shape(570,437,1420,660,SURFACE,LINE,40);
        canvas.shape(630,495,84,84,0xff492d30,0,42);
        canvas.text("!",630,495,84,84,48,0xffffada7,true,Gravity.CENTER);
        heading=canvas.text("",745,493,1175,93,47,PRIMARY,true,START);
        canvas.shape(630,633,1300,198,0xff242529,LINE,24);
        detail=canvas.text("",664,654,1232,155,31,SECONDARY,false,START);
        if (forceAllowed) {
            canvas.button("Выйти",820,897,440,88,31,PRIMARY,ACCENT,0,44,returnHome);
            HoldToConfirm.Label stop=holdButton(1300,897,440,88);
            holdAction=new HoldToConfirm(stop,this::stopCurrentGuest);
        } else if (storageFailure) {
            canvas.button("Выйти",1080,897,400,88,31,PRIMARY,ACCENT,0,44,returnHome);
        } else {
            canvas.button("Выйти",810,897,400,88,31,PRIMARY,0xff303238,LINE,44,returnHome);
            canvas.button("Сообщить и выйти",1250,897,500,88,31,PRIMARY,ACCENT,0,44,reportAndExit);
            canvas.text("Отчёт содержит код ошибки и анонимный ID установки.",664,1002,1232,56,23,
                    SECONDARY,false,Gravity.CENTER);
        }
    }

    private HoldToConfirm.Label holdButton(int x, int y, int width, int height) {
        return canvas.button(new HoldToConfirm.Label(getContext()), "Удерживайте для остановки",
                x,y,width,height,27,PRIMARY,0xff492d30,0,()->{});
    }

    private void showBootActions(boolean visible) {
        cancelAction.setEnabled(forceAllowed);
        if (!visible && holdAction != null) holdAction.cancel();
        if(visible==bootActionsVisible)return;
        bootActionsVisible=visible;
        bootCard.setPivotY(0);
        bootCard.animate().scaleY(visible?1.23f:1f).setDuration(200).start();
        animateBootAction(waitAction,visible);
        animateBootAction(cancelAction,visible);
    }

    private void confirmStop() {
        if (!forceAllowed || confirmingStop) return;
        confirmingStop=true;
        refresh();
    }

    private void stopCurrentGuest() {
        if (forceAllowed && model.visible() && model.mode()!=RuntimeTransition.Mode.COMPLETE) {
            stopGuest.run();
        }
    }

    private void closeStopConfirmation() {
        confirmingStop=false;
        if (holdAction != null) holdAction.cancel();
    }

    public void hide() {
        closeStopConfirmation();
        if(getVisibility()!=VISIBLE || hiding) return;
        hiding=true;
        PageMotion.fadeOut(this,()->{
            setVisibility(GONE);
            setAlpha(1f);
            hiding=false;
        });
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        return !hiding && super.dispatchTouchEvent(event);
    }

    private static final class PowerIcon extends View {
        private final android.graphics.Paint paint=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);

        PowerIcon(Context context) {
            super(context);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            paint.setColor(PRIMARY);
            paint.setStyle(android.graphics.Paint.Style.STROKE);
            paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
            paint.setStrokeWidth(2f);
        }

        @Override protected void onDraw(android.graphics.Canvas canvas) {
            canvas.save();
            canvas.scale(getWidth()/24f,getHeight()/24f);
            canvas.drawArc(4,5,20,21,-45,270,false,paint);
            canvas.drawLine(12,2.5f,12,10.5f,paint);
            canvas.restore();
        }
    }

    private void animateBootAction(View action,boolean visible) {
        action.animate().cancel();
        if(visible) {
            action.setAlpha(0);
            action.setTranslationY(-12*getResources().getDisplayMetrics().density);
            action.setVisibility(VISIBLE);
            action.animate().alpha(1).translationY(0).setDuration(200).start();
        } else {
            action.setVisibility(INVISIBLE);
        }
    }

    private static void update(TextView view,String text) {
        if(!android.text.TextUtils.equals(view.getText(),text))view.setText(text);
    }

    public void allowForceStop(boolean allowed) {
        if (forceAllowed != allowed && model.mode() == RuntimeTransition.Mode.ERROR) currentLayout = "";
        forceAllowed=allowed;
    }
}
