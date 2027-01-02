package com.example.winavf;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.view.Surface;
import java.io.File;
import java.io.IOException;

/** Same-UID renderer process. Never creates, reconfigures or stops a VM. */
public final class MavkDisplayService extends Service {
    static final String INTERFACE="com.example.winavf.MavkDisplayService.v2";
    static final int START=IBinder.FIRST_CALL_TRANSACTION,STOP=START+1,STATUS=START+2,FPS=START+3,
            ADD_LANE=START+4,UPDATE_SURFACE=START+5;
    private ParcelFileDescriptor channel;
    private final java.util.List<ParcelFileDescriptor> lanes=new java.util.ArrayList<>();
    private Surface surface;
    private boolean running;
    private long owner;
    private volatile boolean nativeLoaded;
    private volatile File activeReport;
    private long legacyExtent;
    private static final java.util.regex.Pattern PRESENT_EXTENT=java.util.regex.Pattern.compile(
            "(?m)^MAVK_LEASE present=\\d+ extent=(\\d{1,4})x(\\d{1,4}) slot=");
    private static native int runNative(String socketDir,int channel,Surface surface);
    private static native int runRelayLane(int channel);
    private static native boolean updateSurface(Surface surface);
    private static native void setTargetRefreshHz(int hz);
    private static native void setWindowsViewportMode(boolean enabled);
    private static native String probeHostVulkan();
    private static native void stopNative();

    private static volatile String cachedHostProbe;

    static String probeHostMavkReadiness() {
        String cached = cachedHostProbe;
        if (cached != null) return cached;
        synchronized (MavkDisplayService.class) {
            if (cachedHostProbe != null) return cachedHostProbe;
            try {
                System.loadLibrary("mavk_runtime_probe");
                String result = probeHostVulkan();
                cachedHostProbe = result != null ? result : "UNSUPPORTED|reason=null_probe";
            } catch (Throwable error) {
                cachedHostProbe = "UNSUPPORTED|reason=" + error.getClass().getSimpleName();
            }
            return cachedHostProbe;
        }
    }
    private static native boolean hasPresented();
    private static native long getPresentedExtent();
    private static native long lastPresentNs();
    private static native int getPresentedFps();
    private static native void resetPresented();

    private final Binder binder=new Binder(){
        @Override protected boolean onTransact(int code,Parcel data,Parcel reply,int flags)
                throws android.os.RemoteException {
            if(code==INTERFACE_TRANSACTION){reply.writeString(INTERFACE);return true;}
            if(Binder.getCallingUid()!=android.os.Process.myUid())throw new SecurityException("Same UID required");
            if(code!=START&&code!=STOP&&code!=STATUS&&code!=FPS&&code!=ADD_LANE&&code!=UPDATE_SURFACE)return super.onTransact(code,data,reply,flags);
            data.enforceInterface(INTERFACE);
            long requestedOwner=data.readLong();
            if(code==STOP||code==STATUS||code==FPS)data.enforceNoDataAvail();
            if(code==STOP){stopChannel(requestedOwner);reply.writeNoException();return true;}
            if(code==UPDATE_SURFACE){
                Surface updated=data.readTypedObject(Surface.CREATOR);
                data.enforceNoDataAvail();
                boolean applied=false;
                try{
                    synchronized(MavkDisplayService.this){
                        if(running && owner==requestedOwner && nativeLoaded && (updated==null || updated.isValid())){
                            applied=updateSurface(updated);
                        }
                    }
                }finally{if(updated!=null)updated.release();}
                reply.writeNoException();reply.writeInt(applied?1:0);return true;
            }
            if(code==ADD_LANE){
                ParcelFileDescriptor laneFd=data.readTypedObject(ParcelFileDescriptor.CREATOR);
                ParcelFileDescriptor donePipe=data.readTypedObject(ParcelFileDescriptor.CREATOR);
                data.enforceNoDataAvail();
                synchronized(MavkDisplayService.this){
                    if(!running||owner!=requestedOwner||laneFd==null||donePipe==null){
                        close(laneFd);close(donePipe);
                        throw new IllegalStateException("Renderer inactive or invalid relay lane");
                    }
                    lanes.add(laneFd);
                }
                new Thread(()->{
                    try{
                        runRelayLane(laneFd.getFd());
                    }catch(Throwable error){
                        android.util.Log.w("UAVF-Mavk","Relay lane stopped",error);
                    }finally{
                        synchronized(MavkDisplayService.this){lanes.remove(laneFd);}
                        close(laneFd);close(donePipe);
                    }
                },"UAVF-Mavk-lane").start();
                reply.writeNoException();return true;
            }
            if(code==FPS){
                int fps=-1;
                synchronized(MavkDisplayService.this){
                    if(running && owner==requestedOwner && nativeLoaded){
                        try{fps=getPresentedFps();}catch(UnsatisfiedLinkError ignored){}
                    }
                }
                reply.writeNoException();reply.writeInt(fps);return true;
            }
            if(code==STATUS){
                int state;
                long extent=0, presentedNs=0;
                synchronized(MavkDisplayService.this){
                    state=!running || owner!=requestedOwner?-1:nativeLoaded&&hasPresented()?1:0;
                    if(state==1) {
                        try{extent=getPresentedExtent();}
                        catch(UnsatisfiedLinkError legacy){extent=legacyPresentedExtent();}
                        try{presentedNs=lastPresentNs();}
                        catch(UnsatisfiedLinkError legacy){/* Old presenters keep H.264 running. */}
                    }
                }
                reply.writeNoException();reply.writeInt(state);reply.writeLong(extent);reply.writeLong(presentedNs);return true;
            }
            ParcelFileDescriptor fd=data.readTypedObject(ParcelFileDescriptor.CREATOR);
            Surface target=data.readTypedObject(Surface.CREATOR);
            int targetRefreshHz=data.dataAvail()>=Integer.BYTES?data.readInt():60;
            boolean fitWindows=data.dataAvail()>=Integer.BYTES && data.readInt()!=0;
            data.enforceNoDataAvail();
            synchronized(MavkDisplayService.this){
                if(running||requestedOwner==0||fd==null||target==null||!target.isValid()){
                    close(fd);if(target!=null)target.release();
                    throw new IllegalStateException("Renderer already active or invalid channel/Surface");
                }
                running=true;owner=requestedOwner;nativeLoaded=false;legacyExtent=0;activeReport=null;channel=fitWindows?null:fd;surface=target;
            }
            // START received a duplicate. On Windows only ADD_LANE may read the first stream.
            if(fitWindows)close(fd);
            try {
                System.loadLibrary("mavk_runtime_probe");
                try{setTargetRefreshHz(targetRefreshHz);}catch(UnsatisfiedLinkError ignored){}
                try{setWindowsViewportMode(fitWindows);}catch(UnsatisfiedLinkError ignored){}
                resetPresented();
                nativeLoaded=true;
            } catch (Throwable initError) {
                synchronized (MavkDisplayService.this) {
                    close(channel);
                    channel = null;
                    surface = null;
                    owner = 0;
                    running = false;
                    nativeLoaded = false;
                }
                target.release();
                throw initError;
            }
            new Thread(()->{
                int status=90;
                File reports=getExternalFilesDir(null);
                if(reports==null)reports=getFilesDir();
                File report=new File(reports,"mavk-runtime-report.txt");
                try{
                    activeReport=report;
                    File socketDir=new File(getFilesDir(),"vkb");
                    socketDir.mkdirs();
                    status=runNative(socketDir.getAbsolutePath(),fitWindows?-1:fd.getFd(),target);
                }catch(Throwable error){
                    android.util.Log.e("UAVF-Mavk","Renderer stopped",error);
                }finally{
                    synchronized(MavkDisplayService.this){
                        close(channel);channel=null;surface=null;owner=0;
                        // Only shutdown relay lanes here; each UAVF-Mavk-lane thread owns
                        // and closes its own laneFd in its finally block to avoid FD use-after-close.
                        for(ParcelFileDescriptor lane:lanes){
                            try{android.system.Os.shutdown(lane.getFileDescriptor(),android.system.OsConstants.SHUT_RDWR);}catch(Exception ignored){}
                        }
                        lanes.clear();
                        target.release();running=false;
                    }
                    // API compatibility fix from villager1314, 0987dd4b5ac161370971245e33c46331e75b970a.
                    try {
                        File exitReport = new File(report.getParentFile(), "mavk-runtime-exit.txt");
                        java.nio.file.Files.write(exitReport.toPath(),
                                Integer.toString(status).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    } catch (IOException ignored) {
                    }
                    stopSelf();
                }
            },"UAVF-Mavk-renderer").start();
            reply.writeNoException();return true;
        }
    };
    /** Older bundled renderers publish the extent of submitted buffers in the
     * current report. Consult it only after their presentation fence signals. */
    private synchronized long legacyPresentedExtent() {
        if(legacyExtent!=0)return legacyExtent;
        File report=activeReport;
        if(report==null)return 0;
        try(var input=new java.io.FileInputStream(report)) {
            String text=new String(input.readNBytes(32768),java.nio.charset.StandardCharsets.US_ASCII);
            var frames=PRESENT_EXTENT.matcher(text);
            while(frames.find()) {
                int width=Integer.parseInt(frames.group(1)),height=Integer.parseInt(frames.group(2));
                if(width>=320 && width<=4096 && height>=200 && height<=4096)
                    legacyExtent=((long)width<<32)|height;
            }
        } catch(IOException ignored){}
        return legacyExtent;
    }
    private static void close(ParcelFileDescriptor fd){if(fd!=null)try{fd.close();}catch(IOException ignored){}}
    private synchronized void stopChannel(){
        if(channel!=null)try{android.system.Os.shutdown(channel.getFileDescriptor(),android.system.OsConstants.SHUT_RDWR);}catch(Exception ignored){}
        for(ParcelFileDescriptor lane:lanes){
            try{android.system.Os.shutdown(lane.getFileDescriptor(),android.system.OsConstants.SHUT_RDWR);}catch(Exception ignored){}
        }
        if(nativeLoaded)try{stopNative();}catch(UnsatisfiedLinkError ignored){}
        // The native worker owns the descriptor until its blocking read returns.
    }
    private synchronized void stopChannel(long requestedOwner){
        if(running && owner==requestedOwner)stopChannel();
    }
    @Override public IBinder onBind(Intent intent){return binder;}
    @Override public void onDestroy(){stopChannel();super.onDestroy();}
}
