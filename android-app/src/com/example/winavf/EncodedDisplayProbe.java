package com.example.winavf;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/** Isolated UVF1/4055 proof. Never changes the normal WAVF receiver/VM disk. */
final class EncodedDisplayProbe {
    long renderedFrames() { return rendered.get(); }
    private final Activity activity;
    private final Object vm;
    private final Runnable restoreFallback;
    private final float requestedDisplayHz;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicLong received = new AtomicLong(), decoded = new AtomicLong(), rendered = new AtomicLong(), bytes = new AtomicLong();
    private final AtomicLong receiveRenderNs = new AtomicLong();
    private static final int SIZE_EXTENSION=0x455a4953;
    private volatile int streamWidth,streamHeight;
    private int requestedWidth=1920,requestedHeight=1200;
    private boolean acceptNativeWindowsMode;
    private boolean windowsDisplayHandoff;
    private volatile boolean windowsConnectExhausted;

    boolean windowsConnectExhausted() { return windowsConnectExhausted; }

    void acceptNativeWindowsMode(boolean handoff) {
        acceptNativeWindowsMode = true;
        windowsDisplayHandoff = handoff;
    }
    static final int MAX_PENDING_ARRIVALS = 120;
    private static final long MAX_ARRIVAL_AGE_NS = 5_000_000_000L;

    /**
     * Bounded FIFO/age-evicting PTS arrival map so decoders that normalize or drop
     * presentation timestamps (Qualcomm/Exynos/SW) never trip a hard pending-frame crash.
     */
    static final class ArrivalTracker {
        private final LinkedHashMap<Long, Long> map = new LinkedHashMap<>(128, 0.75f, false);
        private final int maxEntries;
        private final long maxAgeNs;

        ArrivalTracker() {
            this(MAX_PENDING_ARRIVALS, MAX_ARRIVAL_AGE_NS);
        }

        ArrivalTracker(int maxEntries, long maxAgeNs) {
            this.maxEntries = maxEntries;
            this.maxAgeNs = maxAgeNs;
        }

        synchronized void record(long pts, long nowNs) {
            map.remove(pts);
            Iterator<Map.Entry<Long, Long>> it = map.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<Long, Long> entry = it.next();
                if (map.size() >= maxEntries || (nowNs - entry.getValue()) > maxAgeNs) {
                    it.remove();
                } else {
                    break;
                }
            }
            map.put(pts, nowNs);
        }

        synchronized Long remove(long pts) {
            return map.remove(pts);
        }

        synchronized int size() {
            return map.size();
        }

        synchronized void clear() {
            map.clear();
        }
    }

    private final java.util.concurrent.CountDownLatch surfaceSized=new java.util.concurrent.CountDownLatch(1);
    private volatile boolean sizingSurface;
    private Runnable onStreamGeometry;
    private final ArrivalTracker arrival = new ArrivalTracker();
    private final Object codecLock = new Object();
    private volatile boolean stopping;
    private volatile ParcelFileDescriptor fd;
    private volatile MediaCodec codec;
    private Dialog dialog;
    private volatile Thread receiveThread;
    private Thread outputThread;
    private PrintWriter report;
    private long lastTime, lastReceived, lastDecoded, lastRendered, lastBytes;
    private String codecName = "connecting";
    private boolean fallbackRestored;
    private volatile boolean sessionStreamEnded;
    private volatile boolean streamConnected;
    private volatile int captureGeneration;
    private volatile int windowsRotationGeneration;
    private volatile java.util.function.IntConsumer onWindowsRotationCapability;
    int captureGeneration(){return hasActiveDesktopFrame()?captureGeneration:0;}
    int windowsPhysicalGridGeneration(){return hasActiveDesktopFrame()?windowsRotationGeneration:0;}
    void onWindowsRotationCapability(java.util.function.IntConsumer callback){onWindowsRotationCapability=callback;}
    boolean retryableSessionEnd() { return sessionStreamEnded; }
    boolean streamConnected() { return streamConnected; }
    boolean hasDesktopFrame() { return firstFrame; }
    boolean hasActiveDesktopFrame() { return firstFrame && !stopping; }
    /*
     * How long the guest may hold an accepted display socket open without
     * sending a single frame. A restarted guest can accept the vsock connection
     * while its capture session is not running yet, and a blocking read() on
     * that socket never returns on its own. Without this deadline the receiver
     * stays in "connecting" forever and the raw fallback is never offered.
     */
    private static final long FIRST_FRAME_TIMEOUT_MS = 20_000;
    private static final long WINDOWS_HANDOFF_FRAME_TIMEOUT_MS = 4_000;
    /** Absolute deadline for the first frame, or 0 when not armed. */
    private volatile long firstFrameDeadline;
    /** Set when the watchdog ended a stream that never produced a frame. */
    private volatile boolean abortedWaitingForFrame;
    /** Closes the stream so a stuck readExactly() returns and the retry path runs. */
    private void abortStream() {
        ParcelFileDescriptor current = fd;
        if (current == null) return;
        abortedWaitingForFrame=true;
        try { android.system.Os.shutdown(current.getFileDescriptor(), android.system.OsConstants.SHUT_RDWR); }
        catch (Exception ignored) {}
        try { current.close(); } catch (Exception ignored) {}
    }
    int streamWidth() { return streamWidth; }
    int streamHeight() { return streamHeight; }
    void onStreamGeometry(Runnable action) {onStreamGeometry=action;}
    void requestDesktopSize(WorkspaceConfig requested) {
        requestedWidth=requested.width;
        requestedHeight=requested.height;
    }
    private boolean embedded, firstFrame;
    private java.util.function.Consumer<java.io.OutputStream> inputReady;
    private Runnable desktopReady;
    private boolean frameValidationPending;
    private long lastValidationMs;
    private void markFirstDesktopFrame() {
        if (!embedded || firstFrame || disposed || stopping || embeddedSurface == null
                || !embeddedSurface.getHolder().getSurface().isValid()) return;
        firstFrame = true;
        desktopReady.run();
    }
    /** One small readback during startup only, never a per-frame production copy. */
    private void validateFirstDesktopFrame() {
        if (!embedded || firstFrame || frameValidationPending || disposed || stopping || embeddedSurface==null) return;
        long now=SystemClock.elapsedRealtime();
        if (now-lastValidationMs<250 || !embeddedSurface.getHolder().getSurface().isValid()) return;
        lastValidationMs=now; frameValidationPending=true;
        final android.graphics.Bitmap sample=android.graphics.Bitmap.createBitmap(64,40,android.graphics.Bitmap.Config.ARGB_8888);
        try {
            android.view.PixelCopy.request(embeddedSurface,sample,result->{
                frameValidationPending=false;
                boolean nonBlack=false;
                if (result==android.view.PixelCopy.SUCCESS && !disposed && !stopping) {
                    int[] pixels=new int[64*40];sample.getPixels(pixels,0,64,0,0,64,40);
                    int lit=0;for(int pixel:pixels) if((pixel&0x00ffffff)!=0) lit++;
                    nonBlack=lit>=8;
                }
                sample.recycle();
                if(nonBlack) markFirstDesktopFrame();
            },main);
        } catch (RuntimeException failure) {sample.recycle();frameValidationPending=false;}
    }
    private volatile boolean suppressFallback;
    private volatile boolean disposed;
    private SurfaceView embeddedSurface;
    private SurfaceHolder.Callback embeddedCallback;
    private Runnable recreateSurface;
    private final java.util.concurrent.atomic.AtomicBoolean reconnectPosted=new java.util.concurrent.atomic.AtomicBoolean();
    private final java.util.concurrent.atomic.AtomicBoolean receiveStarted=new java.util.concurrent.atomic.AtomicBoolean();
    private void startEmbeddedReceive(SurfaceHolder holder) {
        if(!stopping && receiveStarted.compareAndSet(false,true))
            new Thread(()->receive(holder),"UAVF-H264-installed").start();
    }
    void closeSilently() {
        disposed=true; suppressFallback=true;
        if(embeddedSurface!=null && embeddedCallback!=null)
            embeddedSurface.getHolder().removeCallback(embeddedCallback);
        close();
    }
    void resumeSurface() {
        if(!disposed && stopping && suppressFallback && embeddedSurface!=null &&
                embeddedSurface.getHolder().getSurface().isValid() &&
                reconnectPosted.compareAndSet(false,true)) main.post(recreateSurface);
    }

    void startEmbedded(SurfaceView surface,
            java.util.function.Consumer<java.io.OutputStream> inputReady, Runnable desktopReady,
            Runnable surfaceRecreated) {
        this.embedded=true; this.inputReady=inputReady; this.desktopReady=desktopReady;
        this.embeddedSurface=surface; this.recreateSurface=surfaceRecreated;
        lastTime=SystemClock.elapsedRealtimeNanos();
        main.postDelayed(metrics,1000);
        embeddedCallback=new SurfaceHolder.Callback() {
            public void surfaceCreated(SurfaceHolder holder) {
                holder.getSurface().setFrameRate(60f,android.view.Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE);
                // A destroyed Surface cannot retain its MediaCodec. Reconnect
                // the production stream when Android creates its replacement;
                // temporary backgrounding is NOT a backend failure.
                if (stopping && suppressFallback) resumeSurface();
                else startEmbeddedReceive(holder);
            }
            public void surfaceChanged(SurfaceHolder holder,int format,int w,int h) {
                if(sizingSurface && w==streamWidth && h==streamHeight)surfaceSized.countDown();
            }
            public void surfaceDestroyed(SurfaceHolder holder) {
                suppressFallback=true;
                inputReady.accept(null);
                stop();
            }
        };
        surface.getHolder().addCallback(embeddedCallback);
        if(surface.getHolder().getSurface().isValid())
            startEmbeddedReceive(surface.getHolder());
    }

    /** Decoder for the diagnostics path. Never assume a vendor codec is present. */
    private static MediaCodec decoder(boolean embedded) throws java.io.IOException {
        if (embedded) return MediaCodec.createDecoderByType("video/avc");
        try {
            return MediaCodec.createByCodecName("c2.mtk.avc.decoder");
        } catch (java.io.IOException | RuntimeException absent) {
            // The vendor decoder only exists on MediaTek devices. Fall back to the
            // platform decoder so diagnostics also run on other ARM64 hardware.
            return MediaCodec.createDecoderByType("video/avc");
        }
    }

    private void prepareDecoderSurface(SurfaceHolder holder) throws java.io.IOException,InterruptedException {
        if(!embedded)return;
        main.post(()->{
            if(stopping || disposed)return;
            sizingSurface=true;
            holder.setFixedSize(streamWidth,streamHeight);
            if(onStreamGeometry!=null)onStreamGeometry.run();
            android.graphics.Rect frame=holder.getSurfaceFrame();
            if(frame.width()==streamWidth && frame.height()==streamHeight)surfaceSized.countDown();
        });
        if(!surfaceSized.await(3,java.util.concurrent.TimeUnit.SECONDS) || stopping || disposed ||
                !holder.getSurface().isValid())
            throw new java.io.IOException("Decoder surface did not reach "+streamWidth+"x"+streamHeight);
    }
    private volatile long windowStart, windowEnd;
    private final AtomicLong windowReceived=new AtomicLong(), windowDecoded=new AtomicLong(), windowRendered=new AtomicLong();
    private boolean inWindow(long at) { return windowStart>0 && at>=windowStart && at<windowEnd; }

    EncodedDisplayProbe(Activity activity, Object vm, float requestedDisplayHz, Runnable restoreFallback) {
        this(activity,vm,requestedDisplayHz,restoreFallback,1920,1200);
    }
    EncodedDisplayProbe(Activity activity, Object vm, float requestedDisplayHz, Runnable restoreFallback,
            int expectedWidth, int expectedHeight) {
        if(expectedWidth<=0 || expectedHeight<=0 || expectedWidth>4096 || expectedHeight>4096
                || (expectedWidth&1)!=0 || (expectedHeight&1)!=0) throw new IllegalArgumentException("Display dimensions");
        this.streamWidth=expectedWidth; this.streamHeight=expectedHeight;
        this.activity = activity; this.vm = vm; this.restoreFallback = restoreFallback;
        this.requestedDisplayHz = Math.max(60f, Math.min(120f, requestedDisplayHz));
    }
    void close() { if (dialog != null) dialog.dismiss(); stop(); }

    void show() {
        dialog = new Dialog(activity, android.R.style.Theme_Material_NoActionBar_Fullscreen);
        FrameLayout layout = new FrameLayout(activity);
        layout.setBackgroundColor(Color.BLACK);
        SurfaceView surface = new SurfaceView(activity);
        layout.addView(surface, new FrameLayout.LayoutParams(-1, -1));
        androidx.compose.ui.platform.ComposeView overlay = new androidx.compose.ui.platform.ComposeView(activity);
        com.example.winavf.compose.EncodedProbeOverlayKt.installEncodedProbeOverlay(overlay, () -> dialog.dismiss());
        layout.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
        dialog.setContentView(layout);
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        android.view.Display display = activity.getDisplay();
        if (display != null && requestedDisplayHz > 60f) {
            android.view.Display.Mode current = display.getMode();
            android.view.Display.Mode best = null;
            for (android.view.Display.Mode mode : display.getSupportedModes()) {
                if (mode.getPhysicalWidth() == current.getPhysicalWidth()
                        && mode.getPhysicalHeight() == current.getPhysicalHeight()
                        && mode.getRefreshRate() <= this.requestedDisplayHz + 0.1f
                        && (best == null || mode.getRefreshRate() > best.getRefreshRate())) best = mode;
            }
            if (best != null) {
                WindowManager.LayoutParams attrs = dialog.getWindow().getAttributes();
                attrs.preferredDisplayModeId = best.getModeId();
                dialog.getWindow().setAttributes(attrs);
            }
        }
        dialog.setOnDismissListener(d -> stop());
        surface.getHolder().addCallback(new SurfaceHolder.Callback() {
            public void surfaceCreated(SurfaceHolder holder) {
                holder.getSurface().setFrameRate(requestedDisplayHz, android.view.Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                    android.view.Surface.CHANGE_FRAME_RATE_ALWAYS);
                new Thread(() -> receive(holder), "UAVF-H264-receive").start();
            }
            public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) {}
            public void surfaceDestroyed(SurfaceHolder holder) { stop(); }
        });
        dialog.show();
        lastTime = SystemClock.elapsedRealtimeNanos();
        main.postDelayed(metrics, 1000);
    }

    private final Runnable metrics = new Runnable() {
        public void run() {
            long now = SystemClock.elapsedRealtimeNanos();
            double seconds = (now - lastTime) / 1e9;
            long r = received.get(), d = decoded.get(), p = rendered.get(), b = bytes.get();
            long count = p - lastRendered;
            String line = String.format(java.util.Locale.US,
                "H264 Surface %dx%d codec=%s receive=%.2f decode=%.2f rendered_callback=%.2f Mbps=%.2f pending=%d receive_to_render_ms=%.2f total=%d/%d/%d",
                streamWidth,streamHeight,codecName, (r-lastReceived)/seconds, (d-lastDecoded)/seconds, count/seconds,
                (b-lastBytes)*8/seconds/1e6, arrival.size(), count==0?0:receiveRenderNs.getAndSet(0)/1e6/count, r,d,p);
            com.example.winavf.compose.EncodedProbeOverlayState.INSTANCE.setStatus(line);
            synchronized (EncodedDisplayProbe.this) { if (report != null) { report.println(line); report.flush(); } }
            android.util.Log.i("UAVF-H264", line);
            /*
             * Watchdog: a connected guest that never produces a frame must not
             * leave the receiver wedged. Closing the descriptor makes the
             * blocked read fail and routes into the normal retry/fallback path.
             */
            long deadline=firstFrameDeadline;
            if ((windowsDisplayHandoff ? p == 0 : r == 0) && deadline != 0
                    && now > deadline * 1_000_000L && !stopping) {
                android.util.Log.w("UAVF-H264", "Display stream timed out before its first frame");
                abortStream();
            }
            lastTime=now; lastReceived=r; lastDecoded=d; lastRendered=p; lastBytes=b;
            if (!stopping) main.postDelayed(this, 1000);
        }
    };

    private void receive(SurfaceHolder holder) {
        receiveThread = Thread.currentThread();
        captureGeneration=0;
        windowsRotationGeneration=0;
        try {
            synchronized (this) {
                report = new PrintWriter(new FileOutputStream(new File(activity.getExternalFilesDir(null), "encoded-display-report.txt")));
                report.println("UVF1 AVC -> MediaCodec -> Surface; callbacks are not display fences"); report.flush();
            }
            Throwable last = null;
            int connectDelayMs = windowsDisplayHandoff ? 200 : 1000;
            int connectAttempts = (embedded ? 300_000 : 30_000) / connectDelayMs;
            for (int attempt=0; attempt<connectAttempts && !stopping; attempt++) {
                try {
                    fd = (ParcelFileDescriptor) vm.getClass().getMethod("connectVsock", long.class)
                            .invoke(vm, 4055L);
                    streamConnected = true;
                    if (acceptNativeWindowsMode) android.util.Log.i("UAVF-H264", "Windows display vsock connected");
                    break;
                } catch (Exception e) {
                    last = e instanceof java.lang.reflect.InvocationTargetException && e.getCause() != null
                            ? e.getCause() : e;
                    if (acceptNativeWindowsMode && attempt % (10_000 / connectDelayMs) == 0) {
                        android.util.Log.w("UAVF-H264", "Waiting for Windows display vsock: " + last);
                    }
                    Thread.sleep(connectDelayMs);
                }
            }
            if (fd == null && !stopping) {
                windowsConnectExhausted = acceptNativeWindowsMode;
                throw new IllegalStateException("4055 unavailable", last);
            }
            if (stopping) return;
            try (FileInputStream input=new FileInputStream(fd.getFileDescriptor())) {
                byte[] header=new byte[40];
                int generation=-1, lastSequence=-1;
                boolean negotiatedSize=false;
                long diagnosticBytes=0;
                firstFrameDeadline = SystemClock.elapsedRealtime() + (windowsDisplayHandoff
                        ? WINDOWS_HANDOFF_FRAME_TIMEOUT_MS : FIRST_FRAME_TIMEOUT_MS);
                while (!stopping) {
                    // The watchdog aborts the descriptor when the first frame is
                    // overdue, so this blocking read cannot hang forever.
                    readExactly(input,header);
                    ByteBuffer h=ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
                    if(h.getInt(0)!=0x31465655 || h.getShort(4)!=1 || h.getInt(8)!=1) throw new IllegalArgumentException("Bad UVF1 AVC header");
                    int type=h.getShort(6)&65535, gen=h.getInt(12), seq=h.getInt(16);
                    int w=h.getShort(20)&65535, height=h.getShort(22)&65535, length=h.getInt(32);
                    long pts=h.getLong(24);
                    if(type==6) {
                        UvfDiagnosticPacket.length(header,generation);
                        byte[] text=new byte[length];readExactly(input,text);
                        diagnosticBytes+=length;
                        String diag=new String(text,java.nio.charset.StandardCharsets.UTF_8);
                        if(embedded && acceptNativeWindowsMode && captureGeneration>0
                                && (diag.contains("UAVF_WINDOWS_ROTATION_V1") || diag.contains("UAVF_WINDOWS_ROTATION_V2"))) {
                            int rotGen=captureGeneration;
                            windowsRotationGeneration=rotGen;
                            java.util.function.IntConsumer cb=onWindowsRotationCapability;
                            if(cb!=null) main.post(() -> cb.accept(rotGen));
                        }
                        // Metadata is not a decoded/presented frame; bounded log only.
                        if(diagnosticBytes<=1024*1024) synchronized(this) {
                            report.print("GUEST_SOURCE ");report.print(diag);report.flush();
                        }
                        continue;
                    }
                    if(type==4 && length==0) {
                        ParcelFileDescriptor currentFd = fd;
                        if (currentFd == null) throw new java.io.EOFException("Display socket closed");
                        ParcelFileDescriptor dupOut = ParcelFileDescriptor.dup(currentFd.getFileDescriptor());
                        try {
                            FileOutputStream output = new ParcelFileDescriptor.AutoCloseOutputStream(dupOut);
                            negotiatedSize=embedded && generation==-1 && h.getInt(36)==SIZE_EXTENSION;
                            ByteBuffer response=ByteBuffer.allocate(negotiatedSize?16:8).order(ByteOrder.LITTLE_ENDIAN);
                            response.putLong(System.nanoTime());
                            if(negotiatedSize)response.putInt(SIZE_EXTENSION)
                                    .putShort((short)requestedWidth).putShort((short)requestedHeight);
                            output.write(response.array());
                            captureGeneration=embedded && acceptNativeWindowsMode
                                    && h.getInt(36)==0x31424841 ? gen : 0;
                            if(embedded) inputReady.accept(output);
                            else output.close();
                        } catch(java.io.IOException e) {
                            try { dupOut.close(); } catch (Exception ignored) {}
                            throw e;
                        }
                        continue;
                    }
                    if(type==5 && length==16) {
                        byte[] bounds=new byte[16]; readExactly(input,bounds);
                        ByteBuffer boundsBuffer=ByteBuffer.wrap(bounds).order(ByteOrder.LITTLE_ENDIAN);
                        windowStart=boundsBuffer.getLong(); windowEnd=boundsBuffer.getLong();
                        synchronized(this) { report.println("FIXED_WINDOW start_ns="+windowStart+" end_ns="+windowEnd); report.flush(); }
                        continue;
                    }
                    boolean nativeDesktopSize = (negotiatedSize || acceptNativeWindowsMode) && w == 1024 && height == 768;
                    if(generation==-1 && type==2 && (WorkspaceConfig.supportsDisplay(w,height) || nativeDesktopSize)
                            && (negotiatedSize || acceptNativeWindowsMode)) {
                        streamWidth=w;
                        streamHeight=height;
                    }
                    // The Windows producer takes the EOS size from the desktop
                    // before capture starts. It can differ after a session switch.
                    boolean windowsEos=acceptNativeWindowsMode && type==3 && generation!=-1;
                    if((!windowsEos && (w!=streamWidth || height!=streamHeight)) || length<0 || length>4*1024*1024 || (type!=2 && type!=3)) throw new IllegalArgumentException("UVF1 bounds/type rejected: received="+w+"x"+height+" expected="+streamWidth+"x"+streamHeight+" kind="+type+" bytes="+length);
                    if(generation==-1) generation=gen;
                    if(gen!=generation || seq<=lastSequence) throw new IllegalArgumentException("UVF1 generation/order rejected");
                    lastSequence=seq;
                    if(type==3) { if(length!=0) throw new IllegalArgumentException("EOS payload"); break; }
                    if(length==0) throw new IllegalArgumentException("Empty AU");
                    byte[] payload=new byte[length]; readExactly(input,payload);
                    if(codec==null) {
                        prepareDecoderSurface(holder);
                        MediaFormat format=MediaFormat.createVideoFormat("video/avc",w,height);
                        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE,4*1024*1024);
                        format.setInteger(MediaFormat.KEY_LOW_LATENCY,1);
                        format.setInteger(MediaFormat.KEY_FRAME_RATE,60);
                        codec=decoder(embedded);
                        codecName=codec.getName();
                        codec.setOnFrameRenderedListener((c,presentationTimeUs,nanoTime)-> {
                            Long at=arrival.remove(presentationTimeUs);
                            if(at!=null) receiveRenderNs.addAndGet(Math.max(0,nanoTime-at));
                            rendered.incrementAndGet();
                            if (acceptNativeWindowsMode) {
                                // Winlogon can legitimately render a black frame before responding to input.
                                // Trigger first-frame readiness on any frame rendered by the active codec,
                                // even when vendor/SW decoders normalize presentationTimeUs.
                                if (c == codec && !stopping) markFirstDesktopFrame();
                            } else {
                                validateFirstDesktopFrame();
                            }
                            // Vendor callback timestamp may not use Android's
                            // monotonic domain. Count callback delivery separately.
                            if(inWindow(System.nanoTime())) windowRendered.incrementAndGet();
                        },main);
                        codec.configure(format,holder.getSurface(),null,0);
                        codec.setVideoScalingMode(MediaCodec.VIDEO_SCALING_MODE_SCALE_TO_FIT);
                        codec.start();
                        synchronized(this) {
                            if(report!=null) {
                                report.println("DECODER_SURFACE="+w+"x"+height);
                                report.println("DISPLAY_SIZE requested="+requestedWidth+"x"+requestedHeight
                                        +" stream="+w+"x"+height+" guest_negotiation="+negotiatedSize);
                                report.flush();
                            }
                        }
                        outputThread=new Thread(this::drain,"UAVF-H264-output"); outputThread.start();
                    }
                    long deadline=SystemClock.elapsedRealtime()+2000;
                    int index;
                    synchronized (codecLock) {
                        MediaCodec activeCodec = codec;
                        if (stopping || activeCodec == null) break;
                        do {
                            if(stopping || SystemClock.elapsedRealtime()>deadline) throw new IllegalStateException("Decoder input backpressure exceeded 2 seconds");
                            index=activeCodec.dequeueInputBuffer(10000);
                        } while(index<0);
                        ByteBuffer target=activeCodec.getInputBuffer(index);
                        if(target==null || target.capacity()<length) throw new IllegalArgumentException("AU exceeds codec input");
                        target.clear(); target.put(payload);
                        // Codec callback nanoTime uses System.nanoTime, not BOOTTIME.
                        arrival.record(pts, System.nanoTime());
                        activeCodec.queueInputBuffer(index,0,length,pts,0);
                    }
                    received.incrementAndGet(); bytes.addAndGet(length);
                    if(inWindow(System.nanoTime())) windowReceived.incrementAndGet();
                }
                if(!acceptNativeWindowsMode)Thread.sleep(1000);
            }
        } catch(Throwable e) {
            // Reconnect through a GDM handoff even when its first replacement
            // socket closes before the new session can produce a frame.
            sessionStreamEnded=embedded && !stopping
                    && (e instanceof java.io.EOFException || abortedWaitingForFrame);
            synchronized(this) { if(report!=null) { report.println("ERROR="+e); report.flush(); } }
            if (!stopping) {
                android.util.Log.e("UAVF-H264","encoded probe",e);
                main.post(() -> com.example.winavf.compose.EncodedProbeOverlayState.INSTANCE.setStatus("Encoded probe ended: " + e));
            }
        } finally {
            receiveThread = null;
            stop();
        }
    }

    private void drain() {
        MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
        MediaCodec drainingCodec=codec;
        try {
            while(!stopping) {
                int index=drainingCodec.dequeueOutputBuffer(info,10000);
                if(index>=0) { decoded.incrementAndGet(); if(inWindow(System.nanoTime())) windowDecoded.incrementAndGet();
                    // Guest capture PTS is NOT an Android Surface clock. Render
                    // immediately using the local monotonic timestamp instead.
                    drainingCodec.releaseOutputBuffer(index,System.nanoTime()); }
            }
        } catch(Throwable e) { if(!stopping) { android.util.Log.e("UAVF-H264","output",e); stop(); } }
    }
    private static void readExactly(FileInputStream in, byte[] b) throws java.io.IOException {
        int offset=0;
        while(offset<b.length) { int n=in.read(b,offset,b.length-offset); if(n<0) throw new java.io.EOFException(); offset+=n; }
    }
    synchronized void stop() {
        stopping=true;
        surfaceSized.countDown();
        main.removeCallbacks(metrics);
        // A fresh receiver must be able to reconnect after this one ends;
        // leaving these latched made one failed attempt permanent.
        receiveStarted.set(false);
        reconnectPosted.set(false);
        firstFrameDeadline=0;
        if(fd!=null) {
            try { android.system.Os.shutdown(fd.getFileDescriptor(),android.system.OsConstants.SHUT_RDWR); } catch(Exception ignored) {}
            try { fd.close(); } catch(Exception ignored) {} fd=null;
        }
        // Codec is torn down only after both receive and output workers have exited.
        MediaCodec current=codec;
        Thread rxThread=receiveThread;
        Thread outThread=outputThread;
        if(current!=null) {
            codec=null;
            new Thread(()-> {
                try { if(rxThread!=null && rxThread!=Thread.currentThread()) rxThread.join(1500); } catch(InterruptedException ignored) { Thread.currentThread().interrupt(); }
                try { if(outThread!=null && outThread!=Thread.currentThread()) outThread.join(1500); } catch(InterruptedException ignored) { Thread.currentThread().interrupt(); }
                synchronized (codecLock) {
                    try { current.stop(); } catch(Exception ignored) {}
                    try { current.release(); } catch(Exception ignored) {}
                    arrival.clear();
                }
            },"UAVF-H264-close").start();
        }
        if(report!=null) { report.println("FIXED_WINDOW seconds=20 received="+windowReceived+" decoded="+windowDecoded+" rendered_callbacks="+windowRendered); report.println("END received="+received+" decoded="+decoded+" rendered_callbacks="+rendered); report.close(); report=null; }
        if (!fallbackRestored) {
            fallbackRestored=true;
            main.post(() -> {
                // An ended probe must not leave its last/black Surface above
                // the restored desktop. Dismiss also on EOF and connect error.
                if (dialog != null && dialog.isShowing()) dialog.dismiss();
                if(!suppressFallback) restoreFallback.run();
            });
        }
    }
}
