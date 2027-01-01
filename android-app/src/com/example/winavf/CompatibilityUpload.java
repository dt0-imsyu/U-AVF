// SPDX-License-Identifier: LicenseRef-UAVF-1.0
// Copyright (c) 2026 U-AVF project owner (GitHub: dt0-imsyu).
// See LICENSE-UAVF.txt and LICENSE_SCOPE.md; earlier/third-party rights preserved.
package com.example.winavf;
import android.content.*;
import android.security.keystore.*;
import android.util.Base64;
import org.json.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import java.security.KeyStore;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.io.*;
import javax.net.ssl.HttpsURLConnection;

/** Opt-in, create-only REST client. Refresh credentials stay encrypted in Keystore. */
final class CompatibilityUpload {
    private static final String KEY="AIzaSyC74CdEnXSWxud-970jt4em5eN7jws4vBc"; // Public client configuration, not admin credential.
    private static final String PROJECT="u-avf-7481c",ALIAS="uavf.compatibility.auth.v1";
    private static final String DOCUMENTS="projects/"+PROJECT+"/databases/(default)/documents";
    private static final String FIRESTORE="https://firestore.googleapis.com/v1/"+DOCUMENTS;

    record Group(String manufacturer, String model, int androidApi, int ramGiB, int cpuCount) {
        static Group forDevice(String manufacturer, String model, int api, long memory, int cpus) {
            long gib=1L<<30;
            int ram=(int)Math.max(0,Math.min(999,(memory+gib-1)/gib));
            int cpuCount=Math.max(1,Math.min(999,cpus));
            return new Group(slug(manufacturer,48),slug(model,64),api,ram,cpuCount);
        }

        String configuration() {
            return "api"+androidApi+"-ram"+ramGiB+"-cpu"+cpuCount;
        }

        JSONObject deviceFields() throws JSONException {
            return new JSONObject().put("androidApi",integer(androidApi))
                    .put("ramGiB",integer(ramGiB)).put("cpuCount",integer(cpuCount));
        }
    }

    private static String slug(String value,int limit) {
        String key=(value==null?"":value).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+","-");
        key=key.replaceAll("^-+|-+$","");
        return key.isEmpty()?"unknown":key.substring(0,Math.min(limit,key.length()));
    }

    private static String devicePath(String manufacturer, String model, String uid, boolean direct) throws IOException {
        if (!uid.matches("[A-Za-z0-9]{13,128}")) throw new IOException("Unexpected anonymous identity format");
        return "/manufacturers/" + manufacturer + (direct ? "/" + model + "/" : "/models/" + model + "/devices/")
                + uid.substring(0, 12);
    }

    static synchronized String send(Context context,boolean consent,String run,Group group,JSONObject fields) throws Exception {
        if(!consent)return "Sharing is off";
        JSONObject details=new JSONObject();
        for(String name:new String[]{"stages","effectiveProfile"}) {
            JSONObject typed=fields.optJSONObject(name);
            if(typed!=null) {
                JSONObject plain=new JSONObject();
                JSONObject values=typed.getJSONObject("mapValue").getJSONObject("fields");
                for(java.util.Iterator<String> it=values.keys();it.hasNext();) {
                    String key=it.next();JSONObject item=values.getJSONObject(key);
                    if(item.has("stringValue"))plain.put(key,item.getString("stringValue"));
                    else if(item.has("integerValue"))plain.put(key,Long.parseLong(item.getString("integerValue")));
                    else if(item.has("booleanValue"))plain.put(key,item.getBoolean("booleanValue"));
                    else throw new IOException("Unsupported compatibility detail type");
                }
                details.put(name,plain);
            }
        }
        return send(context,consent,run,group,fields,details);
    }

    /** details uses plain JSON, not Firestore REST wrappers. Only bounded enumerated fields survive. */
    static synchronized String send(Context context,boolean consent,String run,Group group,JSONObject fields,JSONObject details) throws Exception {
        if(!consent)return "Sharing is off";
        if(run==null||run.isEmpty()||run.length()>128)throw new IOException("Missing compatibility run ID");
        Auth identity = authenticate(context);
        SharedPreferences auth = identity.preferences();
        String uid = identity.uid(), token = identity.token();
        String key="v3_"+CompatibilityReportSchema.sha256(run);
        String saved=auth.getString(key,null);
        String groupedKey=key+"_grouped";
        String pathVersionKey=key+"_device_path";
        String directPathKey=key+"_direct_model";
        boolean usesShortDevicePath=saved==null||auth.getBoolean(pathVersionKey,false);
        boolean directModel=saved==null||auth.getBoolean(directPathKey,false);
        // A report staged by an earlier APK keeps its original destination on retry.
        String collection=usesShortDevicePath ? devicePath(group.manufacturer(), group.model(), uid, directModel) + "/runs/"
                : auth.getBoolean(groupedKey, false) ? "/compatibility_devices/"+group.manufacturer()+"/"+group.model()+"/"+uid+"/tests/"
                : "/compatibility_devices/"+CompatibilityReportSchema.deviceId(group.manufacturer(),group.model(),
                        group.configuration())+"/tests/";
        // Persist before the request: retries (including a lost success response) use one immutable path.
        java.time.Instant testedAt=fields.has("testedAt")
                ?java.time.Instant.parse(fields.getJSONObject("testedAt").getString("stringValue")):java.time.Instant.now();
        String testId=saved==null?CompatibilityReportSchema.testId(testedAt):saved;
        if(saved==null&&!auth.edit().putString(key,testId).putBoolean(pathVersionKey,true)
                .putBoolean(directPathKey,true).commit())
            throw new IOException("Report identity storage failed");
        String report=collection+testId;
        JSONObject payload=new JSONObject();
        for(String name:new String[]{"consent","appVersion","androidRelease","status","checks","device","avf","platform"})
            if(fields.has(name))payload.put(name,fields.get(name));
        if (usesShortDevicePath && fields.has("failureCodes")) payload.put("failureCodes", fields.get("failureCodes"));
        if (usesShortDevicePath && fields.has("failureContext")) payload.put("failureContext", fields.get("failureContext"));
        JSONObject snapshot = usesShortDevicePath ? fields.optJSONObject("avfSnapshot") : null;
        JSONObject snapshotWrite = null;
        if (snapshot != null) {
            String hash = snapshot.getString("hash");
            payload.put("avfSnapshotHash", value(hash));
            if (fields.has("avfApiFailure")) payload.put("avfApiFailure", fields.get("avfApiFailure"));
            var snapshotFields = new JSONObject().put("hash", value(hash)).put("owner", value(uid))
                    .put("jarSha256", value(snapshot.getString("jarSha256")))
                    .put("moduleVersion", value(snapshot.getString("moduleVersion")))
                    .put("inventory", value(snapshot.getString("inventory")));
            snapshotWrite = new JSONObject().put("update", new JSONObject()
                    .put("name", DOCUMENTS + "/avf_api_snapshots/" + hash + "/installations/" + uid)
                    .put("fields", snapshotFields));
        }
        payload.put("schemaVersion",integer(CompatibilityReportSchema.VERSION))
                .put("owner",value(uid)).put("testId",value(testId))
                .put("timestamp",value(testId.substring(0,23)))
                .put("manufacturer",value(group.manufacturer())).put("model",value(group.model()))
                .put("configuration",value(group.configuration()))
                .put("buildFingerprintSha256",value(CompatibilityReportSchema.sha256(android.os.Build.FINGERPRINT==null?"":android.os.Build.FINGERPRINT)))
                .put("stages",map(safeDetails(details.optJSONObject("stages"),true)))
                .put("effectiveProfile",map(safeDetails(details.optJSONObject("effectiveProfile"),false)));
        for(int collisionAttempt=0;collisionAttempt<3;collisionAttempt++) {
            JSONObject write=create(report,payload).put("updateTransforms",new JSONArray().put(
                    new JSONObject().put("fieldPath","submittedAt").put("setToServerValue","REQUEST_TIME")));
            try {
                var writes = new JSONArray();
                if (snapshotWrite != null) writes.put(snapshotWrite);
                post(FIRESTORE+":commit","application/json",new JSONObject().put("writes",writes.put(write)).toString(),token);
                if (usesShortDevicePath) rememberSharedRun(auth, testId, directModel);
                return "Report sent to developers";
            } catch(IOException error) {
                // A lost response is success only if the immutable content matches.
                // The existence of some other report at this ID is not a delivery receipt.
                JSONObject existing=null;
                try {
                    JSONObject document=getDocument(report,token);
                    if(document!=null) existing=document.getJSONObject("fields");
                } catch(Exception confirmationError) { error.addSuppressed(confirmationError); }
                if(existing==null) throw error;
                existing.remove("submittedAt");
                if(sameFields(existing,payload)) {
                    if (usesShortDevicePath) rememberSharedRun(auth, testId, directModel);
                    return "Compatibility report already sent";
                }
                if(collisionAttempt==2) throw new IOException("Compatibility report ID collision; no document overwritten",error);
                testId=CompatibilityReportSchema.testId(testedAt);
                if(!auth.edit().putString(key,testId).commit()) throw new IOException("Report identity storage failed",error);
                report=collection+testId;
                payload.put("testId",value(testId)).put("timestamp",value(testId.substring(0,23)));
            }
        }
        throw new IOException("Compatibility report was not sent");
    }

    private record Auth(SharedPreferences preferences, String uid, String token) {}

    private static final String LATEST_SHARED_RUN = "latest_device_run";

    private static void rememberSharedRun(SharedPreferences auth, String testId, boolean direct) {
        if (testId.compareTo(auth.getString(LATEST_SHARED_RUN, "")) > 0)
            auth.edit().putString(LATEST_SHARED_RUN, testId).putBoolean(LATEST_SHARED_RUN + "_direct", direct).apply();
    }

    private static Auth authenticate(Context context) throws Exception {
        SharedPreferences auth=context.getSharedPreferences("compatibility_auth",Context.MODE_PRIVATE);
        String refresh=auth.getString("refresh",null),token,uid;
        if(refresh==null) {
            JSONObject a=post("https://identitytoolkit.googleapis.com/v1/accounts:signUp?key="+KEY,"application/json","{\"returnSecureToken\":true}",null);
            uid=a.getString("localId");token=a.getString("idToken");
            if(!auth.edit().putString("uid",uid).putString("refresh",seal(a.getString("refreshToken"))).commit())throw new IOException("Identity storage failed");
        } else {
            JSONObject a=post("https://securetoken.googleapis.com/v1/token?key="+KEY,"application/x-www-form-urlencoded",
                "grant_type=refresh_token&refresh_token="+URLEncoder.encode(unseal(refresh),StandardCharsets.UTF_8),null);
            uid=a.getString("user_id");token=a.getString("id_token");
            if(!uid.equals(auth.getString("uid","")))throw new IOException("Identity mismatch");
            if(!auth.edit().putString("refresh",seal(a.getString("refresh_token"))).commit())throw new IOException("Identity storage failed");
        }
        return new Auth(auth, uid, token);
    }

    static synchronized void sendRuntimeIncident(Context context, String reportId, String guest,
                                                 String operation, String detail) throws Exception {
        sendRuntimeIncident(context, reportId, guest, operation, detail, "unknown", 0, 0,
                java.util.Set.of(), "");
    }

    static synchronized void sendRuntimeIncident(Context context, String reportId, String guest,
                                                 String operation, String detail,
                                                 String graphicsProfile, int vcpuCount, int vmRamMb,
                                                 java.util.Set<String> observedEvents,
                                                 String consoleTail) throws Exception {
        if (com.example.winavf.runtime.RuntimeTransition.isStorageFailure(detail)) return;
        Auth identity = authenticate(context);
        String manufacturer = slug(android.os.Build.MANUFACTURER, 48);
        String model = slug(android.os.Build.MODEL, 64);
        String uid = identity.uid();
        String latest = identity.preferences().getString(LATEST_SHARED_RUN, "");
        boolean linked = latest.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}_[0-9]{2}-[0-9]{2}-[0-9]{2}_[0-9]{3}_[a-f0-9]{12}");
        String device = devicePath(manufacturer, model, uid,
                !linked || identity.preferences().getBoolean(LATEST_SHARED_RUN + "_direct", false));
        if (linked) device += "/runs/" + latest;
        String report = device + "/errors/" + reportId;
        String kind = incidentKind(detail);
        JSONObject payload = new JSONObject().put("consent", new JSONObject().put("booleanValue", true))
                .put("owner", value(uid)).put("reportId", value(reportId))
                .put("guest", value(guest)).put("operation", value(operation))
                .put("kind", value(kind)).put("appVersion", value(CompatibilityAudit.appVersion(context)))
                .put("androidApi", integer(android.os.Build.VERSION.SDK_INT));
        if ("KD_MEMORY_REPLY".equals(kind)) {
            var status = java.util.regex.Pattern.compile("\\bstatus 0x([a-f0-9]{8})\\b").matcher(detail);
            if (status.find()) payload.put("status", value(status.group(1)));
        }
        JSONObject write = create(report, payload).put("updateTransforms", new JSONArray().put(
                new JSONObject().put("fieldPath", "submittedAt").put("setToServerValue", "REQUEST_TIME")));
        post(FIRESTORE + ":commit", "application/json",
                new JSONObject().put("writes", new JSONArray().put(write)).toString(), identity.token());

        // Also publish the flat indexed diagnostic_reports/{reportId} document (schemaVersion 4).
        try {
            boolean isWindows = guest != null && guest.toUpperCase(Locale.ROOT).contains("WIN");
            ProcessExitMonitor.Summary exitSummary = ProcessExitMonitor.collectRecent(context);
            String mavkTail = readMavkReportTail(context);
            String crosvmTail = readCrosvmLogTail(context, isWindows);
            String displayTail = readDisplayLogTail(context, isWindows);
            var indexedReport = com.example.winavf.diagnostics.DiagnosticReportBuilder.buildRuntimeReport(
                    reportId,
                    CompatibilityAudit.appVersion(context),
                    appVersionCode(context),
                    guest,
                    graphicsProfile,
                    vcpuCount,
                    vmRamMb,
                    operation,
                    detail,
                    exitSummary.detailLog().isEmpty() ? exitSummary.headline() : exitSummary.detailLog(),
                    consoleTail,
                    mavkTail,
                    crosvmTail,
                    displayTail,
                    observedEvents,
                    collectDeviceInfo(context));
            sendDiagnosticReportWithAuth(identity, indexedReport);
        } catch (Exception secondaryError) {
            android.util.Log.w("UAVF-Report", "Indexed diagnostic_reports submission skipped", secondaryError);
        }
    }

    static synchronized void sendDiagnosticReport(
            Context context,
            com.example.winavf.diagnostics.DiagnosticReportBuilder.RuntimeReport report) throws Exception {
        Auth identity = authenticate(context);
        sendDiagnosticReportWithAuth(identity, report);
    }

    private static void sendDiagnosticReportWithAuth(
            Auth identity,
            com.example.winavf.diagnostics.DiagnosticReportBuilder.RuntimeReport report) throws Exception {
        JSONObject fields = diagnosticReportFields(report, identity.uid());
        String path = "/diagnostic_reports/" + report.reportId();
        JSONObject write = create(path, fields).put("updateTransforms", new JSONArray().put(
                new JSONObject().put("fieldPath", "createdAt").put("setToServerValue", "REQUEST_TIME")));
        post(FIRESTORE + ":commit", "application/json",
                new JSONObject().put("writes", new JSONArray().put(write)).toString(), identity.token());
    }

    static synchronized void sendAvfSnapshot(
            Context context,
            com.example.winavf.diagnostics.DiagnosticReportBuilder.AvfSnapshotRecord snapshot) throws Exception {
        Auth identity = authenticate(context);
        JSONObject fields = avfSnapshotFields(snapshot, identity.uid());
        String path = "/avf_snapshots/" + snapshot.snapshotId();
        JSONObject write = create(path, fields).put("updateTransforms", new JSONArray().put(
                new JSONObject().put("fieldPath", "createdAt").put("setToServerValue", "REQUEST_TIME")));
        post(FIRESTORE + ":commit", "application/json",
                new JSONObject().put("writes", new JSONArray().put(write)).toString(), identity.token());
    }

    static JSONObject diagnosticReportFields(
            com.example.winavf.diagnostics.DiagnosticReportBuilder.RuntimeReport r, String uid) throws Exception {
        var d = r.device();
        return new JSONObject()
                .put("schemaVersion", integer(com.example.winavf.diagnostics.DiagnosticReportBuilder.SCHEMA_VERSION))
                .put("consent", new JSONObject().put("booleanValue", true))
                .put("owner", value(uid))
                .put("reportId", value(r.reportId()))
                .put("appVersion", value(r.appVersion()))
                .put("versionCode", integer(r.versionCode()))
                .put("guestOs", value(r.guestOs()))
                .put("graphicsProfile", value(r.graphicsProfile()))
                .put("vcpuCount", integer(r.vcpuCount()))
                .put("vmRamMb", integer(r.vmRamMb()))
                .put("multicore", new JSONObject().put("booleanValue", r.multicore()))
                .put("stage", value(r.stage()))
                .put("errorCode", value(r.errorCode()))
                .put("errorSignature", value(r.errorSignature()))
                .put("deviceModel", value(d.deviceModel()))
                .put("manufacturer", value(d.manufacturer()))
                .put("soc", value(d.soc()))
                .put("gpuRenderer", value(d.gpuRenderer()))
                .put("androidApi", integer(d.androidApi()))
                .put("totalRamGb", integer(d.totalRamGb()))
                .put("exitReason", value(r.exitReason()))
                .put("logTail", value(r.logTail()))
                .put("logBytes", integer(r.logBytes()))
                .put("logTruncated", new JSONObject().put("booleanValue", r.logTruncated()));
    }

    static JSONObject avfSnapshotFields(
            com.example.winavf.diagnostics.DiagnosticReportBuilder.AvfSnapshotRecord s, String uid) throws Exception {
        var d = s.device();
        return new JSONObject()
                .put("schemaVersion", integer(com.example.winavf.diagnostics.DiagnosticReportBuilder.SCHEMA_VERSION))
                .put("consent", new JSONObject().put("booleanValue", true))
                .put("owner", value(uid))
                .put("snapshotId", value(s.snapshotId()))
                .put("appVersion", value(s.appVersion()))
                .put("versionCode", integer(s.versionCode()))
                .put("guestOs", value(s.guestOs()))
                .put("graphicsProfile", value(s.graphicsProfile()))
                .put("vcpuCount", integer(s.vcpuCount()))
                .put("vmRamMb", integer(s.vmRamMb()))
                .put("avfPassed", new JSONObject().put("booleanValue", s.avfPassed()))
                .put("status", value(s.status()))
                .put("stage", value(s.stage()))
                .put("errorCode", value(s.errorCode()))
                .put("errorSignature", value(s.errorSignature()))
                .put("deviceModel", value(d.deviceModel()))
                .put("manufacturer", value(d.manufacturer()))
                .put("soc", value(d.soc()))
                .put("gpuRenderer", value(d.gpuRenderer()))
                .put("androidApi", integer(d.androidApi()))
                .put("totalRamGb", integer(d.totalRamGb()))
                .put("avfModuleVersion", value(s.avfModuleVersion()))
                .put("avfSnapshotHash", value(s.avfSnapshotHash()))
                .put("ubuntuVerdict", value(s.ubuntuVerdict()))
                .put("windowsVerdict", value(s.windowsVerdict()))
                .put("gpuAccelVerdict", value(s.gpuAccelVerdict()))
                .put("softRenderVerdict", value(s.softRenderVerdict()))
                .put("multicoreReady", new JSONObject().put("booleanValue", s.multicoreReady()))
                .put("gpuVendor", value(s.gpuVendor()))
                .put("gpuDriverVersion", value(s.gpuDriverVersion()))
                .put("gpuFailStage", value(s.gpuFailStage()))
                .put("windowsSmpCpus", integer(s.windowsSmpCpus()))
                .put("windowsAcpiTables", value(s.windowsAcpiTables()))
                .put("logTail", value(s.logTail()))
                .put("logBytes", integer(s.logBytes()))
                .put("logTruncated", new JSONObject().put("booleanValue", s.logTruncated()));
    }

    static int appVersionCode(Context context) {
        try {
            var info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            return (int) Math.max(1L, Math.min(Integer.MAX_VALUE, info.getLongVersionCode()));
        } catch (Exception ignored) {
            return 1;
        }
    }

    static com.example.winavf.diagnostics.DiagnosticReportBuilder.DeviceInfo collectDeviceInfo(Context context) {
        int totalRamGb = 0;
        try {
            var memory = new android.app.ActivityManager.MemoryInfo();
            var am = context.getSystemService(android.app.ActivityManager.class);
            if (am != null) {
                am.getMemoryInfo(memory);
                long gib = 1L << 30;
                totalRamGb = (int) Math.max(0L, Math.min(512L, (memory.totalMem + gib - 1) / gib));
            }
        } catch (Throwable ignored) {}
        String soc = ((android.os.Build.SOC_MANUFACTURER == null ? "" : android.os.Build.SOC_MANUFACTURER)
                + " " + (android.os.Build.SOC_MODEL == null ? "" : android.os.Build.SOC_MODEL)).trim();
        if (soc.isEmpty()) soc = android.os.Build.HARDWARE == null ? "unknown" : android.os.Build.HARDWARE;
        String gpu = detectGpuRenderer();
        return new com.example.winavf.diagnostics.DiagnosticReportBuilder.DeviceInfo(
                android.os.Build.MODEL,
                android.os.Build.MANUFACTURER,
                soc,
                gpu,
                android.os.Build.VERSION.SDK_INT,
                totalRamGb);
    }

    private static volatile String cachedGpuRenderer;

    private static String detectGpuRenderer() {
        if (cachedGpuRenderer != null) return cachedGpuRenderer;
        var report = GpuAccelerationProbe.run();
        if (report.gpuName() != null && !report.gpuName().isEmpty() && !"unknown".equalsIgnoreCase(report.gpuName())) {
            cachedGpuRenderer = report.gpuName();
            return cachedGpuRenderer;
        }
        return "unknown";
    }

    static String readMavkReportTail(Context context) {
        File dir = context.getExternalFilesDir(null);
        if (dir == null) dir = context.getFilesDir();
        StringBuilder out = new StringBuilder();
        String exitCode = readFileTail(new File(dir, "mavk-runtime-exit.txt"), 128);
        if (!exitCode.isEmpty()) out.append("MAVK_EXIT=").append(exitCode.trim()).append('\n');
        String reportTail = readFileTail(new File(dir, "mavk-runtime-report.txt"), 12288);
        if (!reportTail.isEmpty()) out.append(reportTail);
        return out.toString().trim();
    }

    /**
     * Collects real crosvm / AVF host logs for `diagnostic_reports`:
     * - Windows: `filesDir/windows-setup-runtime/crosvm.log` + filtered process logcat.
     * - Ubuntu: filtered process logcat (`UAVF-*`, `OpenAVF*`, `crosvm`, `VirtualMachine`, `virtmgr`).
     */
    static String readCrosvmLogTail(Context context, boolean windows) {
        StringBuilder out = new StringBuilder();
        if (windows) {
            File crosvmLog = new File(new File(context.getFilesDir(), "windows-setup-runtime"), "crosvm.log");
            String fileTail = readFileTail(crosvmLog, 12288);
            if (!fileTail.isEmpty()) {
                out.append("# windows-setup-runtime/crosvm.log\n").append(fileTail.trim()).append('\n');
            }
        }
        String logcat = readProcessLogcatTail(false, 12288);
        if (!logcat.isEmpty()) {
            out.append("# logcat(pid=").append(android.os.Process.myPid()).append(")\n").append(logcat);
        }
        return out.toString().trim();
    }

    /**
     * Collects display / GPU bridge logs:
     * - Windows: `filesDir/vkb/vkb-server.log` + display-tagged process logcat.
     * - Ubuntu: display-tagged process logcat (`UAVF-H264`, `UAVF-Mavk`, `UAVF-Display`, `GDM`, `Xorg`).
     */
    static String readDisplayLogTail(Context context, boolean windows) {
        StringBuilder out = new StringBuilder();
        if (windows) {
            File vkbLog = new File(new File(context.getFilesDir(), "vkb"), "vkb-server.log");
            String vkbTail = readFileTail(vkbLog, 8192);
            if (!vkbTail.isEmpty()) {
                out.append("# vkb/vkb-server.log\n").append(vkbTail.trim()).append('\n');
            }
        }
        String dispLogcat = readProcessLogcatTail(true, 6144);
        if (!dispLogcat.isEmpty()) {
            out.append("# display-logcat\n").append(dispLogcat);
        }
        return out.toString().trim();
    }

    private static String readProcessLogcatTail(boolean displayOnly, int maxBytes) {
        Process proc = null;
        try {
            int pid = android.os.Process.myPid();
            proc = new ProcessBuilder("logcat", "-d", "-v", "time", "--pid=" + pid, "-t", "180")
                    .redirectErrorStream(true)
                    .start();
            var sb = new StringBuilder();
            try (var reader = new java.io.BufferedReader(
                    new java.io.InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    String lower = line.toLowerCase(Locale.ROOT);
                    boolean match = displayOnly
                            ? (lower.contains("uavf-h264") || lower.contains("uavf-winmali")
                               || lower.contains("uavf-display") || lower.contains("uavf-mavk")
                               || lower.contains("vkb") || lower.contains("gdm")
                               || lower.contains("wayland") || lower.contains("xorg")
                               || lower.contains("surface") || lower.contains("vulkan"))
                            : (lower.contains("uavf-") || lower.contains("openavf")
                               || lower.contains("u-avf") || lower.contains("crosvm")
                               || lower.contains("virtualmachine") || lower.contains("virtmgr")
                               || lower.contains("androidruntime") || lower.contains("fatal")
                               || lower.contains("sigsegv") || lower.contains("sigabrt")
                               || lower.contains("exception") || lower.contains("error"));
                    if (!match) continue;
                    sb.append(line).append('\n');
                    if (sb.length() > maxBytes * 2) {
                        sb.delete(0, sb.length() - maxBytes);
                    }
                }
            }
            if (!proc.waitFor(1500, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                proc.destroyForcibly();
            }
            String result = sb.toString().trim();
            if (result.length() > maxBytes) {
                result = result.substring(result.length() - maxBytes);
            }
            return result;
        } catch (Throwable ignored) {
            if (proc != null) proc.destroyForcibly();
            return "";
        }
    }

    /** Reads the tail of a binary-mixed UART file (such as `serial.bin`) as clean printable ASCII lines. */
    static String readSanitizedBinaryTail(File file, int maxBytes) {
        if (file == null || !file.isFile() || file.length() <= 0) return "";
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            long len = raf.length();
            int toRead = (int) Math.min(len, Math.max(maxBytes * 2L, 32768L));
            raf.seek(len - toRead);
            byte[] buf = new byte[toRead];
            raf.readFully(buf);
            String cleaned = sanitizePrintableAscii(buf);
            if (cleaned.length() > maxBytes) {
                cleaned = cleaned.substring(cleaned.length() - maxBytes);
            }
            return cleaned;
        } catch (Exception ignored) {
            return "";
        }
    }

    /** Filters raw UART/KD bytes down to printable ASCII lines, stripping binary KD packet noise. */
    static String sanitizePrintableAscii(byte[] raw) {
        if (raw == null || raw.length == 0) return "";
        StringBuilder out = new StringBuilder();
        StringBuilder line = new StringBuilder();
        for (byte b : raw) {
            int c = b & 0xff;
            if (c == '\n') {
                String trimmed = line.toString().trim();
                if (trimmed.length() >= 3 && hasReadableToken(trimmed)) {
                    out.append(trimmed).append('\n');
                }
                line.setLength(0);
            } else if (c == '\r') {
                // ignore CR
            } else if (c == '\t' || (c >= 0x20 && c <= 0x7e)) {
                line.append((char) c);
            }
        }
        String tail = line.toString().trim();
        if (tail.length() >= 3 && hasReadableToken(tail)) {
            out.append(tail);
        }
        return out.toString().trim();
    }

    private static boolean hasReadableToken(String s) {
        int alnum = 0;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if ((ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9')) {
                alnum++;
            }
        }
        return alnum >= 3 && (alnum * 2 >= s.length() || alnum >= 6);
    }

    static String readFileTail(File file, int maxBytes) {
        if (file == null || !file.isFile() || file.length() <= 0) return "";
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            long len = raf.length();
            int toRead = (int) Math.min(len, maxBytes);
            raf.seek(len - toRead);
            byte[] buf = new byte[toRead];
            raf.readFully(buf);
            return new String(buf, StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            return "";
        }
    }

    private static String incidentKind(String message) {
        String detail = message.toLowerCase(Locale.ROOT);
        if (detail.contains("kd memory")) return "KD_MEMORY_REPLY";
        if (detail.contains("vsock") || detail.contains("first windows frame") || detail.contains("display")) {
            return "DISPLAY_CONNECTION";
        }
        if (detail.contains("avf") || detail.contains("virtualmachine")) return "AVF_RUNTIME";
        return "GUEST_RUNTIME";
    }
    private static boolean sameFields(JSONObject left,JSONObject right)throws JSONException {
        if(left.length()!=right.length())return false;
        for(java.util.Iterator<String> it=right.keys();it.hasNext();) {
            String key=it.next();
            if(!left.has(key))return false;
            Object a=left.get(key),b=right.get(key);
            if(a instanceof JSONObject && b instanceof JSONObject) {
                if(!sameFields((JSONObject)a,(JSONObject)b))return false;
            } else if(!a.equals(b))return false;
        }
        return true;
    }

    private static JSONObject safeDetails(JSONObject input,boolean stages)throws Exception {
        JSONObject output=new JSONObject();
        if(input==null)return output;
        var profileFields=java.util.Set.of("memoryMiB","cpuCount","protectedVm","network","storage","gpu","share",
                "recommendedBackend","recommendedRenderer","recommendedTransport","recommendedTopology","confidence","buildHash","runtimeHash");
        for(java.util.Iterator<String> it=input.keys();it.hasNext();) {
            String name=it.next();
            if(!(stages ? CompatibilityReportSchema.supportsStage(name) : profileFields.contains(name)))
                throw new IOException("Unsupported compatibility field: " + name);
            Object item=input.get(name);
            if(stages) {
                if(!(item instanceof String)||!java.util.Set.of("pass","fail","not_tested","not_selected","blocked","unsupported","timeout").contains(item))
                    throw new IOException("Invalid stage result");
                output.put(name,value((String)item));
            } else if(name.equals("memoryMiB")||name.equals("cpuCount")) {
                if(!(item instanceof Integer||item instanceof Long))throw new IOException("Invalid profile number");
                long number=((Number)item).longValue();
                if(number<0||number>(name.equals("cpuCount")?999:1048576))throw new IOException("Profile number out of range");
                output.put(name,integer(number));
            } else if(name.equals("protectedVm")) {
                if(!(item instanceof Boolean))throw new IOException("Invalid profile boolean");
                output.put(name,new JSONObject().put("booleanValue",item));
            } else if(name.equals("buildHash")||name.equals("runtimeHash")) {
                if(!(item instanceof String)||!((String)item).matches("[a-f0-9]{64}"))throw new IOException("Invalid profile hash");
                output.put(name,value((String)item));
            } else if(name.startsWith("recommended")||name.equals("confidence")) {
                if(!(item instanceof String)||!((String)item).matches("[A-Za-z0-9_. -]{1,64}"))throw new IOException("Invalid recommendation");
                output.put(name,value((String)item));
            } else {
                if(!(item instanceof String)||!java.util.Set.of("unknown","disabled","enabled","unsupported","unavailable","software","virgl","venus","nat","shared","private").contains(item))
                    throw new IOException("Invalid profile mode");
                output.put(name,value((String)item));
            }
        }
        return output;
    }
    private static JSONObject create(String path,JSONObject fields)throws JSONException {
        return new JSONObject().put("update",new JSONObject().put("name",DOCUMENTS+path).put("fields",fields))
                .put("currentDocument",new JSONObject().put("exists",false));
    }
    private static JSONObject getDocument(String path,String token)throws Exception {
        return request(FIRESTORE+path,null,null,token,true);
    }
    static JSONObject value(String v)throws Exception{return new JSONObject().put("stringValue",v==null?"":v);}
    static JSONObject integer(long value)throws JSONException{return new JSONObject().put("integerValue",Long.toString(value));}
    static JSONObject map(JSONObject v)throws Exception{return new JSONObject().put("mapValue",new JSONObject().put("fields",v));}
    private static SecretKey key()throws Exception {
        KeyStore store=KeyStore.getInstance("AndroidKeyStore");store.load(null);
        if(!store.containsAlias(ALIAS)) {
            KeyGenerator g=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
            g.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());g.generateKey();
        }
        return (SecretKey)store.getKey(ALIAS,null);
    }
    private static String seal(String text)throws Exception {
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.ENCRYPT_MODE,key());
        return Base64.encodeToString(c.getIV(),Base64.NO_WRAP)+":"+Base64.encodeToString(c.doFinal(text.getBytes(StandardCharsets.UTF_8)),Base64.NO_WRAP);
    }
    private static String unseal(String text)throws Exception {
        String[] p=text.split(":",2);Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,Base64.decode(p[0],Base64.NO_WRAP)));
        return new String(c.doFinal(Base64.decode(p[1],Base64.NO_WRAP)),StandardCharsets.UTF_8);
    }
    private static JSONObject post(String url,String type,String body,String token)throws Exception {
        return request(url,type,body,token,false);
    }
    private static JSONObject request(String url,String type,String body,String token,boolean missingOk)throws Exception {
        HttpsURLConnection c=(HttpsURLConnection)new URL(url).openConnection();
        c.setInstanceFollowRedirects(false);c.setConnectTimeout(15000);c.setReadTimeout(15000);
        c.setRequestMethod(body==null?"GET":"POST");
        if(token!=null)c.setRequestProperty("Authorization","Bearer "+token);
        try {
            if(body!=null) {
                c.setDoOutput(true);c.setRequestProperty("Content-Type",type);
                byte[] data=body.getBytes(StandardCharsets.UTF_8);c.setFixedLengthStreamingMode(data.length);
                try(OutputStream out=c.getOutputStream()){out.write(data);}
            }
            int status=c.getResponseCode();
            if(missingOk&&status==404)return null;
            if(status<200||status>=300) {
                String detail="";
                try(InputStream error=c.getErrorStream()) {
                    if(error!=null) {
                        byte[] response=error.readNBytes(8192);
                        detail=new JSONObject(new String(response,StandardCharsets.UTF_8)).getJSONObject("error").optString("message","");
                    }
                } catch(Exception ignored) {}
                throw new IOException((url.contains("firestore")?"Firestore":"Auth")+" HTTP "+status+" "+detail.substring(0,Math.min(160,detail.length())));
            }
            try(InputStream in=c.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()) {
                byte[] b=new byte[4096];int n;while((n=in.read(b))>=0){if(out.size()+n>65536)throw new IOException("Response too large");out.write(b,0,n);}
                return new JSONObject(out.toString(StandardCharsets.UTF_8));
            }
        } finally {c.disconnect();}
    }
}
