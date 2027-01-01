package com.example.winavf

import com.example.winavf.ui.ProductAppearance
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.example.winavf.components.ComponentCatalog
import com.example.winavf.components.ComponentManager
import com.example.winavf.compose.AppUiState
import com.example.winavf.compose.AppView
import com.example.winavf.compose.ComponentDownloadState
import com.example.winavf.compose.ComponentUiItem
import com.example.winavf.compose.ComponentVersionUiItem
import com.example.winavf.compose.DiagItem
import com.example.winavf.compose.DiagSub
import com.example.winavf.compose.DiagTechDetail
import com.example.winavf.compose.DialogState
import com.example.winavf.compose.OpenAvfActions
import com.example.winavf.compose.OpenAvfApp
import com.example.winavf.compose.OpenAvfStrings
import com.example.winavf.compose.OsKind
import com.example.winavf.compose.ReadinessItem
import com.example.winavf.compose.StringsData
import com.example.winavf.compose.UiTheme
import com.example.winavf.compose.WorkspaceItem
import com.example.winavf.diagnostics.CompatibilityChecks
import com.example.winavf.navigation.ProductScreen
import com.example.winavf.ui.ProductDialog
import com.example.winavf.ui.UiLanguage
import com.example.winavf.workspace.DisplaySettings
import java.io.File
import java.text.DateFormat
import java.util.Date

/**
 * Bridge between the resident Java engine (MainActivity) and the Compose UI.
 *
 * MainActivity keeps owning controllers, VM lifecycle, display and input; this
 * host publishes a snapshot of that state to Compose and forwards user intents
 * back to the existing Java entry points. Lives in `com.example.winavf` so it
 * can read the package-private engine types without widening their API.
 */
class OpenAvfHost(private val activity: MainActivity) : OpenAvfActions {
    var state by mutableStateOf(AppUiState())
        private set

    private var composeView: ComposeView? = null
    private var overrideView: AppView? = null
    private var lastScreen: String? = null
    private var mappedView: AppView = AppView.HOME
    private var messageSeq = 0
    private var message: String? = null
    private var recentLabel: String? = null
    private var dialog: DialogState? = null
    private var onDialogConfirm: (() -> Unit)? = null
    private var onDialogChoice: ((Int) -> Unit)? = null
    private var onDialogSave: ((String) -> Unit)? = null
    private var createName: String = ""
    private var createOs: OsKind? = null
    private var liveRam: Int? = null
    private var liveOneCpu: Boolean? = null
    private var liveGfx: Int? = null
    private var onboardingActive: Boolean = false
    private var onboardingStep: Int = 0
    private var onboardingChecked: Boolean = false
    private var pendingComponentId: String = ""
    private var pendingComponentLabel: String = ""
    private var pendingComponentAction: (() -> Unit)? = null
    private var componentReturnView: AppView? = null
    private var componentsInitialRefreshDone: Boolean = false
    private val componentListener = Runnable { refresh() }
    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 450)
        }
    }

    // Ubuntu only ships two real renderers: CPU software rendering
    // (llvmpipe, with softpipe as its fallback) and MaliBridge (Mavk/AHB).
    // Index: 0 = llvmpipe, 1 = softpipe, 2 = MaliBridge.
    private val gfxNames = listOf("llvmpipe", "softpipe", "MaliBridge")

    private val prefs get() = activity.getPreferences(0)
    private val langIndex get() = UiLanguage.selected()
    private val langCode get() = StringsData.codeFor(langIndex)
    private val strings get() = OpenAvfStrings(langCode)

    private val ownDialogs: Boolean get() = composeView != null

    companion object {
        @Volatile
        private var instance: OpenAvfHost? = null

        /** The active host, if the Compose UI is attached to this process. */
        @JvmStatic
        fun active(): OpenAvfHost? = instance
    }

    fun attach(parent: ViewGroup) {
        val view = ComposeView(activity)
        view.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        view.setContent { OpenAvfApp(state, this) }
        parent.addView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        composeView = view
        instance = this
        ShizukuAvfGranter.registerBinderListeners { refresh() }
        val cm = ComponentManager.get(activity)
        cm.addListener(componentListener)
        // Silent background update monitoring on startup (throttled to avoid spamming GitHub).
        if (!componentsInitialRefreshDone) {
            componentsInitialRefreshDone = true
            cm.checkForUpdatesAsync(null)
        }
        refresh()
        handler.postDelayed(ticker, 450)
    }

    fun detach() {
        handler.removeCallbacks(ticker)
        ShizukuAvfGranter.unregisterBinderListeners()
        ComponentManager.get(activity).removeListener(componentListener)
        if (instance === this) instance = null
        composeView = null
    }

    /** MainActivity calls this after any Java-side state change. */
    fun onJavaStateChanged() = refresh()

    fun handleBack(): Boolean {
        if (dialog != null) { dismissDialog(); return true }
        if (state.drawerOpen) { setDrawerOpen(false); return true }
        if (onboardingActive) {
            if (onboardingStep > 0) { onboardingBack(); return true }
            return false
        }
        if (overrideView != null && state.view == overrideView) { overrideView = null; refresh(); return true }
        if (state.view != AppView.HOME && state.view != AppView.SESSION && state.view != AppView.INSTALLER) {
            back()
            return true
        }
        return false
    }

    fun drawerVisible() = state.drawerOpen
    fun bringToFront() {
        if (android.os.Looper.myLooper() != handler.looper) {
            handler.post { composeView?.bringToFront() }
            return
        }
        composeView?.bringToFront()
    }
    fun toggleDrawer() { setDrawerOpen(!state.drawerOpen) }
    fun openDrawer() { setDrawerOpen(true) }

    fun notifyUser(text: String) = showMessage(text)

    private var finishAt = 0L
    override fun refresh() {
        if (android.os.Looper.myLooper() != handler.looper) {
            handler.post { refresh() }
            return
        }
        val fresh = buildState()
        // Finish the last segment only when the backend has presented a frame.
        if (state.booting && fresh.view == AppView.SESSION) {
            val now = android.os.SystemClock.uptimeMillis()
            if (finishAt == 0L) {
                finishAt = now + 850
                handler.postDelayed({ if (instance === this) refresh() }, 850)
            }
            if (now < finishAt) {
                if (state.bootProgress != 100) state = state.copy(bootProgress = 100)
                return
            }
        }
        finishAt = 0L
        if (fresh != state) state = fresh
    }

    // ------------------------------------------------------------ legacy dialog bridge

    /**
     * Called by ProductDialog before it would show a Java dialog. Returns true
     * when Compose took ownership of the dialog.
     */
    fun dialogConfirm(title: String, body: String, confirmLabel: String?, destructive: Boolean, onConfirm: Runnable?): Boolean {
        if (!ownDialogs) return false
        dialog = DialogState.Message(
            title = title, body = body,
            confirmLabel = confirmLabel ?: if (destructive) strings["btn_delete"] else strings["btn_ok"],
            cancelLabel = if (onConfirm != null) strings["btn_cancel"] else null,
            destructive = destructive,
        )
        onDialogConfirm = onConfirm?.let { r -> { r.run() } }
        refresh()
        return true
    }

    /** Localized label for a legacy ProductDialog.QuickAction menu row. */
    fun quickActionLabel(action: ProductDialog.QuickAction): String = when (action) {
        ProductDialog.QuickAction.RENAME -> strings["qa_rename"]
        ProductDialog.QuickAction.SETTINGS -> strings["qa_settings"]
        ProductDialog.QuickAction.DIAGNOSTICS -> strings["qa_diagnostics"]
        ProductDialog.QuickAction.REINSTALL -> strings["qa_reinstall"]
        ProductDialog.QuickAction.DELETE -> strings["qa_delete"]
        ProductDialog.QuickAction.START -> strings["qa_start"]
        ProductDialog.QuickAction.START_MAVK -> strings["qa_start_mavk"]
        ProductDialog.QuickAction.PICK_ISO -> strings["qa_pick_iso"]
        ProductDialog.QuickAction.DOWNLOAD_ISO -> strings["qa_download_iso"]
        ProductDialog.QuickAction.RESOURCES -> strings["qa_resources"]
        ProductDialog.QuickAction.MEMORY -> strings["qa_memory"]
        ProductDialog.QuickAction.CPU -> strings["qa_cpu"]
    }

    fun dialogNotice(title: String, body: String): Boolean {
        if (!ownDialogs) return false
        dialog = DialogState.Message(title = title, body = body)
        onDialogConfirm = null
        refresh()
        return true
    }

    fun dialogPermissions(title: String, body: String, commands: String): Boolean {
        if (!ownDialogs) return false
        val shizuku = ShizukuAvfGranter.status(activity)
        val statusNote = when (shizuku) {
            ShizukuAvfGranter.Status.READY -> strings["shizuku_status_ready"]
            ShizukuAvfGranter.Status.NEEDS_AUTH -> strings["shizuku_status_auth"]
            ShizukuAvfGranter.Status.NOT_RUNNING -> strings["shizuku_status_stopped"]
            else -> strings["shizuku_status_missing"]
        }
        val canGrant = shizuku == ShizukuAvfGranter.Status.READY || shizuku == ShizukuAvfGranter.Status.NEEDS_AUTH
        dialog = DialogState.Message(
            title = strings["dlg_permissions_title"],
            body = strings["dlg_permissions_body"] + "\n\n" + statusNote,
            monoBlock = commands,
            shizukuActionLabel = strings["shizuku_grant_btn"],
            shizukuActionEnabled = canGrant,
        )
        onDialogConfirm = null
        refresh()
        return true
    }

    fun dialogChoice(title: String, body: String, options: Array<String>, selected: Int, primary: Int, icons: List<String>?, onPick: java.util.function.IntConsumer): Boolean {
        if (!ownDialogs) return false
        dialog = DialogState.Choice(
            title = title, body = body, options = options.toList(),
            selected = selected, primary = primary, icons = icons,
        )
        onDialogChoice = { index -> onPick.accept(index) }
        refresh()
        return true
    }

    fun dialogInput(title: String, initial: String, maxLength: Int, onSave: java.util.function.Consumer<String>): Boolean {
        if (!ownDialogs) return false
        dialog = DialogState.Input(
            title = title.ifEmpty { strings["dlg_rename_title"] },
            initial = initial, maxLength = maxLength,
        )
        onDialogSave = { value -> onSave.accept(value) }
        refresh()
        return true
    }

    // ------------------------------------------------------------ snapshot

    private fun mapScreen(name: String): AppView = when (name) {
        "MODE_SELECTION", "SYSTEMS", "LINUX_HOME", "WINDOWS_HOME" -> AppView.HOME
        "VM_SETTINGS", "INPUT_SETTINGS" -> AppView.WS_SETTINGS
        "APP_SETTINGS" -> AppView.APP_SETTINGS
        "DIAGNOSTICS", "DIAGNOSTIC_LOG", "DIAGNOSTIC_RUNS", "COMPATIBILITY", "ONBOARDING", "VM_PERMISSION" -> AppView.DIAGNOSTICS
        "LINUX_SETUP" -> AppView.LIVE
        "CREATE_OS", "CREATE_IMAGE", "CREATE_STORAGE", "CREATE_REVIEW" -> AppView.CREATE
        "INSTALL_STATUS", "INSTALL_RECOVERY" -> AppView.INSTALLER
        else -> AppView.HOME
    }

    // Only the QA Windows runtime provides configurable guest memory.
    private val windowsResources by lazy {
        runCatching { Class.forName("com.example.winavf.WindowsWorkspaceInterfaces") }.getOrNull()
    }
    private val windowsRamOptions by lazy {
        runCatching {
            (windowsResources?.getDeclaredField("RAM_OPTIONS")?.get(null) as? IntArray)?.toList()
        }.getOrNull().orEmpty()
    }

    private fun buildState(): AppUiState {
        val p = prefs
        val s = strings
        val screen = activity.composeProductScreen()
        val mapped = mapScreen(screen)
        if (screen != lastScreen) {
            lastScreen = screen
            mappedView = mapped
            overrideView = null
        }
        val running = activity.composeRunning()
        val frameVisible = activity.composeFrameVisible()
        val productVisible = activity.composeProductVisible()
        val transitionVisible = activity.composeTransitionVisible()
        val mode = activity.composeTransitionMode()
        val events = activity.composeTransitionEvents()
        val operation = activity.composeTransitionOperation()
        val errorMode = mode == "ERROR"
        val booting = transitionVisible && !errorMode && (mode == "BOOT" || mode == "REBOOT" || mode == "DISPLAY_RECONNECT")
        val shuttingDown = transitionVisible && !errorMode && operation == "SHUTDOWN" && mode != "BOOT" && mode != "REBOOT"
        val desktop = frameVisible && !productVisible && !transitionVisible
        val hasPerms = activity.composeHasAvfPermissions()
        val isDebugRemote = (activity.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
            && activity.packageName.endsWith(".remote")
        if (!onboardingChecked) {
            onboardingChecked = true
            val legacyAwaiting = prefs.getBoolean("openavf_onboarding_awaiting_perms", false)
            val savedStage = prefs.getInt("openavf_onboarding_stage", if (legacyAwaiting) 1 else -1)
            val forceTestOnboarding = isDebugRemote && activity.intent?.getBooleanExtra("test_onboarding", false) == true
            if (forceTestOnboarding) {
                activity.intent?.removeExtra("test_onboarding")
            }
            when {
                savedStage >= 0 -> {
                    // Process was killed/restarted during onboarding (e.g. Android GID-change restart
                    // after MANAGE_VIRTUAL_MACHINE grant, or background kill while installing Shizuku).
                    onboardingActive = true
                    onboardingStep = when {
                        savedStage >= 1 && hasPerms -> 2
                        savedStage == 2 && !hasPerms -> 1
                        else -> savedStage.coerceIn(0, 2)
                    }
                    setPersistedOnboardingStage(onboardingStep)
                }
                forceTestOnboarding -> {
                    onboardingActive = true
                    onboardingStep = 0
                    setPersistedOnboardingStage(0)
                }
                !prefs.getBoolean("openavf_onboarding_done", false) -> {
                    if (!hasPerms) {
                        onboardingActive = true
                        onboardingStep = 0
                        setPersistedOnboardingStage(0)
                    } else {
                        prefs.edit().putBoolean("openavf_onboarding_done", true).apply()
                    }
                }
            }
        }
        if (onboardingActive && onboardingStep == 1 && hasPerms) {
            onboardingStep = 2
            // Keep persisted stage = 2 until Step 2 is explicitly finished so a delayed
            // Android GID-change process restart still resumes on Step 2.
            setPersistedOnboardingStage(2)
        }
        val previewDrawer = isDebugRemote
            && activity.intent?.getBooleanExtra("preview_session_drawer", false) == true
        val view = when {
            previewDrawer -> AppView.SESSION
            desktop -> AppView.SESSION
            errorMode || booting || shuttingDown -> AppView.HOME
            onboardingActive -> AppView.ONBOARDING
            else -> overrideView ?: mappedView
        }

        val lang = langCode
        val gb = s["gb"]
        val ram = p.getInt("linux_ram_gib", 4).coerceIn(2, 6)
        val oneCpu = p.getBoolean("linux_one_cpu", false)

        // Real workspaces straight from app storage.
        val hasUbuntu = activity.composeHasUbuntuDisk()
        val hasWindows = activity.composeHasWindowsDisk()
        val workspaces = ArrayList<WorkspaceItem>(2)
        if (hasWindows) {
            val title = p.getString("windows_workspace_title", "Windows") ?: "Windows"
            val ready = activity.composeWindowsDiskReady()
            workspaces.add(WorkspaceItem(OsKind.WINDOWS, title, true, "ARM64 · " + (if (ready) "MaliBridge" else s["ws_not_installed"])))
        }
        if (hasUbuntu) {
            val title = p.getString("ubuntu_workspace_title", "Ubuntu") ?: "Ubuntu"
            workspaces.add(WorkspaceItem(OsKind.UBUNTU, title, true, "24.04 LTS · $ram $gb"))
        }
        val javaSelected = if (activity.composeWindowsSelected()) OsKind.WINDOWS else OsKind.UBUNTU
        val selectedOs: OsKind? = when {
            booting || desktop || shuttingDown || running -> javaSelected
            workspaces.any { it.os == javaSelected } -> javaSelected
            workspaces.isNotEmpty() -> workspaces.first().os
            else -> null
        }

        val ds = DisplaySettings(p)
        val selectedMode = ds.selected { MavkRuntimeAssets.isBundled(activity) }
        val resolution = ds.resolution(selectedMode).replace("x", "×")
        val resolutions = listOf("1280×800", "1920×1080", "1920×1200")
        val gfxIndex = currentGfxIndex(p)
        val gfxLabels = gfxNames

        val diag = buildDiagItems(s)
        val runningCheck = activity.composeCompatibilityRunning()
        val diagStatus = when {
            runningCheck -> "scan"
            diag.observed == 0 -> "wait"
            diag.passed == diag.total -> "pass"
            diag.passed == 0 -> "fail"
            else -> "partial"
        }

        val hasUbuntuIso = activity.composeHasUbuntuIso()
        val hasWindowsIso = activity.composeWindowsIsoSelected()
        val buildOs = createOs ?: if (p.getString("create_workspace_os", "windows") == "ubuntu") OsKind.UBUNTU else OsKind.WINDOWS
        val createIsoPresent = if (buildOs == OsKind.WINDOWS) hasWindowsIso else hasUbuntuIso
        val createIso = if (buildOs == OsKind.WINDOWS) {
            if (hasWindowsIso) "Windows ISO" else ""
        } else if (hasUbuntuIso) UbuntuIsoImport.NAME else ""

        val cm = ComponentManager.get(activity)
        val previewUpdate = isDebugRemote
            && activity.intent?.getBooleanExtra("preview_component_update", false) == true
        val compEntries = cm.entries()
        val compUiItems = compEntries.map { entry ->
            val sp = entry.spec()
            var statusStr = when (entry.state()) {
                ComponentManager.InstallState.BUNDLED -> "bundled"
                ComponentManager.InstallState.INSTALLED -> "installed"
                ComponentManager.InstallState.UPDATE_AVAILABLE -> "update_available"
                ComponentManager.InstallState.QUEUED -> "queued"
                ComponentManager.InstallState.DOWNLOADING -> "downloading"
                ComponentManager.InstallState.NOT_INSTALLED -> "not_installed"
            }
            var remoteVer = sp.version()
            val mappedVersions = entry.versions().map { v ->
                ComponentVersionUiItem(
                    version = v.version(),
                    active = v.active(),
                    installed = v.installed(),
                    bundled = v.bundled(),
                    remoteAvailable = v.remoteAvailable(),
                    canDelete = v.canDelete(),
                    archiveBytes = v.archiveBytes(),
                    diskBytes = v.diskBytes(),
                )
            }.toMutableList()
            if (previewUpdate && sp.id() == ComponentCatalog.ID_WINDOWS_RUNTIME && statusStr == "bundled") {
                statusStr = "update_available"
                remoteVer = "1.3.1"
                if (mappedVersions.none { it.version == "1.3.1" }) {
                    mappedVersions.add(
                        0,
                        ComponentVersionUiItem(
                            version = "1.3.1",
                            active = false,
                            installed = false,
                            bundled = false,
                            remoteAvailable = true,
                            canDelete = false,
                            archiveBytes = sp.archiveBytes().takeIf { it > 0L } ?: 2_450_000L,
                            diskBytes = 0L,
                        ),
                    )
                }
            }
            val inUse = when (sp.id()) {
                ComponentCatalog.ID_UBUNTU_RUNTIME -> hasUbuntu
                ComponentCatalog.ID_WINDOWS_RUNTIME, ComponentCatalog.ID_WINDOWS_DRIVERS -> hasWindows
                else -> false
            }
            ComponentUiItem(
                id = sp.id(),
                name = sp.localizedName(lang),
                description = sp.localizedDescription(lang),
                icon = sp.icon(),
                status = statusStr,
                installedVersion = entry.installedVersion(),
                remoteVersion = remoteVer,
                previousVersion = entry.previousVersion(),
                archiveBytes = sp.archiveBytes(),
                unpackedBytes = sp.unpackedBytes(),
                installedBytes = entry.installedBytes(),
                partialBytes = entry.partialBytes(),
                partialTotalBytes = entry.partialTotalBytes(),
                partialPercent = entry.partialPercent(),
                partialVersion = entry.partialVersion(),
                canRollback = entry.canRollback(),
                canRemove = entry.canRemove(),
                bundledInApk = entry.bundledInApk(),
                inUseByWorkspace = inUse,
                versions = mappedVersions,
            )
        }
        val updateCount = compUiItems.count { it.status == "update_available" }
        val activeTransfer = cm.transfer()
        val dlId = if (activeTransfer.componentId().isNotEmpty() && activeTransfer.stage() != ComponentManager.TransferStage.IDLE) {
            activeTransfer.componentId()
        } else {
            pendingComponentId
        }
        val dlEntry = compEntries.firstOrNull { it.spec().id() == dlId }
        val dlStage = when {
            activeTransfer.componentId() == dlId && activeTransfer.stage() != ComponentManager.TransferStage.IDLE ->
                when (activeTransfer.stage()) {
                    ComponentManager.TransferStage.CHECKING_SPACE -> "checking_space"
                    ComponentManager.TransferStage.DOWNLOADING -> "downloading"
                    ComponentManager.TransferStage.VERIFYING_SHA256 -> "verifying"
                    ComponentManager.TransferStage.EXTRACTING -> "extracting"
                    ComponentManager.TransferStage.DONE -> "done"
                    ComponentManager.TransferStage.ERROR -> "error"
                    ComponentManager.TransferStage.CANCELLED -> if (pendingComponentId == dlId) "prompt" else "cancelled"
                    else -> "idle"
                }
            pendingComponentId.isNotEmpty() -> "prompt"
            else -> "idle"
        }
        val compDownloadState = ComponentDownloadState(
            componentId = dlId,
            componentName = dlEntry?.spec()?.localizedName(lang) ?: dlId,
            componentDescription = dlEntry?.spec()?.localizedDescription(lang).orEmpty(),
            componentIcon = dlEntry?.spec()?.icon() ?: ComponentCatalog.defaultIconFor(dlId),
            version = activeTransfer.version().ifEmpty { dlEntry?.spec()?.version().orEmpty() },
            archiveBytes = dlEntry?.spec()?.archiveBytes() ?: 0L,
            unpackedBytes = dlEntry?.spec()?.unpackedBytes() ?: 0L,
            availableSpaceBytes = cm.storage().availableSpaceBytes(),
            stage = dlStage,
            downloadedBytes = activeTransfer.downloadedBytes(),
            totalBytes = if (activeTransfer.totalBytes() > 0L) activeTransfer.totalBytes() else (dlEntry?.spec()?.archiveBytes() ?: 0L),
            percent = activeTransfer.percent(),
            speedBytesPerSec = activeTransfer.speedBytesPerSec(),
            errorMessage = activeTransfer.errorMessage(),
            hasPendingAction = pendingComponentAction != null,
            pendingActionLabel = pendingComponentLabel,
        )

        val storageLabel = buildStorageLabel()

        if (!booting) {
            winBootStartMs = 0L
            winKernelSeenMs = 0L
        }
        return AppUiState(
            view = view,
            workspaces = workspaces,
            selectedOs = selectedOs,
            running = running,
            booting = booting,
            shuttingDown = shuttingDown,
            desktopVisible = desktop,
            bootProgress = if (booting) bootProgress(events, mode, selectedOs == OsKind.WINDOWS) else if (shuttingDown) 100 else 100,
            transitionMode = if (transitionVisible && errorMode) "ERROR" else mode,
            transitionWaiting = transitionVisible && activity.composeTransitionWaiting(),
            canForceStop = activity.composeCanForceStop(),
            transitionError = if (errorMode) activity.composeTransitionDetail() else "",
            transitionStorageError = errorMode && activity.composeTransitionStorageError(),
            hasUbuntuIso = hasUbuntuIso,
            hasWindowsIso = hasWindowsIso,
            wsTab = wsTabIndex(activity.composeWorkspaceTab()),
            language = lang,
            theme = UiTheme.entries.firstOrNull { it.key == p.getString("openavf_theme", "oled") } ?: UiTheme.OLED,
            iconStyle = when (ProductAppearance.launcherIcon(activity)) {
                ProductAppearance.Color.GREY -> "light"
                ProductAppearance.Color.PURPLE -> "matrix"
                else -> "dark"
            },
            verifyIso = !p.getBoolean("skip_disk_validation", false),
            telemetry = p.getBoolean("compatibility_share_results", false),
            ramGiB = ram,
            oneCpu = oneCpu,
            graphicsIndex = gfxIndex,
            graphicsLabels = gfxLabels,
            resolution = resolution,
            resolutions = resolutions,
            clipboard = if (selectedOs == OsKind.WINDOWS) winToggleChecked("clipboard", p.getBoolean("linux_text_clipboard_enabled", false)) else p.getBoolean("linux_text_clipboard_enabled", false),
            sound = if (selectedOs == OsKind.WINDOWS) winToggleChecked("sound", p.getBoolean("linux_audio_output_enabled", true)) else p.getBoolean("linux_audio_output_enabled", true),
            network = if (selectedOs == OsKind.WINDOWS) winToggleChecked("network", p.getBoolean("linux_internet_enabled", true)) else p.getBoolean("linux_internet_enabled", true),
            sharedFolder = if (selectedOs == OsKind.WINDOWS) winToggleChecked("sharedFolder", p.getBoolean("openavf_shared_folder", true)) else p.getBoolean("openavf_shared_folder", true),
            showFps = p.getBoolean("openavf_show_fps", true),
            mouseCaptured = desktop && activity.composeMouseCaptured(),
            androidCursor = if (selectedOs == OsKind.WINDOWS) winToggleChecked("androidCursor", true) else true,
            vmCursor = if (selectedOs == OsKind.WINDOWS) winToggleChecked("vmCursor", p.getBoolean("openavf_vm_cursor", true)) else p.getBoolean("openavf_vm_cursor", true),
            captureHotkeys = activity.composeHotkeys(),
            drawerOpen = (desktop && state.drawerOpen) || previewDrawer,
            fpsLabel = activity.composeFps(desktop && p.getBoolean("openavf_show_fps", true))
                .takeIf { it >= 0 }?.let { "$it FPS" }.orEmpty(),
            liveIso = if (hasUbuntuIso) UbuntuIsoImport.NAME else "",
            liveIsoPresent = hasUbuntuIso,
            liveRamMiB = liveRam ?: p.getInt("ubuntu_live_ram_mib", p.getInt("ubuntu_live_ram_gib", 4) * 1024),
            liveOneCpu = liveOneCpu ?: p.getBoolean("ubuntu_live_one_cpu", false),
            liveGfx = liveGfx ?: gfxIndex,
            liveNetwork = p.getBoolean("linux_internet_enabled", true),
            liveSound = p.getBoolean("linux_audio_output_enabled", true),
            diagRunning = runningCheck,
            diagPassed = diag.passed,
            diagObserved = diag.observed,
            diagTotal = diag.total,
            diagStatus = diagStatus,
            diagSummary = buildReadinessItems(s),
            diagTechDetails = buildTechDetails(s),
            diagItems = diag.items,
            permissionsGranted = hasPerms,
            shizukuStatus = ShizukuAvfGranter.status(activity).name,
            onboardingStep = onboardingStep,
            adbGrantCommands = ShizukuAvfGranter.adbGrantCommands(activity.packageName),
            createOs = buildOs,
            createName = createName,
            createRamGiB = ram,
            createIso = createIso,
            createIsoPresent = createIsoPresent,
            ubuntuIsoLoading = activity.composeUbuntuIsoLoading()
                || (isDebugRemote && activity.intent?.getBooleanExtra("preview_iso_loading", false) == true),
            ubuntuIsoProgress = if (activity.composeUbuntuIsoLoading()) {
                activity.composeUbuntuIsoProgress()
            } else if (isDebugRemote && activity.intent?.getBooleanExtra("preview_iso_loading", false) == true) {
                activity.intent?.getFloatExtra("preview_iso_progress", 0.62f) ?: 0.62f
            } else {
                -1f
            },
            windowsIsoLoading = activity.composeWindowsIsoLoading()
                || (isDebugRemote && activity.intent?.getBooleanExtra("preview_iso_loading", false) == true),
            installActive = running && screen == "INSTALL_STATUS",
            installProgress = if (screen == "INSTALL_STATUS") bootProgress(events, if (booting) mode else "BOOT", false) else 100,
            message = message,
            dialog = dialog,
            recentLabel = buildRecentLabel(),
            versionLabel = activity.composeVersionLabel(),
            buildCode = CompatibilityUpload.appVersionCode(activity.applicationContext),
            deviceModel = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}".trim(),
            storageLabel = storageLabel,
            diskCapacity = if (view == AppView.WS_SETTINGS) {
                val disk = if (selectedOs == OsKind.WINDOWS) activity.composeWindowsDiskFile() else activity.composeUbuntuDiskFile()
                disk?.takeIf { it.isFile }?.let { String.format("%.1f %s", it.length().toDouble() / (1L shl 30), gb) }.orEmpty()
            } else "",
            availableSpace = if (view == AppView.WS_SETTINGS)
                String.format("%.1f %s", activity.filesDir.usableSpace.toDouble() / (1L shl 30), gb) else "",
            windowsRamOptions = windowsRamOptions,
            windowsMemory = if (view == AppView.WS_SETTINGS && selectedOs == OsKind.WINDOWS)
                runCatching { windowsResources?.getMethod("windowsRamGib", android.content.Context::class.java)
                    ?.invoke(null, activity) as? Int }.getOrNull() ?: 0 else 0,
            windowsRefreshHz = if (p.getInt("windows_refresh_hz", 120) >= 90) 120 else 60,
            platform = "Android " + android.os.Build.VERSION.RELEASE + " · AVF",
            componentsChecked = cm.lastCheckedMs() > 0L,
            components = compUiItems,
            componentsUsedBytes = cm.storage().totalUsedBytes(),
            componentsFreeBytes = cm.storage().availableSpaceBytes(),
            componentsChecking = cm.isCheckingUpdates(),
            componentsError = cm.lastCheckError(),
            hasComponentUpdates = updateCount > 0,
            componentUpdateCount = updateCount,
            componentDownload = compDownloadState,
        )
    }

    private fun currentGfxIndex(p: android.content.SharedPreferences): Int {
        if (GraphicsProfile.requested(p) == GraphicsProfile.Mode.MAVK) return 2
        return if (p.getString("linux_software_renderer", "llvmpipe") == "softpipe") 1 else 0
    }

    private fun applyGfx(index: Int) {
        val editor = prefs.edit()
        if (index == 2) {
            editor.putString(GraphicsProfile.PREFERENCE, GraphicsProfile.Mode.MAVK.name).apply()
            DisplaySettings(prefs).select(DisplaySettings.Mode.MAVK, true, false)
            return
        }
        editor.putString(GraphicsProfile.PREFERENCE, GraphicsProfile.Mode.BASELINE.name)
        editor.putString("linux_software_renderer", if (index == 1) "softpipe" else "llvmpipe")
        editor.apply()
        val ds = DisplaySettings(prefs)
        if (ds.selected { MavkRuntimeAssets.isBundled(activity) } == DisplaySettings.Mode.MAVK) {
            ds.select(DisplaySettings.Mode.H264, true, false)
        }
    }

    private fun wsTabIndex(tab: String): Int = when (tab) {
        "Display" -> 1
        "Input" -> 2
        "Audio" -> 3
        "Storage" -> 4
        else -> 0
    }

    private var winBootStartMs = 0L
    private var winKernelSeenMs = 0L
    private var winVkbLogSizeAtBoot = 0L
    private var winVkbLogMtimeAtBoot = 0L

    private fun bootProgress(events: Map<String, String>, mode: String, isWindows: Boolean): Int {
        if (mode == "SHUTDOWN") return 100
        var value = 5
        fun hit(name: String, percent: Int) { if (events.containsKey(name)) value = maxOf(value, percent) }
        hit("Start requested", 6)
        hit("Virtual machine created", 19)
        hit("Windows kernel", 36)
        hit("Windows SMP online", 54)
        hit("UEFI started", 34)
        hit("Linux kernel", 39)
        hit("systemd userspace", 66)
        hit("GDM started", 85)
        hit("Ubuntu session starting", 87)
        hit("GDM display sharing", 86)
        hit("Display connected", 93)
        hit("Desktop presented", 100)
        hit("Windows setup frame", 96)
        if (isWindows && mode != "ERROR") {
            val nowWall = System.currentTimeMillis()
            val nowMono = android.os.SystemClock.uptimeMillis()
            if (winBootStartMs == 0L) {
                winBootStartMs = nowWall
                winKernelSeenMs = 0L
                val vkbLog = File(activity.filesDir, "vkb/vkb-server.log")
                winVkbLogSizeAtBoot = if (vkbLog.isFile) vkbLog.length() else 0L
                winVkbLogMtimeAtBoot = if (vkbLog.isFile) vkbLog.lastModified() else 0L
            }
            val serial = File(activity.filesDir, "windows-setup-runtime/serial.bin")
            val serialLen = if (serial.isFile && serial.lastModified() >= winBootStartMs - 2000L) serial.length() else 0L
            if (serialLen > 2048L) value = maxOf(value, 22)
            if (events.containsKey("Windows kernel") || serialLen > 32768L) {
                if (winKernelSeenMs == 0L) winKernelSeenMs = nowMono
                value = maxOf(value, 36)
                // After KD completes (8 CPUs online), Windows initializes drivers (GPU) then services.
                val sinceKernelSec = (nowMono - winKernelSeenMs) / 1000L
                if (sinceKernelSec >= 10L) value = maxOf(value, 55) // Stage 4: GPU
                if (sinceKernelSec >= 35L) value = maxOf(value, 76) // Stage 5: Services
            }
            val vkbLog = File(activity.filesDir, "vkb/vkb-server.log")
            if (vkbLog.isFile && vkbLog.lastModified() > maxOf(winBootStartMs, winVkbLogMtimeAtBoot)) {
                val len = vkbLog.length()
                value = maxOf(value, 76) // GPU/vkbridge active -> Services stage
                if (len != winVkbLogSizeAtBoot && len > 4096L) value = maxOf(value, 84)
            }
        }
        if (events.isEmpty()) value = 6
        return value.coerceIn(0, 100)
    }

    /** Real workspaces + ISO total on disk, shown in the "Images & disks" chip. */
    private fun buildStorageLabel(): String {
        return try {
            var total = 0L
            runCatching { activity.composeUbuntuDiskFile()?.takeIf { it.isFile }?.length() }.getOrNull()?.let { total += it }
            runCatching { activity.composeWindowsDiskFile()?.takeIf { it.isFile }?.length() }.getOrNull()?.let { total += it }
            runCatching {
                val iso = File(activity.getExternalFilesDir(null), UbuntuIsoImport.NAME)
                if (iso.isFile) total += iso.length()
            }
            if (total <= 0) "" else String.format(java.util.Locale.US, "%.1f %s", total / (1024.0 * 1024.0 * 1024.0), strings["gb"])
        } catch (t: Throwable) { "" }
    }

    private fun buildRecentLabel(): String? {
        val p = prefs
        val last = maxOf(
            p.getLong("last_desktop_ubuntu", 0L),
            p.getLong("last_desktop_windows", 0L),
            p.getLong("last_setup_windows", 0L),
        )
        if (last <= 0L) return null
        val now = System.currentTimeMillis()
        val sameDay = android.text.format.DateUtils.isToday(last) ||
            (now - last < 86_400_000L && DateFormat.getDateInstance(DateFormat.SHORT).format(Date(last)) ==
                DateFormat.getDateInstance(DateFormat.SHORT).format(Date(now)))
        return if (sameDay) strings["chip_recent"]
        else DateFormat.getDateInstance(DateFormat.SHORT).format(Date(last))
    }

    private fun buildReadinessItems(s: OpenAvfStrings): List<ReadinessItem> {
        val running = activity.composeCompatibilityRunning()
        val results = activity.composeCompatibilityResults()
        val anyObserved = results.any { it.startsWith("Passed") || it.startsWith("PASS")
            || it.startsWith("Failed") || it.startsWith("FAIL")
            || it.startsWith("TIMEOUT") || it.startsWith("UNSUPPORTED") }
        if (!running && !anyObserved) return emptyList()
        if (running) {
            return listOf(
                ReadinessItem(s["rd_ubuntu"], s["active"] + "…", "scan"),
                ReadinessItem(s["rd_windows"], s["active"] + "…", "scan"),
                ReadinessItem(s["rd_gpu"], s["active"] + "…", "scan"),
                ReadinessItem(s["rd_soft"], s["active"] + "…", "scan"),
            )
        }
        val mem = android.app.ActivityManager.MemoryInfo()
        runCatching { activity.getSystemService(android.app.ActivityManager::class.java)?.getMemoryInfo(mem) }
        val rd = com.example.winavf.diagnostics.ReadinessSummary.fromChecks(
            results, mem.totalMem, Runtime.getRuntime().availableProcessors() > 1,
        )
        // Clean, uniform human-readable statuses without jargon or chip names in the summary row.
        val ubuntu = when (rd.ubuntuVerdict()) {
            "ready_multicore" -> ReadinessItem(s["rd_ubuntu"], s["rd_ready"], "pass")
            "ready_single_cpu" -> ReadinessItem(s["rd_ubuntu"], s["rd_ready_1cpu"], "warn")
            else -> ReadinessItem(s["rd_ubuntu"], s["rd_no"], "fail")
        }
        val windows = when (rd.windowsVerdict()) {
            "ready_smp_acpi", "likely_ready" -> ReadinessItem(s["rd_windows"], s["rd_ready"], "pass")
            "limited_single_cpu" -> ReadinessItem(s["rd_windows"], s["rd_ready_1cpu"], "warn")
            else -> ReadinessItem(s["rd_windows"], s["rd_no"], "fail")
        }
        val gpu = when (rd.gpuAccelVerdict()) {
            "malibridge_ready" -> ReadinessItem(s["rd_gpu"], s["rd_ready"], "pass")
            "experimental_non_mali" -> ReadinessItem(s["rd_gpu"], s["rd_experimental"], "warn")
            "limited", "vulkan_only" -> ReadinessItem(s["rd_gpu"], s["rd_limited"], "warn")
            else -> ReadinessItem(s["rd_gpu"], s["rd_no"], "fail")
        }
        val soft = when (rd.softRenderVerdict()) {
            "llvmpipe_ready" -> ReadinessItem(s["rd_soft"], s["rd_ready"], "pass")
            "softpipe_only" -> ReadinessItem(s["rd_soft"], s["rd_limited"], "warn")
            else -> ReadinessItem(s["rd_soft"], s["rd_no"], "fail")
        }
        return listOf(ubuntu, windows, gpu, soft)
    }

    private fun buildTechDetails(s: OpenAvfStrings): List<DiagTechDetail> {
        val running = activity.composeCompatibilityRunning()
        val results = activity.composeCompatibilityResults()
        if (running) return emptyList()
        val anyObserved = results.any { it.startsWith("Passed") || it.startsWith("PASS")
            || it.startsWith("Failed") || it.startsWith("FAIL")
            || it.startsWith("TIMEOUT") || it.startsWith("UNSUPPORTED") }
        if (!anyObserved) return emptyList()

        val out = ArrayList<DiagTechDetail>()
        val gpu = com.example.winavf.diagnostics.GpuProbeReport.parse(results.getOrNull(24).orEmpty())
        val isRu = langCode == "ru"
        if (gpu.gpuName().isNotEmpty() && gpu.gpuName() != "unknown") {
            out.add(DiagTechDetail(
                label = if (isRu) "Видеочип" else "GPU",
                value = "${gpu.gpuName()} (${gpu.vendorDisplayName()})",
                status = if (gpu.vendor() == "mali") "pass" else "warn",
            ))
        }
        if (gpu.vulkanApi().isNotEmpty() && gpu.vulkanApi() != "0.0.0") {
            out.add(DiagTechDetail(
                label = if (isRu) "Vulkan и драйвер" else "Vulkan & driver",
                value = "Vulkan ${gpu.vulkanApi()} · ${gpu.driverVersion()}",
                status = if (gpu.stage1() == "PASS") "pass" else "fail",
            ))
        }
        if (gpu.verdict() != "not_tested") {
            val s4Label = when (gpu.verdict()) {
                "ready" -> "S4:PASS"
                "experimental" -> "S4:EXP"
                "limited" -> "S4:LIM"
                else -> "S4:FAIL"
            }
            val stagesSummary = "S1:${gpu.stage1()} · S2:${gpu.stage2()} · S3:${gpu.stage3()} · $s4Label" +
                if (gpu.failStage() != "none" && gpu.failStage() != "not_tested") " (${gpu.failStage()})" else ""
            out.add(DiagTechDetail(
                label = if (isRu) "Стадии GPU (1–4)" else "GPU stages (1–4)",
                value = stagesSummary,
                status = when (gpu.verdict()) {
                    "ready" -> "pass"
                    "experimental", "limited" -> "warn"
                    else -> "fail"
                },
            ))
            if (gpu.missingCore() != "none" && gpu.missingCore().isNotEmpty()) {
                out.add(DiagTechDetail(
                    label = if (isRu) "Нет расширений" else "Missing extensions",
                    value = gpu.missingCore(),
                    status = "fail",
                ))
            } else if (gpu.missingOpt() != "none" && gpu.missingOpt().isNotEmpty()) {
                out.add(DiagTechDetail(
                    label = if (isRu) "Опц. расширения" else "Optional ext.",
                    value = gpu.missingOpt(),
                    status = "warn",
                ))
            }
        }

        val winRaw = results.getOrNull(25).orEmpty()
        val smpCpus = com.example.winavf.diagnostics.WindowsProbeEvidence.parseSmpCpus(winRaw)
        val acpi = com.example.winavf.diagnostics.WindowsProbeEvidence.parseAcpiTables(winRaw)
        val acpiOptMissing = Regex("acpi_opt_missing=([^|\\s]+)").find(winRaw)?.groupValues?.getOrNull(1)
        if (smpCpus > 0) {
            out.add(DiagTechDetail(
                label = if (isRu) "Windows SMP" else "Windows SMP",
                value = "$smpCpus vCPU · 4 ${s["gb"]} RAM · vsock",
                status = if (smpCpus >= 2) "pass" else "warn",
            ))
        }
        if (acpi.isNotEmpty() && acpi != "none") {
            val optNote = if (!acpiOptMissing.isNullOrEmpty() && acpiOptMissing != "none") {
                if (isRu) " (нет: $acpiOptMissing)" else " (absent: $acpiOptMissing)"
            } else ""
            out.add(DiagTechDetail(
                label = if (isRu) "Таблицы ACPI" else "ACPI tables",
                value = acpi + optNote,
                status = "pass",
            ))
        }
        val llvmOk = results.getOrNull(29)?.let { it.startsWith("Passed") || it.startsWith("PASS") } == true
        val softOk = results.getOrNull(31)?.let { it.startsWith("Passed") || it.startsWith("PASS") } == true
        if (llvmOk || softOk) {
            val swText = listOfNotNull(
                if (llvmOk) "llvmpipe OK" else null,
                if (softOk) "softpipe OK" else null,
            ).joinToString(" · ")
            out.add(DiagTechDetail(
                label = if (isRu) "Софт-рендер" else "Software render",
                value = swText,
                status = "pass",
            ))
        }
        return out
    }

    private class DiagResult(val items: List<DiagItem>, val passed: Int, val total: Int, val observed: Int)

    private fun buildDiagItems(s: OpenAvfStrings): DiagResult {
        val results = activity.composeCompatibilityResults()
        // Keep only meaningful user-facing checks:
        //  - Removed legacy H.264 codec check (30)
        //  - Renamed Mavk -> MaliBridge (24) alongside llvmpipe (29) and softpipe (31)
        //  - Added Windows AVF readiness (25) under Guest system
        val defs = listOf(
            Triple("diag_perm", "shield", intArrayOf(2, 1)),
            Triple("diag_avf", "cpu", intArrayOf(0, 26, 4, 3)),
            Triple("diag_uefi", "display", intArrayOf(9, 10, 11, 12, 14, 15)),
            Triple("diag_guest", "disk", intArrayOf(5, 16, 6, 13, 7, 8, 17, 25)),
            Triple("diag_gpu", "gpu", intArrayOf(24, 29, 31)),
            Triple("diag_audio", "sound", intArrayOf(27, 28)),
            Triple("diag_lifecycle", "restart", intArrayOf(18, 19)),
        )
        val running = activity.composeCompatibilityRunning()
        var totalPassed = 0
        var totalCount = 0
        var totalObserved = 0
        val out = ArrayList<DiagItem>(defs.size)
        for ((key, icon, indices) in defs) {
            var passed = 0
            var observed = 0
            var failedAny = false
            val subs = ArrayList<DiagSub>(indices.size)
            for (idx in indices) {
                val raw = results.getOrNull(idx) ?: "Not checked"
                val notObserved = raw.startsWith("NOT_TESTED")
                val ok = raw.startsWith("Passed") || raw.startsWith("PASS")
                val fail = raw.startsWith("Failed") || raw.startsWith("FAIL") || raw.startsWith("TIMEOUT") || raw.startsWith("UNSUPPORTED")
                val waiting = raw == "Waiting" || raw.isEmpty() || raw == "Not checked" || notObserved
                if (ok) passed++
                if (!waiting && (ok || fail || raw.startsWith("SKIP") || raw.startsWith("Skipped"))) observed++
                if (fail) failedAny = true
                val value = when {
                    ok -> "OK"
                    running && waiting -> "…"
                    fail -> {
                        val reason = raw.substringAfter("· ", "").trim()
                        if (reason.isNotEmpty()) reason.take(28) else raw.substringBefore(' ').take(16)
                    }
                    notObserved && raw.contains("BLOCKED_BY_EARLIER_STAGE") -> s["rd_blocked"]
                    waiting -> "—"
                    else -> raw.take(28)
                }
                subs.add(DiagSub(s["chk_$idx"], value, ok, fail))
            }
            val count = subs.size
            // Never show a scary "partial / !" warning while diagnostics are still running.
            val status = when {
                passed == count -> "pass"
                running -> "scan"
                observed == 0 -> "wait"
                failedAny && passed == 0 -> "fail"
                else -> "partial"
            }
            totalPassed += passed
            totalCount += count
            totalObserved += observed
            out.add(DiagItem(s[key], passed, count, observed, status, icon, subs))
        }
        return DiagResult(out, totalPassed, totalCount, totalObserved)
    }

    // ------------------------------------------------------------------ actions

    override fun navigate(view: AppView) {
        when (view) {
            AppView.HOME -> { overrideView = null; activity.composeNavigate("MODE_SELECTION") }
            AppView.WS_SETTINGS -> {
                if (state.workspaces.isEmpty()) { navigate(AppView.CREATE); return }
                overrideView = null; activity.composeNavigate("VM_SETTINGS")
            }
            AppView.APP_SETTINGS -> { overrideView = null; activity.composeNavigate("APP_SETTINGS") }
            AppView.ABOUT -> { overrideView = AppView.ABOUT }
            AppView.DIAGNOSTICS -> { overrideView = null; activity.composeNavigate("DIAGNOSTICS") }
            AppView.CREATE -> { overrideView = null; activity.composeNavigate("CREATE_OS") }
            AppView.INSTALLER -> { overrideView = null; activity.composeNavigate("INSTALL_STATUS") }
            AppView.ONBOARDING -> { onboardingActive = true; onboardingStep = 0 }
            AppView.LIVE -> { overrideView = AppView.LIVE }
            AppView.COMPONENTS -> {
                overrideView = AppView.COMPONENTS
                if (ComponentManager.get(activity).lastCheckedMs() == 0L) {
                    ComponentManager.get(activity).checkForUpdatesAsync(null)
                }
            }
            AppView.SESSION -> openSession()
        }
        refresh()
    }

    override fun openWorkspace(os: OsKind) {
        if (state.running || state.booting) return
        if (state.workspaces.none { it.os == os }) return
        activity.composeSelectWorkspace(os == OsKind.WINDOWS)
        overrideView = null
        if (mappedView != AppView.HOME || lastScreen != "MODE_SELECTION") {
            activity.composeNavigate("MODE_SELECTION")
        }
        refresh()
    }

    override fun launchSelected() {
        val os = state.selectedOs ?: return
        val needed = if (os == OsKind.WINDOWS) ComponentCatalog.ID_WINDOWS_RUNTIME else ComponentCatalog.ID_UBUNTU_RUNTIME
        requireComponentThen(needed, strings["comp_need_launch"]) {
            dialog = null
            activity.composeOpenWorkspace(os == OsKind.WINDOWS)
            refresh()
        }
    }

    override fun launchLive() {
        requireComponentThen(ComponentCatalog.ID_UBUNTU_RUNTIME, strings["comp_need_live"]) {
            livePrefs()
            activity.composeStartLive()
            refresh()
        }
    }

    override fun stopVm() {
        setDrawerOpen(false)
        if (state.shuttingDown) activity.composeForceStopNow()
        else activity.composeStop()
        refresh()
    }

    override fun forceStopVm() {
        setDrawerOpen(false)
        activity.composeForceStopNow()
        refresh()
    }

    override fun openSession() {
        overrideView = null
        activity.composeBackToRunningVm()
        refresh()
    }

    override fun back() {
        if (overrideView != null) {
            overrideView = null
            refresh()
            return
        }
        // In-app Back button must NEVER exit the app when already on Home (e.g. double-tap
        // while an outgoing screen is still animating out).
        if (state.view == AppView.HOME || mappedView == AppView.HOME) {
            return
        }
        activity.composeBack()
        refresh()
    }

    override fun setLanguage(code: String) {
        UiLanguage.select(activity, StringsData.indexFor(code))
        refresh()
    }

    override fun setTheme(theme: UiTheme) {
        prefs.edit().putString("openavf_theme", theme.key).apply()
        refresh()
    }

    override fun setIconStyle(style: String) {
        val alias = when (style) {
            "dark" -> ProductAppearance.Color.BLUE
            "light" -> ProductAppearance.Color.GREY
            "matrix" -> ProductAppearance.Color.PURPLE
            else -> return
        }
        if (ProductAppearance.launcherIcon(activity) != alias) ProductAppearance.setLauncherIcon(activity, alias)
        prefs.edit().putString("openavf_icon_style", style).apply()
        refresh()
    }

    override fun setVerifyIso(value: Boolean) {
        prefs.edit().putBoolean("skip_disk_validation", !value).apply()
        refresh()
    }

    override fun setTelemetry(value: Boolean) {
        prefs.edit().putBoolean("compatibility_share_results", value).apply()
        refresh()
    }

    override fun setWsTab(index: Int) {
        val tabs = arrayOf("Performance", "Display", "Input", "Audio", "Storage")
        activity.composeSetWorkspaceTab(tabs[index.coerceIn(0, tabs.size - 1)])
        refresh()
    }

    override fun setRam(gib: Int) {
        if (activity.composeRunning()) return
        val mem = android.app.ActivityManager.MemoryInfo()
        activity.getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(mem)
        if (gib * (1L shl 30) > mem.totalMem - 3L * (1L shl 30)) {
            showMessage(if (langCode == "ru") "Недостаточно памяти Android для $gib ГБ (нужен запас 3 ГБ)." else "Not enough Android memory for $gib GB (3 GB reserve required).")
            return
        }
        if (state.selectedOs == OsKind.WINDOWS) {
            if (gib !in state.windowsRamOptions) return
            prefs.edit().putInt("windows_ram_gib", gib).apply()
        } else prefs.edit().putInt("linux_ram_gib", gib).apply()
        refresh()
    }

    override fun setWindowsRefreshHz(hz: Int) {
        val clamped = if (hz >= 90) 120 else 60
        prefs.edit().putInt("windows_refresh_hz", clamped).apply()
        if (activity.composeRunning() && state.selectedOs == OsKind.WINDOWS) {
            activity.applySessionRefreshRate(clamped)
        }
        refresh()
    }

    override fun setOneCpu(one: Boolean) {
        if (activity.composeRunning()) return
        prefs.edit().putBoolean("linux_one_cpu", one).apply()
        refresh()
    }

    override fun setGraphics(index: Int) {
        if (index !in gfxNames.indices) return
        applyGfx(index)
        refresh()
    }

    override fun setResolution(res: String) {
        val value = res.replace("×", "x")
        val ds = DisplaySettings(prefs)
        val mode = ds.selected { MavkRuntimeAssets.isBundled(activity) }
        ds.setResolution(mode, value)
        refresh()
    }

    private fun winToggleChecked(key: String, fallback: Boolean): Boolean =
        runCatching {
            windowsResources?.getMethod("composeChecked", android.app.Activity::class.java, String::class.java)
                ?.invoke(null, activity, key) as? Boolean
        }.getOrNull() ?: fallback

    private fun winToggleInvoke(key: String): Boolean =
        runCatching {
            windowsResources?.getMethod("composeToggle", android.app.Activity::class.java, String::class.java)
                ?.invoke(null, activity, key)
            true
        }.getOrDefault(false)

    override fun setSessionToggle(key: String, value: Boolean) {
        val isWin = state.selectedOs == OsKind.WINDOWS
        val editor = prefs.edit()
        when (key) {
            "showFps" -> {
                editor.putBoolean("openavf_show_fps", value)
                if (isWin) winToggleInvoke("showFps")
            }
            "mouseCaptured" -> activity.composeCaptureMouse(value)
            "androidCursor" -> if (isWin) winToggleInvoke("androidCursor")
            "vmCursor" -> {
                editor.putBoolean("openavf_vm_cursor", value)
                if (isWin) winToggleInvoke("vmCursor")
            }
            "captureHotkeys" -> if (value != activity.composeHotkeys()) activity.composeToggleHotkeys()
            "sound" -> {
                editor.putBoolean("linux_audio_output_enabled", value)
                if (isWin) winToggleInvoke("sound")
            }
            "network" -> {
                editor.putBoolean("linux_internet_enabled", value)
                if (isWin) winToggleInvoke("network")
            }
            "clipboard" -> {
                editor.putBoolean("linux_text_clipboard_enabled", value)
                if (isWin) winToggleInvoke("clipboard")
            }
            "sharedFolder" -> {
                editor.putBoolean("openavf_shared_folder", value)
                if (isWin) winToggleInvoke("sharedFolder")
            }
        }
        editor.apply()
        if (!isWin && key == "clipboard") activity.composeClipboardPreferenceChanged()
        refresh()
    }

    override fun setLiveIso(iso: String) { refresh() }
    override fun livePickIso() { activity.composePickLiveIso() }
    override fun setLiveRam(mib: Int) { liveRam = mib; refresh() }
    override fun setLiveOneCpu(one: Boolean) { liveOneCpu = one; refresh() }
    override fun setLiveGfx(index: Int) { liveGfx = index; refresh() }
    override fun setLiveToggle(key: String, value: Boolean) {
        when (key) {
            "network" -> prefs.edit().putBoolean("linux_internet_enabled", value).apply()
            "sound" -> prefs.edit().putBoolean("linux_audio_output_enabled", value).apply()
        }
        refresh()
    }

    private fun livePrefs() {
        liveRam?.let { prefs.edit().putInt("ubuntu_live_ram_mib", it).apply() }
        liveOneCpu?.let { prefs.edit().putBoolean("ubuntu_live_one_cpu", it).apply() }
        liveGfx?.let { index -> if (index in gfxNames.indices) applyGfx(index) }
    }

    override fun rerunDiagnostics() {
        requireComponentThen(ComponentCatalog.ID_DIAGNOSTICS, strings["comp_need_diag"]) {
            activity.composeStartCompatibility()
            refresh()
        }
    }

    override fun exportDiagnostics() {
        val s = strings
        val text = buildString {
            appendLine("OpenAVF ${activity.composeVersionLabel()} diagnostics")
            appendLine("status: ${activity.composeCompatibilityStatus()}  checks: ${state.diagPassed}/${state.diagTotal}")
            state.diagItems.forEach { item ->
                appendLine("[${item.status}] ${item.name}: ${item.passed}/${item.total}")
                item.items.forEach { sub -> appendLine("   ${sub.label} = ${sub.value}") }
            }
        }
        try {
            val cm = activity.getSystemService(ClipboardManager::class.java)
            cm.setPrimaryClip(ClipData.newPlainText("OpenAVF diagnostics", text))
            showMessage(if (langCode == "ru") "Диагностика скопирована в буфер обмена" else "Diagnostics copied to clipboard")
        } catch (t: Throwable) {
            showMessage("Clipboard unavailable")
        }
    }

    private fun setPersistedOnboardingStage(stage: Int) {
        // Synchronous commit() is required because granting MANAGE_VIRTUAL_MACHINE changes the
        // UID's GIDs and causes ActivityManager to SIGKILL and restart this process immediately.
        prefs.edit()
            .putInt("openavf_onboarding_stage", stage)
            .putBoolean("openavf_onboarding_awaiting_perms", false)
            .commit()
    }

    override fun grantAvfViaShizuku() {
        val status = ShizukuAvfGranter.status(activity)
        if (status == ShizukuAvfGranter.Status.NOT_INSTALLED || status == ShizukuAvfGranter.Status.NOT_RUNNING) {
            openOrInstallShizuku()
            return
        }
        if (onboardingActive) {
            setPersistedOnboardingStage(1)
        }
        ShizukuAvfGranter.requestOrGrant(activity) { granted, err ->
            if (granted) {
                dialog = null
                onDialogConfirm = null
                showMessage(strings["shizuku_grant_ok"])
                if (onboardingActive) {
                    onboardingStep = 2
                    setPersistedOnboardingStage(2)
                } else {
                    activity.composeStartCompatibility()
                }
                refresh()
            } else {
                val base = strings["shizuku_grant_fail"]
                showMessage(if (!err.isNullOrBlank()) "$base ($err)" else base)
                refresh()
            }
        }
    }

    override fun openOrInstallShizuku() {
        if (onboardingActive) {
            setPersistedOnboardingStage(onboardingStep)
        }
        val shizukuPkg = "moe.shizuku.privileged.api"
        if (ShizukuAvfGranter.isShizukuInstalled(activity)) {
            val launch = activity.packageManager.getLaunchIntentForPackage(shizukuPkg)
            if (launch != null) {
                runCatching { activity.startActivity(launch) }
                return
            }
        }
        val market = android.content.Intent(
            android.content.Intent.ACTION_VIEW,
            android.net.Uri.parse("market://details?id=$shizukuPkg"),
        )
        runCatching { activity.startActivity(market) }.onFailure {
            openUrl("https://play.google.com/store/apps/details?id=$shizukuPkg")
        }
    }

    override fun onboardingNext() {
        if (onboardingStep == 0) {
            if (activity.composeHasAvfPermissions()) {
                onboardingStep = 2
                setPersistedOnboardingStage(2)
            } else {
                onboardingStep = 1
                setPersistedOnboardingStage(1)
            }
        } else if (onboardingStep == 1 && activity.composeHasAvfPermissions()) {
            onboardingStep = 2
            setPersistedOnboardingStage(2)
        }
        refresh()
    }

    override fun onboardingBack() {
        if (onboardingStep > 0) {
            onboardingStep--
            setPersistedOnboardingStage(onboardingStep)
            refresh()
        }
    }

    override fun onboardingRecheckPermissions() {
        if (activity.composeHasAvfPermissions()) {
            onboardingStep = 2
            setPersistedOnboardingStage(2)
            showMessage(strings["onb_perm_granted_note"])
        } else {
            showMessage(strings["onb_still_missing"])
        }
        refresh()
    }

    override fun onboardingRunDiagnostics() {
        onboardingActive = false
        prefs.edit()
            .putInt("openavf_onboarding_stage", -1)
            .putBoolean("openavf_onboarding_awaiting_perms", false)
            .putBoolean("openavf_onboarding_done", true)
            .commit()
        overrideView = null
        activity.composeNavigate("DIAGNOSTICS")
        activity.composeStartCompatibility()
        refresh()
    }

    override fun onboardingSkip() {
        onboardingActive = false
        prefs.edit()
            .putInt("openavf_onboarding_stage", -1)
            .putBoolean("openavf_onboarding_awaiting_perms", false)
            .putBoolean("openavf_onboarding_done", true)
            .commit()
        overrideView = null
        activity.composeNavigate("MODE_SELECTION")
        refresh()
    }

    override fun copyAdbPermissions() {
        val cmds = ShizukuAvfGranter.adbGrantCommands(activity.packageName)
        try {
            val cm = activity.getSystemService(ClipboardManager::class.java)
            cm.setPrimaryClip(ClipData.newPlainText("OpenAVF ADB permissions", cmds))
            showMessage(if (langCode == "ru") "ADB-команды скопированы в буфер обмена" else "ADB commands copied to clipboard")
        } catch (t: Throwable) {
            showMessage("Clipboard unavailable")
        }
    }

    override fun showAbout() {
        navigate(AppView.ABOUT)
    }

    override fun showThanks() {
        dialog = DialogState.Message(
            title = strings["about_thanks_title"],
            body = "DroidDeck (droid-deck.dev)\n${strings["about_thanks_droiddeck"]}",
        )
        onDialogConfirm = null
        refresh()
    }

    override fun copyBuildInfo() {
        val info = buildString {
            appendLine("OpenAVF ${activity.composeVersionLabel()} (build ${CompatibilityUpload.appVersionCode(activity.applicationContext)})")
            appendLine("Device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} (API ${android.os.Build.VERSION.SDK_INT}, Android ${android.os.Build.VERSION.RELEASE})")
            appendLine("SoC: ${android.os.Build.SOC_MANUFACTURER} ${android.os.Build.SOC_MODEL}".trim())
            appendLine("Package: ${activity.packageName}")
        }.trim()
        try {
            val cm = activity.getSystemService(ClipboardManager::class.java)
            cm.setPrimaryClip(ClipData.newPlainText("OpenAVF build info", info))
            showMessage(if (langCode == "ru") "Информация о сборке скопирована" else "Build info copied")
        } catch (t: Throwable) {
            showMessage("Clipboard unavailable")
        }
    }

    override fun openUrl(url: String) {
        runCatching {
            activity.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)))
        }
    }

    override fun showPrivacy() {
        dialog = DialogState.Message(title = strings["dlg_privacy_title"], body = ProductDialog.privacyText())
        onDialogConfirm = null
        refresh()
    }

    override fun showContact() {
        val s = strings
        dialog = DialogState.Choice(
            title = s["dlg_contact_title"],
            body = s["dlg_contact_body"],
            options = listOf(s["dlg_contact_issues"], s["dlg_contact_diag"]),
        )
        onDialogChoice = { index ->
            if (index == 0) {
                runCatching {
                    activity.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                        android.net.Uri.parse("https://github.com/dt0-imsyu/OpenAVF/issues")))
                }
            } else {
                navigate(AppView.DIAGNOSTICS)
            }
        }
        refresh()
    }

    override fun openWorkspaceMenu() {
        val os = state.selectedOs ?: return
        val windows = os == OsKind.WINDOWS
        if (state.running || state.booting) { showMessage(strings["msg_busy"]); return }
        activity.composeWorkspaceActions(windows)
    }

    override fun setCreateOs(os: OsKind) {
        createOs = os
        prefs.edit().putString("create_workspace_os", if (os == OsKind.WINDOWS) "windows" else "ubuntu").apply()
        refresh()
    }

    override fun setCreateName(name: String) { createName = name; refresh() }
    override fun setCreateRam(gib: Int) = setRam(gib)
    override fun pickCreateIso() {
        when (createOs ?: state.createOs) {
            OsKind.WINDOWS -> activity.composePickWindowsIso()
            OsKind.UBUNTU -> activity.composePickUbuntuIso()
        }
    }

    override fun createWorkspace() {
        val os = createOs ?: state.createOs
        val needed = if (os == OsKind.WINDOWS) ComponentCatalog.ID_WINDOWS_RUNTIME else ComponentCatalog.ID_UBUNTU_RUNTIME
        val label = if (os == OsKind.WINDOWS) strings["comp_need_win_create"] else strings["comp_need_ubuntu_create"]
        requireComponentThen(needed, label) {
            val title = createName.trim().ifEmpty {
                if (os == OsKind.WINDOWS) strings["create_name_win"] else strings["create_name_ubu"]
            }
            activity.composeSelectWorkspace(os == OsKind.WINDOWS)
            if (os == OsKind.WINDOWS) {
                activity.composeCreateWindows(title)
            } else {
                activity.composeCreateUbuntu(title)
            }
            refresh()
        }
    }

    override fun cancelInstall() { activity.composeStop(); refresh() }
    override fun finishInstall() { navigate(AppView.HOME) }

    override fun dismissDialog() {
        dialog = null
        onDialogConfirm = null
        onDialogChoice = null
        onDialogSave = null
        refresh()
    }

    override fun dialogConfirm() {
        val callback = onDialogConfirm
        dialog = null
        onDialogConfirm = null
        callback?.invoke()
        refresh()
    }

    override fun dialogChoice(index: Int) {
        val callback = onDialogChoice
        dialog = null
        onDialogChoice = null
        callback?.invoke(index)
        refresh()
    }

    override fun dialogSaveInput(text: String) {
        if (text.isEmpty()) return
        val callback = onDialogSave
        dialog = null
        onDialogSave = null
        callback?.invoke(text)
        refresh()
    }

    override fun setDrawerOpen(open: Boolean) {
        if (open) bringToFront()
        state = state.copy(drawerOpen = open)
        activity.composeDrawerStateChanged(open)
    }

    override fun sendHotkey(hotkey: String) { activity.composeSendHotkey(hotkey) }

    override fun minimizeSession() {
        setDrawerOpen(false)
        activity.composeMinimizeSession()
    }

    override fun restartSession() {
        setDrawerOpen(false)
        activity.composeRestartSession()
    }

    override fun transitionWait() { activity.composeTransitionWait(); refresh() }
    override fun transitionStop() {
        if (state.shuttingDown) activity.composeForceStopNow()
        else activity.composeTransitionStop()
        refresh()
    }
    override fun transitionDismiss() { activity.composeTransitionDismiss(); refresh() }
    override fun transitionReport() { activity.composeTransitionReport(); refresh() }

    // ------------------------------------------------------------ modular components

    private fun requireComponentThen(componentId: String, promptLabel: String, action: () -> Unit) {
        val cm = ComponentManager.get(activity)
        if (cm.isComponentReady(componentId)) {
            action()
            return
        }
        // Switch straight to the Components tab and start downloading right inside the card
        // in the background so the user can keep browsing while it installs!
        componentReturnView = overrideView ?: mappedView
        pendingComponentId = componentId
        pendingComponentLabel = promptLabel
        pendingComponentAction = action
        overrideView = AppView.COMPONENTS
        startBackgroundDownload(componentId)
    }

    override fun checkComponentUpdates() {
        ComponentManager.get(activity).checkForUpdatesAsync(null)
        refresh()
    }

    override fun downloadComponent(id: String) {
        downloadComponentVersion(id, "")
    }

    override fun downloadComponentVersion(id: String, version: String) {
        pendingComponentId = id
        pendingComponentLabel = ""
        pendingComponentAction = null
        startBackgroundDownload(id, version)
    }

    override fun selectComponentVersion(id: String, version: String, useBundled: Boolean) {
        if (ComponentManager.get(activity).selectVersion(id, version, useBundled)) {
            showMessage("${strings["comp_version_switched"]}: v$version")
        }
        refresh()
    }

    override fun deleteComponentVersion(id: String, version: String) {
        if (ComponentManager.get(activity).deleteVersion(id, version)) {
            showMessage("${strings["comp_version_deleted"]}: v$version")
        }
        refresh()
    }

    override fun cancelQueuedComponent(id: String) {
        ComponentManager.get(activity).cancelQueuedDownload(id)
        refresh()
    }

    override fun discardPartialComponent(id: String) {
        ComponentManager.get(activity).discardPartialDownload(id)
        refresh()
    }

    private fun startBackgroundDownload(id: String, version: String = "") {
        if (id.isEmpty()) return
        val cm = ComponentManager.get(activity)
        cm.downloadAndInstallVersion(
            id,
            version,
            {
                handler.post {
                    val pending = pendingComponentAction
                    pendingComponentAction = null
                    pendingComponentLabel = ""
                    pendingComponentId = ""
                    cm.clearTransferStatus()
                    showMessage(strings["comp_install_done"])
                    if (pending != null && state.view == AppView.COMPONENTS) {
                        overrideView = componentReturnView
                        componentReturnView = null
                        pending.invoke()
                    } else {
                        componentReturnView = null
                        refresh()
                    }
                }
            },
            { err ->
                handler.post {
                    showMessage(err)
                    refresh()
                }
            },
        )
        refresh()
    }

    override fun cancelComponentDownload() {
        ComponentManager.get(activity).cancelActiveTransfer()
        pendingComponentAction = null
        pendingComponentLabel = ""
        pendingComponentId = ""
        componentReturnView = null
        refresh()
    }

    override fun rollbackComponent(id: String) {
        if (ComponentManager.get(activity).rollback(id)) {
            showMessage(strings["comp_rollback_ok"])
        }
        refresh()
    }

    override fun removeComponent(id: String) {
        val item = state.components.firstOrNull { it.id == id }
        val body = if (item?.inUseByWorkspace == true) {
            strings["comp_remove_in_use"]
        } else {
            strings["comp_remove_body"]
        }
        dialogConfirm(
            title = strings["comp_remove_title"],
            body = body,
            confirmLabel = strings["btn_delete"],
            destructive = true,
            onConfirm = Runnable {
                ComponentManager.get(activity).remove(id)
                showMessage(strings["comp_remove_ok"])
                refresh()
            },
        )
    }

    override fun importComponentArchive(componentId: String) {
        activity.composePickComponentArchive(componentId)
    }

    fun onComponentArchivePicked(uri: android.net.Uri, fallbackId: String) {
        pendingComponentId = fallbackId
        overrideView = AppView.COMPONENTS
        val cm = ComponentManager.get(activity)
        cm.importLocalArchive(
            uri,
            fallbackId,
            {
                handler.post {
                    val pending = pendingComponentAction
                    pendingComponentAction = null
                    pendingComponentLabel = ""
                    pendingComponentId = ""
                    cm.clearTransferStatus()
                    showMessage(strings["comp_install_done"])
                    if (pending != null) {
                        overrideView = componentReturnView
                        componentReturnView = null
                        pending.invoke()
                    } else {
                        refresh()
                    }
                }
            },
            { err ->
                handler.post {
                    showMessage(err)
                    refresh()
                }
            },
        )
        refresh()
    }

    private fun showMessage(text: String) {
        message = text
        val seq = ++messageSeq
        handler.postDelayed({ if (seq == messageSeq) { message = null; refresh() } }, 2600)
        refresh()
    }

    // Kept for ProductDialog.quickMenu / choose arrays that arrive as Object arrays.
    @Suppress("unused")
    private fun optionsOf(values: Array<out Any?>): Array<String> = values.map { it?.toString() ?: "" }.toTypedArray()
}
