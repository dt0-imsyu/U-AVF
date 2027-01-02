// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf.components;

import android.content.Context;
import android.net.Uri;
import android.util.Log;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Coordinates modular component discovery (`components.json`), multi-component download queue,
 * true HTTP `206 Partial Content` Range resume from the last saved byte, SHA-256 verification,
 * bit-exact Ubuntu deduplicated image assembly, multi-version retention, base component protection,
 * and local SAF import.
 */
public final class ComponentManager {
    private static final String TAG = "OpenAVF-Components";

    /** Switch this single constant from `components-staging` to `v1.3.0` on public release. */
    public static final String RELEASE_TAG = "components-staging";
    public static final String BASE_RELEASE_URL =
            "https://github.com/dt0-imsyu/U-AVF/releases/download/" + RELEASE_TAG + "/";
    public static final String MANIFEST_URL = BASE_RELEASE_URL + "components.json";

    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int READ_TIMEOUT_MS = 30_000;
    private static final int MAX_REDIRECTS = 6;
    private static final String CACHED_MANIFEST = "components-manifest.json";

    public enum InstallState {
        BUNDLED,
        INSTALLED,
        NOT_INSTALLED,
        UPDATE_AVAILABLE,
        QUEUED,
        DOWNLOADING
    }

    public enum TransferStage {
        IDLE,
        CHECKING_SPACE,
        DOWNLOADING,
        VERIFYING_SHA256,
        EXTRACTING,
        DONE,
        ERROR,
        CANCELLED
    }

    public record TransferStatus(
            String componentId,
            String version,
            TransferStage stage,
            long downloadedBytes,
            long totalBytes,
            long speedBytesPerSec,
            String errorMessage
    ) {
        public static final TransferStatus EMPTY =
                new TransferStatus("", "", TransferStage.IDLE, 0L, 0L, 0L, "");

        public int percent() {
            if (stage == TransferStage.DONE) return 100;
            if (stage == TransferStage.VERIFYING_SHA256) return 96;
            if (stage == TransferStage.EXTRACTING) return 98;
            if (totalBytes <= 0L) return 0;
            return (int) Math.max(0L, Math.min(95L, (downloadedBytes * 95L) / totalBytes));
        }

        public boolean active() {
            return stage == TransferStage.CHECKING_SPACE
                    || stage == TransferStage.DOWNLOADING
                    || stage == TransferStage.VERIFYING_SHA256
                    || stage == TransferStage.EXTRACTING;
        }
    }

    public record VersionChoice(
            String version,
            boolean active,
            boolean installed,
            boolean bundled,
            boolean remoteAvailable,
            boolean canDelete,
            long archiveBytes,
            long diskBytes,
            String url,
            String sha256
    ) {}

    public record ComponentEntry(
            ComponentCatalog.ComponentSpec spec,
            InstallState state,
            String installedVersion,
            String previousVersion,
            boolean bundledInApk,
            boolean canRollback,
            boolean canRemove,
            long installedBytes,
            long partialBytes,
            long partialTotalBytes,
            int partialPercent,
            String partialVersion,
            List<VersionChoice> versions
    ) {}

    private record QueuedTask(
            String componentId,
            String requestedVersion,
            Runnable onSuccess,
            Consumer<String> onError
    ) {}

    private static volatile ComponentManager instance;

    private final Context appContext;
    private final ComponentStorage storage;
    private final String manifestUrl;
    private final String baseReleaseUrl;
    private final Predicate<String> bundledCheck;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "OpenAVF-Components");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService manifestExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "OpenAVF-Components-Manifest");
        t.setDaemon(true);
        return t;
    });
    private final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final Object queueLock = new Object();
    private final Deque<QueuedTask> pendingQueue = new ArrayDeque<>();
    private boolean taskRunning = false;

    private volatile ComponentCatalog.Manifest remoteManifest;
    private volatile boolean checkingUpdates = false;
    private volatile String lastCheckError = "";
    private volatile long lastCheckedMs = 0L;
    private volatile TransferStatus transfer = TransferStatus.EMPTY;
    private volatile AtomicBoolean activeCancel = new AtomicBoolean(false);
    private volatile HttpURLConnection activeConnection;

    private ComponentManager(Context context) {
        this.appContext = context.getApplicationContext();
        this.storage = new ComponentStorage(new File(appContext.getFilesDir(), "components"));
        this.manifestUrl = MANIFEST_URL;
        this.baseReleaseUrl = BASE_RELEASE_URL;
        this.bundledCheck = this::checkBundledInApk;
        loadCachedManifest();
    }

    /** Host-testable constructor for unit tests with a local HTTP server and custom storage. */
    ComponentManager(ComponentStorage storage, String manifestUrl, String baseReleaseUrl, Predicate<String> bundledCheck) {
        this.appContext = null;
        this.storage = storage;
        this.manifestUrl = manifestUrl;
        this.baseReleaseUrl = baseReleaseUrl;
        this.bundledCheck = bundledCheck != null ? bundledCheck : id -> false;
        loadCachedManifest();
    }

    public static ComponentManager get(Context context) {
        ComponentManager existing = instance;
        if (existing != null) return existing;
        synchronized (ComponentManager.class) {
            if (instance == null) instance = new ComponentManager(context);
            return instance;
        }
    }

    public ComponentStorage storage() { return storage; }
    public TransferStatus transfer() { return transfer; }
    public boolean isCheckingUpdates() { return checkingUpdates; }
    public String lastCheckError() { return lastCheckError; }
    public long lastCheckedMs() { return lastCheckedMs; }

    public int queuedCount() {
        synchronized (queueLock) {
            return pendingQueue.size();
        }
    }

    public boolean isQueued(String componentId) {
        if (componentId == null || componentId.isEmpty()) return false;
        synchronized (queueLock) {
            for (QueuedTask t : pendingQueue) {
                if (componentId.equals(t.componentId())) return true;
            }
            return false;
        }
    }

    public void addListener(Runnable listener) { listeners.addIfAbsent(listener); }
    public void removeListener(Runnable listener) { listeners.remove(listener); }
    private void notifyChanged() {
        for (Runnable r : listeners) {
            try { r.run(); } catch (Throwable ignored) {}
        }
    }

    /** Returns true when the component's files are available (installed on disk OR bundled in APK). */
    public boolean isComponentReady(String id) {
        if (storage.readInstalled(id) != null) return true;
        return isBundledInApk(id);
    }

    /** Detects whether the component's core files are already packaged inside this APK's assets. */
    public boolean isBundledInApk(String id) {
        return bundledCheck.test(id);
    }

    private boolean checkBundledInApk(String id) {
        if (appContext == null) return false;
        return switch (id) {
            case ComponentCatalog.ID_DIAGNOSTICS ->
                    ComponentAssetStore.existsInApkAssets(appContext, "uavf-compat125-v1-boot.img")
                            && ComponentAssetStore.existsInApkAssets(appContext, "uavf-compat125-v1-wrapper.Image");
            case ComponentCatalog.ID_UBUNTU_RUNTIME ->
                    ComponentAssetStore.existsInApkAssets(appContext, "uavf-install-platform-prefix-gdm-share.img")
                            || ComponentAssetStore.existsInApkAssets(appContext, "uavf-compat125-software-x11-prefix.img");
            case ComponentCatalog.ID_WINDOWS_RUNTIME ->
                    ComponentAssetStore.existsInApkAssets(appContext, "windows-setup/iso-boot-runtime.zip")
                            && ComponentAssetStore.existsInApkAssets(appContext, "u-boot-wrapper-v24.Image");
            case ComponentCatalog.ID_WINDOWS_DRIVERS -> false;
            default -> false;
        };
    }

    /**
     * Protection rule for base components:
     * - Built-in components (`diagnostics-pack`, `windows-runtime-pack`) cannot be removed as a whole.
     * - `windows-driver-pack` cannot be removed completely once installed (base driver stays protected;
     *   only extra/old versions can be deleted when 2+ versions exist).
     * - Optional `ubuntu-runtime-pack` can be freely removed completely.
     */
    public boolean isProtectedBaseComponent(String id) {
        return isBundledInApk(id)
                || ComponentCatalog.ID_DIAGNOSTICS.equals(id)
                || ComponentCatalog.ID_WINDOWS_RUNTIME.equals(id)
                || ComponentCatalog.ID_WINDOWS_DRIVERS.equals(id);
    }

    public boolean canDeleteSavedVersion(String id, String version, List<ComponentStorage.SavedVersion> savedVersions, boolean bundled) {
        if (version == null || version.isEmpty()) return false;
        boolean exists = false;
        for (ComponentStorage.SavedVersion sv : savedVersions) {
            if (version.equals(sv.meta().version())) {
                exists = true;
                break;
            }
        }
        if (!exists) return false;
        // Built-in components: downloaded overrides CAN be deleted (falls back to built-in APK version).
        if (bundled) return true;
        // Windows drivers: protect the sole/last installed base driver version!
        if (ComponentCatalog.ID_WINDOWS_DRIVERS.equals(id)) {
            return savedVersions.size() > 1;
        }
        return true;
    }

    public List<ComponentEntry> entries() {
        Map<String, ComponentCatalog.ComponentSpec> defaults = ComponentCatalog.defaults(baseReleaseUrl);
        List<ComponentCatalog.ComponentSpec> specs = ComponentCatalog.mergeOrdered(defaults, remoteManifest);
        TransferStatus currentTransfer = transfer;
        List<ComponentEntry> result = new ArrayList<>(specs.size());
        for (ComponentCatalog.ComponentSpec spec : specs) {
            ComponentStorage.InstalledMeta installed = storage.readInstalled(spec.id());
            ComponentStorage.InstalledMeta previous = storage.readPrevious(spec.id());
            boolean bundled = isBundledInApk(spec.id());
            String activeVersion = installed != null
                    ? installed.version()
                    : (bundled ? (spec.bundledVersion().isEmpty() ? spec.version() : spec.bundledVersion()) : "");
            boolean hasUpdate = !activeVersion.isEmpty()
                    && remoteManifest != null
                    && remoteManifest.components().containsKey(spec.id())
                    && ComponentCatalog.compareVersions(spec.version(), activeVersion) > 0;
            boolean isDownloading = currentTransfer.active() && spec.id().equals(currentTransfer.componentId());
            boolean queued = !isDownloading && isQueued(spec.id());

            InstallState state;
            if (isDownloading) {
                state = InstallState.DOWNLOADING;
            } else if (queued) {
                state = InstallState.QUEUED;
            } else if (hasUpdate) {
                state = InstallState.UPDATE_AVAILABLE;
            } else if (installed != null) {
                state = InstallState.INSTALLED;
            } else if (bundled) {
                state = InstallState.BUNDLED;
            } else {
                state = InstallState.NOT_INSTALLED;
            }

            boolean canRollback = (previous != null) || (installed != null && bundled);
            String prevVer = previous != null
                    ? previous.version()
                    : ((installed != null && bundled)
                        ? (spec.bundledVersion().isEmpty() ? "bundled" : spec.bundledVersion())
                        : "");
            List<ComponentStorage.SavedVersion> savedVersions = storage.listInstalledVersions(spec.id());
            // Only optional components (like ubuntu-runtime-pack) allow full component deletion.
            boolean canRemove = !savedVersions.isEmpty() && !isProtectedBaseComponent(spec.id());
            long bytes = storage.componentUsedBytes(spec.id());

            // Check resumable partial download (.part + .meta.json matching current release)
            ComponentStorage.PartialDownload partial = storage.readPartialDownload(spec.id());
            long partialBytes = 0L;
            long partialTotal = 0L;
            int partialPct = 0;
            String partialVer = "";
            if (partial != null) {
                ComponentCatalog.VersionRelease targetRel = spec.releaseFor(partial.version());
                if (partial.matches(targetRel.version(), targetRel.sha256())) {
                    partialBytes = partial.downloadedBytes();
                    partialTotal = Math.max(partial.totalBytes(), targetRel.archiveBytes());
                    partialPct = partialTotal > 0L
                            ? (int) Math.max(1L, Math.min(95L, (partialBytes * 95L) / partialTotal))
                            : partial.percent();
                    partialVer = partial.version();
                }
            }

            List<VersionChoice> versions = buildVersionChoices(spec, installed, savedVersions, bundled);

            result.add(new ComponentEntry(
                    spec, state, activeVersion, prevVer, bundled, canRollback, canRemove, bytes,
                    partialBytes, partialTotal, partialPct, partialVer, versions
            ));
        }
        return result;
    }

    private List<VersionChoice> buildVersionChoices(
            ComponentCatalog.ComponentSpec spec,
            ComponentStorage.InstalledMeta activeInstalled,
            List<ComponentStorage.SavedVersion> savedVersions,
            boolean bundled
    ) {
        Map<String, ComponentStorage.SavedVersion> savedByVer = new LinkedHashMap<>();
        for (ComponentStorage.SavedVersion sv : savedVersions) {
            savedByVer.put(sv.meta().version(), sv);
        }
        Map<String, ComponentCatalog.VersionRelease> remoteByVer = new LinkedHashMap<>();
        for (ComponentCatalog.VersionRelease rel : spec.releases()) {
            if (!rel.version().isEmpty()) remoteByVer.put(rel.version(), rel);
        }
        String bundledVer = bundled
                ? (spec.bundledVersion().isEmpty() ? spec.version() : spec.bundledVersion())
                : "";

        var allVersions = new java.util.LinkedHashSet<String>();
        allVersions.addAll(remoteByVer.keySet());
        allVersions.addAll(savedByVer.keySet());
        if (!bundledVer.isEmpty()) allVersions.add(bundledVer);

        List<String> sorted = new ArrayList<>(allVersions);
        sorted.sort((a, b) -> ComponentCatalog.compareVersions(b, a));

        List<VersionChoice> choices = new ArrayList<>(sorted.size());
        for (String ver : sorted) {
            ComponentStorage.SavedVersion saved = savedByVer.get(ver);
            ComponentCatalog.VersionRelease rel = remoteByVer.get(ver);
            boolean isBundledVer = bundled && ver.equals(bundledVer);
            boolean isInstalled = saved != null;
            boolean isActive = (activeInstalled != null && ver.equals(activeInstalled.version()))
                    || (activeInstalled == null && isBundledVer);
            boolean remoteAvail = rel != null && !rel.url().isEmpty();
            boolean canDel = isInstalled && canDeleteSavedVersion(spec.id(), ver, savedVersions, bundled);
            choices.add(new VersionChoice(
                    ver,
                    isActive,
                    isInstalled,
                    isBundledVer,
                    remoteAvail,
                    canDel,
                    rel != null ? rel.archiveBytes() : 0L,
                    saved != null ? saved.diskBytes() : 0L,
                    rel != null ? rel.url() : "",
                    rel != null ? rel.sha256() : ""
            ));
        }
        return Collections.unmodifiableList(choices);
    }

    public ComponentEntry entryFor(String id) {
        for (ComponentEntry e : entries()) {
            if (e.spec().id().equals(id)) return e;
        }
        return null;
    }

    public void checkForUpdatesAsync(Runnable onComplete) {
        if (checkingUpdates) return;
        checkingUpdates = true;
        lastCheckError = "";
        notifyChanged();
        manifestExecutor.execute(() -> {
            try {
                String body = fetchString(manifestUrl);
                ComponentCatalog.Manifest parsed = ComponentCatalog.parseManifest(body);
                remoteManifest = parsed;
                lastCheckedMs = System.currentTimeMillis();
                lastCheckError = "";
                saveCachedManifest(body);
                logInfo("Loaded components.json (" + parsed.components().size()
                        + " components, channel=" + parsed.channel() + ")");
            } catch (Exception error) {
                lastCheckError = error.getMessage() != null ? error.getMessage() : error.getClass().getSimpleName();
                logWarn("Failed to refresh components.json: " + lastCheckError, null);
            } finally {
                checkingUpdates = false;
                notifyChanged();
                if (onComplete != null) onComplete.run();
            }
        });
    }

    /** Enqueues or starts downloading the latest version of `componentId`. */
    public void downloadAndInstall(String componentId, Runnable onSuccess, Consumer<String> onError) {
        downloadAndInstallVersion(componentId, "", onSuccess, onError);
    }

    /**
     * Enqueues or starts downloading a specific version of `componentId` while keeping older saved versions.
     * If another download is already active, `componentId` enters `InstallState.QUEUED` and starts
     * automatically as soon as earlier tasks finish.
     */
    public void downloadAndInstallVersion(
            String componentId,
            String requestedVersion,
            Runnable onSuccess,
            Consumer<String> onError
    ) {
        if (componentId == null || componentId.isBlank()) return;
        String reqVer = requestedVersion != null ? requestedVersion.trim() : "";
        QueuedTask task = new QueuedTask(componentId, reqVer, onSuccess, onError);

        synchronized (queueLock) {
            if (transfer.active() && componentId.equals(transfer.componentId())) {
                return;
            }
            for (QueuedTask existing : pendingQueue) {
                if (componentId.equals(existing.componentId())) {
                    return;
                }
            }
            pendingQueue.addLast(task);
            if (!taskRunning) {
                startNextQueuedLocked();
            }
        }
        notifyChanged();
    }

    /** Removes a component from the waiting queue without interrupting the currently downloading component. */
    public boolean cancelQueuedDownload(String componentId) {
        boolean removed = false;
        synchronized (queueLock) {
            var it = pendingQueue.iterator();
            while (it.hasNext()) {
                if (componentId.equals(it.next().componentId())) {
                    it.remove();
                    removed = true;
                }
            }
        }
        if (removed) notifyChanged();
        return removed;
    }

    /** Discards any saved `.part` partial download for `componentId`. */
    public void discardPartialDownload(String componentId) {
        if (componentId == null || componentId.isEmpty()) return;
        if (transfer.active() && componentId.equals(transfer.componentId())) {
            cancelActiveTransfer();
            return;
        }
        storage.cleanStaging(componentId);
        if (componentId.equals(transfer.componentId()) && !transfer.active()) {
            transfer = TransferStatus.EMPTY;
        }
        notifyChanged();
    }

    private void startNextQueuedLocked() {
        QueuedTask next = pendingQueue.pollFirst();
        if (next == null) {
            taskRunning = false;
            return;
        }
        taskRunning = true;
        AtomicBoolean cancel = new AtomicBoolean(false);
        activeCancel = cancel;

        // If we already have a resumable partial download on disk, initialize transfer with those bytes
        // immediately so the UI resumes at the saved % instead of flashing 0%!
        ComponentStorage.PartialDownload existingPartial = storage.readPartialDownload(next.componentId());
        long initBytes = 0L;
        long initTotal = 0L;
        if (existingPartial != null && (next.requestedVersion().isEmpty()
                || next.requestedVersion().equals(existingPartial.version()))) {
            initBytes = existingPartial.downloadedBytes();
            initTotal = existingPartial.totalBytes();
        }
        transfer = new TransferStatus(
                next.componentId(), next.requestedVersion(),
                TransferStage.CHECKING_SPACE, initBytes, initTotal, 0L, ""
        );
        executor.execute(() -> runQueuedTask(next, cancel));
    }

    private void runQueuedTask(QueuedTask task, AtomicBoolean cancel) {
        String componentId = task.componentId();
        String reqVer = task.requestedVersion();
        try {
            // Refresh manifest automatically if we don't have exact sha256/url metadata yet.
            if (remoteManifest == null || !remoteManifest.components().containsKey(componentId)
                    || remoteManifest.components().get(componentId).sha256().isEmpty()) {
                try {
                    String body = fetchString(manifestUrl);
                    remoteManifest = ComponentCatalog.parseManifest(body);
                    lastCheckedMs = System.currentTimeMillis();
                    saveCachedManifest(body);
                } catch (Exception fetchErr) {
                    if (remoteManifest == null) {
                        throw new IOException("Could not load component manifest: " + fetchErr.getMessage(), fetchErr);
                    }
                }
            }
            if (cancel.get()) throw new ComponentStorage.CancelledException();

            ComponentEntry entry = entryFor(componentId);
            if (entry == null) throw new IOException("Unknown component: " + componentId);
            ComponentCatalog.ComponentSpec spec = entry.spec();
            ComponentCatalog.VersionRelease release = spec.releaseFor(reqVer);
            if (release.url().isEmpty()) throw new IOException("Missing download URL for " + componentId);

            final String targetVer = release.version();
            final String expectedSha = release.sha256() == null ? "" : release.sha256().trim();
            if (!expectedSha.matches("[A-Fa-f0-9]{64}")) {
                throw new IOException("Component manifest is missing a valid SHA-256 checksum for " + componentId);
            }

            // Validate any saved partial download against target version + expected SHA-256.
            File stageDir = storage.stagingDir(componentId);
            stageDir.mkdirs();
            File partFile = storage.partialArchiveFile(componentId);
            ComponentStorage.PartialDownload savedPartial = storage.readPartialDownload(componentId);
            long existingBytes = 0L;
            if (savedPartial != null && savedPartial.matches(targetVer, expectedSha)) {
                if (release.archiveBytes() <= 0L || savedPartial.downloadedBytes() <= release.archiveBytes()) {
                    existingBytes = savedPartial.downloadedBytes();
                } else {
                    storage.cleanStaging(componentId);
                    stageDir.mkdirs();
                }
            } else if (partFile.exists()) {
                // Version or SHA-256 changed in manifest -> discard stale partial file cleanly.
                storage.cleanStaging(componentId);
                stageDir.mkdirs();
            }

            long totalExpected = Math.max(release.archiveBytes(), existingBytes);
            transfer = new TransferStatus(componentId, targetVer, TransferStage.CHECKING_SPACE,
                    existingBytes, totalExpected, 0L, "");
            notifyChanged();

            // Stage 1: Free disk space check BEFORE downloading (accounting for already-downloaded bytes).
            long remainingArchive = Math.max(0L, release.archiveBytes() - existingBytes);
            storage.requireSpace(remainingArchive, release.unpackedBytes());

            // Persist partial download metadata so network errors / app restarts can resume accurately.
            storage.writePartialDownloadMeta(componentId, targetVer, expectedSha, release.archiveBytes());

            // Stage 2: Streaming HTTP download with true Range resume (skip HTTP if already 100% downloaded).
            if (release.archiveBytes() <= 0L || existingBytes < release.archiveBytes()) {
                downloadWithResume(componentId, targetVer, release.url(), release.archiveBytes(), existingBytes, partFile, cancel);
            } else {
                logInfo("Partial file already complete for " + componentId + " v" + targetVer
                        + " (" + existingBytes + " bytes); skipping straight to SHA-256 verification");
            }

            // Stage 3: Strict SHA-256 verification + Stage 4: Safe extraction, dedup assembly & atomic install.
            transfer = new TransferStatus(componentId, targetVer, TransferStage.VERIFYING_SHA256,
                    partFile.length(), Math.max(release.archiveBytes(), partFile.length()), 0L, "");
            notifyChanged();

            storage.verifyAndInstallArchive(
                    componentId,
                    targetVer,
                    partFile,
                    expectedSha,
                    release.unpackedBytes(),
                    "remote",
                    cancel,
                    () -> {
                        transfer = new TransferStatus(componentId, targetVer, TransferStage.EXTRACTING,
                                partFile.length(), Math.max(release.archiveBytes(), partFile.length()), 0L, "");
                        notifyChanged();
                    }
            );

            transfer = new TransferStatus(componentId, targetVer, TransferStage.DONE,
                    release.archiveBytes(), release.archiveBytes(), 0L, "");
            notifyChanged();
            if (task.onSuccess() != null) task.onSuccess().run();
        } catch (ComponentStorage.CancelledException cancelled) {
            // Explicit user cancellation ALWAYS wipes partial staging data cleanly.
            storage.cleanStaging(componentId);
            transfer = new TransferStatus(componentId, reqVer, TransferStage.CANCELLED, 0L, 0L, 0L, "");
            notifyChanged();
        } catch (Exception error) {
            // On network/IO errors: preserve `.part` and `.meta.json` so next tap resumes from the last byte!
            String msg = error.getMessage() != null ? error.getMessage() : error.getClass().getSimpleName();
            logWarn("Component install interrupted for " + componentId + ": " + msg, error);
            long savedLen = storage.partialArchiveFile(componentId).isFile()
                    ? storage.partialArchiveFile(componentId).length()
                    : transfer.downloadedBytes();
            transfer = new TransferStatus(componentId, reqVer, TransferStage.ERROR,
                    savedLen, Math.max(transfer.totalBytes(), savedLen), 0L, msg);
            notifyChanged();
            if (task.onError() != null) task.onError().accept(msg);
        } finally {
            activeConnection = null;
            synchronized (queueLock) {
                if (!pendingQueue.isEmpty()) {
                    startNextQueuedLocked();
                } else {
                    taskRunning = false;
                }
            }
            notifyChanged();
        }
    }

    /** Instantaneously activates a saved version on disk, or switches back to the built-in APK version. */
    public boolean selectVersion(String componentId, String version, boolean useBundled) {
        try {
            if (useBundled && isBundledInApk(componentId)) {
                storage.activateBundled(componentId);
                notifyChanged();
                return true;
            }
            boolean ok = storage.activateVersion(componentId, version) != null;
            notifyChanged();
            return ok;
        } catch (IOException error) {
            logWarn("Failed to switch component " + componentId + " to version " + version, error);
            return false;
        }
    }

    /**
     * Deletes a single saved version on disk to reclaim storage space, respecting protection rules:
     * refuses to delete the last remaining installed version of `windows-driver-pack`.
     */
    public boolean deleteVersion(String componentId, String version) {
        boolean bundled = isBundledInApk(componentId);
        List<ComponentStorage.SavedVersion> saved = storage.listInstalledVersions(componentId);
        if (!canDeleteSavedVersion(componentId, version, saved, bundled)) {
            return false;
        }
        boolean ok = storage.removeVersion(componentId, version, bundled);
        notifyChanged();
        return ok;
    }

    /** Imports a local `.zip` / `.tar.gz` / `.tar.zst` component archive chosen via Android SAF. */
    public void importLocalArchive(Uri uri, String fallbackComponentId,
                                   Runnable onSuccess, Consumer<String> onError) {
        if (appContext == null) {
            if (onError != null) onError.accept("SAF import requires Android context");
            return;
        }
        AtomicBoolean cancel = new AtomicBoolean(false);
        String initialId = (fallbackComponentId != null && !fallbackComponentId.isEmpty())
                ? fallbackComponentId : "import";
        synchronized (queueLock) {
            if (taskRunning || transfer.active()) {
                if (onError != null) onError.accept("Another component operation is already in progress");
                return;
            }
            taskRunning = true;
            activeCancel = cancel;
            transfer = new TransferStatus(initialId, "", TransferStage.CHECKING_SPACE, 0L, 0L, 0L, "");
        }
        notifyChanged();

        executor.execute(() -> {
            File tmpCopy = new File(storage.rootDir(), "saf-import-" + System.nanoTime() + ".tmp");
            try {
                storage.rootDir().mkdirs();
                long copied = 0L;
                transfer = new TransferStatus(initialId, "", TransferStage.DOWNLOADING, 0L, 0L, 0L, "");
                notifyChanged();

                long lastUi = System.nanoTime();
                long lastBytes = 0L;
                try (InputStream in = appContext.getContentResolver().openInputStream(uri);
                     BufferedOutputStream out = new BufferedOutputStream(new FileOutputStream(tmpCopy))) {
                    if (in == null) throw new IOException("Cannot read selected file");
                    byte[] buf = new byte[1 << 17];
                    for (int n; (n = in.read(buf)) != -1;) {
                        if (cancel.get()) throw new ComponentStorage.CancelledException();
                        out.write(buf, 0, n);
                        copied += n;
                        long now = System.nanoTime();
                        if (now - lastUi >= 250_000_000L) {
                            long speed = (long) ((copied - lastBytes) / ((now - lastUi) / 1e9));
                            transfer = new TransferStatus(initialId, "", TransferStage.DOWNLOADING, copied, copied, speed, "");
                            notifyChanged();
                            lastUi = now;
                            lastBytes = copied;
                        }
                    }
                }
                ComponentStorage.InstalledMeta peeked = ComponentStorage.peekArchiveMeta(tmpCopy);
                String targetId = (peeked != null && !peeked.id().isEmpty())
                        ? peeked.id() : fallbackComponentId;
                if (targetId == null || targetId.isBlank()) {
                    throw new IOException("Archive is missing component-meta.json; select a valid OpenAVF component package.");
                }
                String targetVersion = (peeked != null && !peeked.version().isEmpty()) ? peeked.version() : "local";

                String expectedSha = "";
                ComponentEntry known = entryFor(targetId);
                if (known != null) {
                    for (ComponentCatalog.VersionRelease rel : known.spec().releases()) {
                        if (rel.version().equals(targetVersion)) {
                            expectedSha = rel.sha256();
                            break;
                        }
                    }
                }

                final long totalCopied = copied;
                transfer = new TransferStatus(targetId, targetVersion, TransferStage.VERIFYING_SHA256, totalCopied, totalCopied, 0L, "");
                notifyChanged();

                storage.verifyAndInstallArchive(
                        targetId,
                        targetVersion,
                        tmpCopy,
                        expectedSha,
                        totalCopied,
                        "local-import",
                        cancel,
                        () -> {
                            transfer = new TransferStatus(targetId, targetVersion, TransferStage.EXTRACTING, totalCopied, totalCopied, 0L, "");
                            notifyChanged();
                        }
                );

                transfer = new TransferStatus(targetId, targetVersion, TransferStage.DONE, totalCopied, totalCopied, 0L, "");
                notifyChanged();
                if (onSuccess != null) onSuccess.run();
            } catch (ComponentStorage.CancelledException cancelled) {
                transfer = new TransferStatus(initialId, "", TransferStage.CANCELLED, 0L, 0L, 0L, "");
                notifyChanged();
            } catch (Exception error) {
                String msg = error.getMessage() != null ? error.getMessage() : error.getClass().getSimpleName();
                logWarn("Local component import failed: " + msg, error);
                transfer = new TransferStatus(initialId, "", TransferStage.ERROR, 0L, 0L, 0L, msg);
                notifyChanged();
                if (onError != null) onError.accept(msg);
            } finally {
                try { Files.deleteIfExists(tmpCopy.toPath()); } catch (IOException ignored) {}
                synchronized (queueLock) {
                    if (!pendingQueue.isEmpty()) {
                        startNextQueuedLocked();
                    } else {
                        taskRunning = false;
                    }
                }
                notifyChanged();
            }
        });
    }

    public void cancelActiveTransfer() {
        String id;
        String ver;
        boolean workerRunning;
        synchronized (queueLock) {
            activeCancel.set(true);
            workerRunning = taskRunning;
            id = transfer.componentId();
            ver = transfer.version();
            if (!workerRunning && !id.isEmpty()) {
                storage.cleanStaging(id);
            }
            transfer = new TransferStatus(id, ver, TransferStage.CANCELLED, 0L, 0L, 0L, "");
        }
        HttpURLConnection conn = activeConnection;
        if (conn != null) {
            try { conn.disconnect(); } catch (Throwable ignored) {}
        }
        notifyChanged();
    }

    public void clearTransferStatus() {
        if (!transfer.active()) {
            transfer = TransferStatus.EMPTY;
            notifyChanged();
        }
    }

    public boolean rollback(String componentId) {
        try {
            if (storage.hasPrevious(componentId)) {
                boolean ok = storage.rollbackToPrevious(componentId) != null;
                notifyChanged();
                return ok;
            }
            if (storage.readInstalled(componentId) != null && isBundledInApk(componentId)) {
                storage.removeOverrideKeepBundled(componentId);
                notifyChanged();
                return true;
            }
        } catch (IOException error) {
            logWarn("Rollback failed for " + componentId, error);
        }
        return false;
    }

    /** Removes all versions of an optional component (refuses protected built-in / base driver components). */
    public boolean remove(String componentId) {
        if (isProtectedBaseComponent(componentId)) {
            return false;
        }
        cancelQueuedDownload(componentId);
        if (transfer.active() && componentId.equals(transfer.componentId())) {
            cancelActiveTransfer();
        }
        storage.remove(componentId);
        notifyChanged();
        return true;
    }

    private void downloadWithResume(
            String componentId,
            String targetVersion,
            String urlStr,
            long expectedBytes,
            long resumeFromBytes,
            File partFile,
            AtomicBoolean cancelled
    ) throws IOException {
        long existing = (resumeFromBytes > 0L && partFile.isFile()) ? Math.min(resumeFromBytes, partFile.length()) : 0L;
        if (expectedBytes > 0L && existing > expectedBytes) {
            Files.deleteIfExists(partFile.toPath());
            existing = 0L;
        }
        if (existing > 0L) {
            logInfo("Requesting Range: bytes=" + existing + "- for " + componentId + " v" + targetVersion);
        }
        HttpURLConnection conn = openWithRedirects(urlStr, existing);
        activeConnection = conn;
        try {
            int code = conn.getResponseCode();
            if (code == 416 && existing > 0L) {
                // Server reports range out of bounds: if we already have all expected bytes, proceed to verify;
                // otherwise wipe stale partial file and retry from 0.
                if (expectedBytes > 0L && existing == expectedBytes) {
                    logInfo("HTTP 416 at exact EOF (" + existing + " B) for " + componentId + "; proceeding to verify");
                    return;
                }
                conn.disconnect();
                activeConnection = null;
                Files.deleteIfExists(partFile.toPath());
                downloadWithResume(componentId, targetVersion, urlStr, expectedBytes, 0L, partFile, cancelled);
                return;
            }
            boolean resuming = (code == HttpURLConnection.HTTP_PARTIAL && existing > 0L);
            if (code != HttpURLConnection.HTTP_OK && !resuming) {
                throw new IOException("HTTP " + code + " downloading " + componentId);
            }
            if (resuming) {
                logInfo("HTTP 206 Partial Content accepted for " + componentId
                        + " — continuing from byte " + existing + " ("
                        + (expectedBytes > 0L ? ((existing * 100L) / expectedBytes) : 0L) + "%)");
            } else if (existing > 0L) {
                logInfo("Server returned HTTP 200 instead of 206 for " + componentId + "; restarting from byte 0");
            }

            long contentLen = conn.getContentLengthLong();
            long totalBytes = resuming
                    ? (contentLen > 0L ? existing + contentLen : expectedBytes)
                    : (contentLen > 0L ? contentLen : expectedBytes);
            long offset = resuming ? existing : 0L;

            if (totalBytes > 0L && totalBytes != expectedBytes) {
                storage.writePartialDownloadMeta(componentId, targetVersion,
                        storage.readPartialDownload(componentId) != null
                                ? storage.readPartialDownload(componentId).expectedSha256() : "",
                        totalBytes);
            }

            transfer = new TransferStatus(componentId, targetVersion, TransferStage.DOWNLOADING,
                    offset, Math.max(totalBytes, offset), 0L, "");
            notifyChanged();

            try (InputStream in = conn.getInputStream();
                 RandomAccessFile raf = new RandomAccessFile(partFile, "rw")) {
                if (resuming) {
                    raf.seek(offset);
                } else {
                    raf.setLength(0L);
                }
                byte[] buf = new byte[1 << 16]; // 64 KiB
                long written = offset;
                long lastUiNs = System.nanoTime();
                long lastBytes = written;
                long rollingSpeed = 0L;
                for (int n; (n = in.read(buf)) != -1;) {
                    if (cancelled.get()) throw new ComponentStorage.CancelledException();
                    raf.write(buf, 0, n);
                    written += n;
                    long now = System.nanoTime();
                    if (now - lastUiNs >= 200_000_000L) {
                        double sec = (now - lastUiNs) / 1e9;
                        long instant = sec > 0 ? (long) ((written - lastBytes) / sec) : 0L;
                        rollingSpeed = rollingSpeed == 0 ? instant : (rollingSpeed * 3 + instant) / 4;
                        transfer = new TransferStatus(componentId, targetVersion, TransferStage.DOWNLOADING,
                                written, Math.max(totalBytes, written), rollingSpeed, "");
                        notifyChanged();
                        lastUiNs = now;
                        lastBytes = written;
                    }
                }
                raf.getFD().sync();
                if (totalBytes > 0L && written < totalBytes) {
                    throw new IOException("Connection closed early at " + written + " / " + totalBytes + " bytes");
                }
                transfer = new TransferStatus(componentId, targetVersion, TransferStage.DOWNLOADING,
                        written, Math.max(totalBytes, written), rollingSpeed, "");
                notifyChanged();
            }
        } finally {
            conn.disconnect();
            activeConnection = null;
        }
    }

    /**
     * Resolves an HTTP redirect Location and blocks any protocol downgrade (https -> http)
     * or non-HTTP(S) scheme.
     */
    static URL resolveRedirectUrl(URL currentUrl, String location) throws IOException {
        if (location == null || location.isBlank()) {
            throw new IOException("Redirect without Location header");
        }
        URL next = new URL(currentUrl, location.trim());
        String nextProto = next.getProtocol();
        if (!"https".equalsIgnoreCase(nextProto) && !"http".equalsIgnoreCase(nextProto)) {
            throw new IOException("Blocked unsupported redirect scheme: " + nextProto);
        }
        if ("https".equalsIgnoreCase(currentUrl.getProtocol()) && !"https".equalsIgnoreCase(nextProto)) {
            throw new IOException("Blocked insecure redirect downgrade from https to " + nextProto);
        }
        return next;
    }

    private static HttpURLConnection openWithRedirects(String urlStr, long rangeStart) throws IOException {
        URL currentUrl = new URL(urlStr);
        String initialProto = currentUrl.getProtocol();
        if (!"https".equalsIgnoreCase(initialProto) && !"http".equalsIgnoreCase(initialProto)) {
            throw new IOException("Unsupported download URL scheme: " + initialProto);
        }
        for (int hops = 0; hops < MAX_REDIRECTS; hops++) {
            HttpURLConnection conn = (HttpURLConnection) currentUrl.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", "OpenAVF/1.3");
            if (rangeStart > 0L) {
                conn.setRequestProperty("Range", "bytes=" + rangeStart + "-");
            }
            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_PERM || code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_SEE_OTHER || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                currentUrl = resolveRedirectUrl(currentUrl, loc);
                continue;
            }
            return conn;
        }
        throw new IOException("Too many redirects for " + urlStr);
    }

    private static String fetchString(String urlStr) throws IOException {
        HttpURLConnection conn = openWithRedirects(urlStr, 0L);
        try {
            int code = conn.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                throw new IOException("HTTP " + code + " fetching manifest");
            }
            try (InputStream in = conn.getInputStream()) {
                byte[] bytes = in.readNBytes(262_144);
                return new String(bytes, StandardCharsets.UTF_8);
            }
        } finally {
            conn.disconnect();
        }
    }

    private void loadCachedManifest() {
        File f = new File(storage.rootDir(), CACHED_MANIFEST);
        if (!f.isFile()) return;
        try {
            remoteManifest = ComponentCatalog.parseManifest(
                    new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            lastCheckedMs = f.lastModified();
        } catch (Exception ignored) {}
    }

    private void saveCachedManifest(String rawJson) {
        try {
            storage.rootDir().mkdirs();
            Files.write(new File(storage.rootDir(), CACHED_MANIFEST).toPath(),
                    rawJson.getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {}
    }

    private void logInfo(String msg) {
        if (appContext != null) Log.i(TAG, msg);
    }

    private void logWarn(String msg, Throwable err) {
        if (appContext != null) {
            if (err != null) Log.w(TAG, msg, err);
            else Log.w(TAG, msg);
        }
    }
}
