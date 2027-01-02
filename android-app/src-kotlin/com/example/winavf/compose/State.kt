package com.example.winavf.compose

enum class OsKind { WINDOWS, UBUNTU }

enum class AppView { HOME, SESSION, WS_SETTINGS, LIVE, COMPONENTS, DIAGNOSTICS, APP_SETTINGS, ABOUT, CREATE, INSTALLER, ONBOARDING }

data class Stage(val nameRu: String, val nameEn: String, val titleRu: String, val titleEn: String, val detailRu: String, val detailEn: String, val end: Int)

internal object Stages {
    val WINDOWS = listOf(
        Stage("AVF", "AVF", "Инициализация Android AVF", "Initializing Android AVF", "Подготовка памяти и процессоров…", "Preparing memory and virtual CPUs…", 15),
        Stage("UEFI", "UEFI", "Загрузка UEFI", "Starting UEFI", "Чтение загрузочного раздела…", "Reading the boot partition…", 32),
        Stage("Ядро", "Kernel", "Загрузка ядра Windows", "Loading the Windows kernel", "Запуск системных драйверов…", "Starting system drivers…", 52),
        Stage("GPU", "GPU", "Запуск графики", "Starting graphics", "Подготовка видеовывода…", "Preparing the display…", 74),
        Stage("Службы", "Services", "Подключение к Windows", "Connecting to Windows", "Ожидание гостевых служб…", "Waiting for guest services…", 92),
        Stage("Экран", "Display", "Запуск рабочего стола", "Starting the desktop", "Ожидание первого кадра…", "Waiting for the first frame…", 100),
    )
    val UBUNTU = listOf(
        Stage("AVF", "AVF", "Инициализация Android AVF", "Initializing Android AVF", "Выделение памяти, vCPU и virtio-blk…", "Allocating memory, vCPU and virtio-blk…", 18),
        Stage("UEFI", "UEFI", "Запуск UEFI / GRUB", "Booting UEFI / GRUB", "Чтение образа ядра Linux ARM64…", "Reading Linux ARM64 kernel image…", 36),
        Stage("Ядро", "Kernel", "Инициализация Linux", "Booting Linux", "Монтирование rootfs и драйверов virtio…", "Mounting rootfs and virtio drivers…", 62),
        Stage("Экран", "Display", "Графическая подсистема", "Graphics Subsystem", "Инициализация графического сеанса…", "Starting the graphical session…", 84),
        Stage("GNOME", "GNOME", "Запуск сессии Ubuntu", "Starting Ubuntu Session", "Ожидание первого кадра GNOME", "Waiting for the first GNOME frame", 100),
    )
    val INSTALL = listOf(
        Stage("Образ ISO", "ISO Check", "Подготовка установочного образа", "Preparing install image", "Проверка ISO и создание sparse-диска…", "Checking ISO and creating sparse disk…", 20),
        Stage("Диск GPT", "GPT Disk", "Разметка виртуального диска", "Partitioning virtual disk", "Создание разделов MSR и NTFS…", "Creating MSR and NTFS partitions…", 28),
        Stage("Система", "System", "Установка Windows 11", "Installing Windows 11", "Развёртывание образа через DISM…", "Deploying Windows image via DISM…", 82),
        Stage("Драйверы", "Drivers", "Драйверы и служба синхронизации", "Drivers & sync service", "Интеграция VirtIO, брокера и openavf-driver-sync…", "Injecting VirtIO, broker & openavf-driver-sync…", 92),
        Stage("Загрузка", "Bootloader", "Настройка загрузчика UEFI", "Configuring UEFI bootloader", "Запись конфигурации BCD…", "Writing UEFI BCD store…", 96),
        Stage("Запуск", "First Boot", "Первый запуск Windows 11", "First boot of Windows 11", "Настройка локального профиля и драйверов…", "Applying local profile and drivers…", 100),
    )

    fun forOs(os: OsKind) = if (os == OsKind.WINDOWS) WINDOWS else UBUNTU
}

/** A workspace that actually exists in the app's storage. */
data class WorkspaceItem(
    val os: OsKind,
    val title: String,
    val installed: Boolean,
    val sub: String,
)

data class DiagSub(val label: String, val value: String, val passed: Boolean, val failed: Boolean)

data class ReadinessItem(
    val title: String,
    val value: String,
    val status: String, // pass | warn | fail | wait | scan
)

data class DiagTechDetail(
    val label: String,
    val value: String,
    val status: String = "neutral", // pass | warn | fail | neutral
)

data class DiagItem(
    val name: String,
    val passed: Int,
    val total: Int,
    val observed: Int,
    val status: String, // pass | partial | fail | wait | scan
    val icon: String,
    val items: List<DiagSub>,
)

/** One parsed Windows edition from install.wim/install.esd. */
data class WinEditionOption(
    val index: Int,
    val label: String,
    val languages: List<String>,
)

/** Real-time telemetry from the hybrid WinPE installer. */
data class WinInstallLiveState(
    val active: Boolean = false,
    val stageKey: String = "PREP",
    val detail: String = "",
    val percent: Int = 0,
    val dismPercent: Float = -1f,
    val elapsedSeconds: Long = 0L,
    val errorMessage: String = "",
    val consoleLines: List<String> = emptyList(),
    val editionLabel: String = "",
    val language: String = "en-US",
    val diskSizeGib: Int = 32,
)

/** Explicit live status of the Windows GPU bridge & driver-sync pipeline (never silent on failure). */
data class WinGpuBridgeBanner(
    val severity: String = "none", // none | ok | warn | error
    val title: String = "",
    val detail: String = "",
    val logText: String = "",
)

/** One selectable / downloadable / cached version inside a component card's version dropdown. */
data class ComponentVersionUiItem(
    val version: String,
    val active: Boolean,
    val installed: Boolean,
    val bundled: Boolean,
    val remoteAvailable: Boolean,
    val canDelete: Boolean = false,
    val archiveBytes: Long = 0L,
    val diskBytes: Long = 0L,
)

/** Modular downloadable or built-in runtime component shown in the Components tab. */
data class ComponentUiItem(
    val id: String,
    val name: String,
    val description: String,
    val icon: String,
    val status: String, // bundled | installed | not_installed | update_available | queued | downloading
    val installedVersion: String = "",
    val remoteVersion: String = "",
    val previousVersion: String = "",
    val archiveBytes: Long = 0L,
    val unpackedBytes: Long = 0L,
    val installedBytes: Long = 0L,
    val partialBytes: Long = 0L,
    val partialTotalBytes: Long = 0L,
    val partialPercent: Int = 0,
    val partialVersion: String = "",
    val canRollback: Boolean = false,
    val canRemove: Boolean = false,
    val bundledInApk: Boolean = false,
    val inUseByWorkspace: Boolean = false,
    val versions: List<ComponentVersionUiItem> = emptyList(),
)

/** Live state for the full DroidDeck-style component download & preparation screen. */
data class ComponentDownloadState(
    val componentId: String = "",
    val componentName: String = "",
    val componentDescription: String = "",
    val componentIcon: String = "pkg",
    val version: String = "",
    val archiveBytes: Long = 0L,
    val unpackedBytes: Long = 0L,
    val availableSpaceBytes: Long = 0L,
    val stage: String = "idle", // prompt | checking_space | downloading | verifying | extracting | done | error | cancelled
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val percent: Int = 0,
    val speedBytesPerSec: Long = 0L,
    val errorMessage: String = "",
    val hasPendingAction: Boolean = false,
    val pendingActionLabel: String = "",
)

/** Dialog rendered by the Compose layer instead of the legacy Java ProductDialog. */
sealed class DialogState {
    abstract val title: String
    data class Message(
        override val title: String,
        val body: String,
        val confirmLabel: String? = null,
        val cancelLabel: String? = null,
        val destructive: Boolean = false,
        val monoBlock: String? = null,
        val shizukuActionLabel: String? = null,
        val shizukuActionEnabled: Boolean = false,
    ) : DialogState()
    data class Choice(
        override val title: String,
        val body: String,
        val options: List<String>,
        val selected: Int = -1,
        val primary: Int = -1,
        val icons: List<String>? = null,
    ) : DialogState()
    data class Input(
        override val title: String,
        val initial: String,
        val maxLength: Int = 42,
    ) : DialogState()
}

data class AppUiState(
    val view: AppView = AppView.HOME,
    val workspaces: List<WorkspaceItem> = emptyList(),
    val selectedOs: OsKind? = null,
    val running: Boolean = false,
    val booting: Boolean = false,
    val shuttingDown: Boolean = false,
    val desktopVisible: Boolean = false,
    val bootProgress: Int = 0,
    // boot / power transition reported by RuntimeTransition (null when idle)
    val transitionMode: String = "NONE",
    val transitionWaiting: Boolean = false,
    val canForceStop: Boolean = false,
    val transitionError: String = "",
    val transitionStorageError: Boolean = false,
    val hasUbuntuIso: Boolean = false,
    val hasWindowsIso: Boolean = false,
    val wsTab: Int = 0,
    val language: String = "en",
    val theme: UiTheme = UiTheme.OLED,
    val iconStyle: String = "dark",
    val verifyIso: Boolean = true,
    val telemetry: Boolean = false,
    // Ubuntu workspace configuration (shared with the Java launch path)
    val ramGiB: Int = 4,
    val oneCpu: Boolean = false,
    val graphicsIndex: Int = 0,
    val graphicsLabels: List<String> = listOf("Default", "Software X11", "VirGL", "MaliBridge"),
    val resolution: String = "1280×800",
    val resolutions: List<String> = listOf("1280×800", "1920×1080", "1920×1200"),
    val clipboard: Boolean = false,
    val sound: Boolean = true,
    val network: Boolean = true,
    // Windows-only real preferences
    val sharedFolder: Boolean = true,
    // session overlay
    val showFps: Boolean = true,
    val mouseCaptured: Boolean = false,
    val androidCursor: Boolean = true,
    val vmCursor: Boolean = true,
    val captureHotkeys: Boolean = true,
    val drawerOpen: Boolean = false,
    val fpsLabel: String = "",
    // live draft
    val liveIso: String = "",
    val liveIsoPresent: Boolean = false,
    val liveRamMiB: Int = 4096,
    val liveOneCpu: Boolean = false,
    val liveGfx: Int = 0,
    val liveNetwork: Boolean = true,
    val liveSound: Boolean = true,
    // diagnostics
    val diagRunning: Boolean = false,
    val diagPassed: Int = 0,
    val diagObserved: Int = 0,
    val diagTotal: Int = 32,
    val diagStatus: String = "wait",
    val diagSummary: List<ReadinessItem> = emptyList(),
    val diagTechDetails: List<DiagTechDetail> = emptyList(),
    val diagItems: List<DiagItem> = emptyList(),
    val permissionsGranted: Boolean = true,
    val shizukuStatus: String = "NOT_INSTALLED",
    val onboardingStep: Int = 0,
    val adbGrantCommands: String = "",
    // create draft
    val createOs: OsKind = OsKind.WINDOWS,
    val createName: String = "",
    val createRamGiB: Int = 6,
    val createIso: String = "",
    val createIsoPresent: Boolean = false,
    val ubuntuIsoLoading: Boolean = false,
    val ubuntuIsoProgress: Float = -1f,
    val windowsIsoLoading: Boolean = false,
    // Windows hybrid create draft
    val winIsoEditions: List<WinEditionOption> = emptyList(),
    val winIsoEsd: Boolean = false,
    val createWinEditionIndex: Int = 1,
    val createWinLanguages: List<String> = emptyList(),
    val createWinLanguage: String = "en-US",
    val winDriverVersions: List<String> = emptyList(),
    val createWinDriverVersion: String = "",
    val winResolutionPresets: List<String> = listOf("1920×1200 (16:10)", "1440×900 (16:10)", "1920×1080 (16:9)"),
    val createWinResolution: String = "1920×1200 (16:10)",
    val hostSupports120Hz: Boolean = true,
    val createWinRefreshHz: Int = 120,
    val winDiskSizeOptions: List<Int> = listOf(28, 32, 48, 64, 128),
    val createWinDiskGib: Int = 32,
    val winRamPresets: List<Int> = listOf(4, 6, 8),
    val createWinRamGib: Int = 4,
    val createWinOneCpu: Boolean = false,
    val createWinGpuAccel: Boolean = true,
    val createWinStep: Int = 0,
    val createWinAudio: Boolean = true,
    val createWinNetwork: Boolean = true,
    val createWinMouseCapture: Boolean = false,
    val createWinCaptureHotkeys: Boolean = true,
    val freeStorageGib: Double = 0.0,
    // Windows workspace settings (existing workspace)
    val winWsTab: Int = 0,
    val winTargetDriverVersion: String = "",
    val winAppliedDriverVersion: String = "",
    val winGpuAccelEnabled: Boolean = true,
    val winDriverSyncPending: Boolean = false,
    val winDiskLogicalGib: Int = 0,
    val winDiskActualUsedLabel: String = "",
    val winResolution: String = "1920×1200 (16:10)",
    val winPendingDiskExpand: Boolean = false,
    val winAudioEnabled: Boolean = true,
    val winNetworkEnabled: Boolean = true,
    val winMouseCaptureEnabled: Boolean = false,
    val winCaptureHotkeysEnabled: Boolean = true,
    val winOneCpu: Boolean = false,
    val winGpuBridge: WinGpuBridgeBanner = WinGpuBridgeBanner(),
    // installer
    val installActive: Boolean = false,
    val installProgress: Int = 0,
    val winInstall: WinInstallLiveState = WinInstallLiveState(),
    // misc
    val message: String? = null,
    val dialog: DialogState? = null,
    val recentLabel: String? = null,
    val versionLabel: String = "",
    val buildCode: Int = 200,
    val deviceModel: String = "",
    val storageLabel: String = "",
    val diskCapacity: String = "",
    val availableSpace: String = "",
    val windowsMemory: Int = 0,
    val windowsRamOptions: List<Int> = emptyList(),
    val windowsRefreshHz: Int = 120,
    val platform: String = "",
    val componentsChecked: Boolean = false,
    val components: List<ComponentUiItem> = emptyList(),
    val componentsUsedBytes: Long = 0L,
    val componentsFreeBytes: Long = 0L,
    val componentsChecking: Boolean = false,
    val componentsError: String = "",
    val hasComponentUpdates: Boolean = false,
    val componentUpdateCount: Int = 0,
    val componentDownload: ComponentDownloadState = ComponentDownloadState(),
)

/** All user intents the Compose layer can raise; implemented by the Java bridge. */
interface OpenAvfActions {
    fun navigate(view: AppView)
    fun openWorkspace(os: OsKind)
    fun launchSelected()
    fun launchLive()
    fun stopVm()
    fun forceStopVm()
    fun openSession()
    fun back()
    fun refresh()

    fun setLanguage(code: String)
    fun setTheme(theme: UiTheme)
    fun setIconStyle(style: String)
    fun setVerifyIso(value: Boolean)
    fun setTelemetry(value: Boolean)

    fun setWsTab(index: Int)
    fun setRam(gib: Int)
    fun setWindowsRefreshHz(hz: Int)
    fun setOneCpu(one: Boolean)
    fun setGraphics(index: Int)
    fun setResolution(res: String)
    fun setSessionToggle(key: String, value: Boolean)

    fun setLiveIso(iso: String)
    fun livePickIso()
    fun setLiveRam(mib: Int)
    fun setLiveOneCpu(one: Boolean)
    fun setLiveGfx(index: Int)
    fun setLiveToggle(key: String, value: Boolean)

    fun rerunDiagnostics()
    fun exportDiagnostics()
    fun grantAvfViaShizuku()
    fun openOrInstallShizuku()
    fun copyAdbPermissions()
    fun onboardingNext()
    fun onboardingBack()
    fun onboardingRecheckPermissions()
    fun onboardingRunDiagnostics()
    fun onboardingSkip()
    fun showAbout()
    fun showThanks()
    fun copyBuildInfo()
    fun openUrl(url: String)
    fun showPrivacy()
    fun showContact()
    fun openWorkspaceMenu()

    fun setCreateOs(os: OsKind)
    fun setCreateName(name: String)
    fun setCreateRam(gib: Int)
    fun pickCreateIso()
    fun createWorkspace()
    fun setCreateWinEdition(index: Int)
    fun setCreateWinLanguage(lang: String)
    fun setCreateWinDriverVersion(version: String)
    fun setCreateWinResolution(res: String)
    fun setCreateWinRefreshHz(hz: Int)
    fun setCreateWinDiskGib(gib: Int)
    fun setCreateWinRamGib(gib: Int)
    fun setCreateWinOneCpu(one: Boolean)
    fun setCreateWinGpuAccel(enabled: Boolean)
    fun setCreateWinStep(step: Int)
    fun setCreateWinDeviceToggle(key: String, enabled: Boolean)
    fun setWinWsTab(index: Int)
    fun setWinTargetDriverVersion(version: String)
    fun setWinGpuAccel(enabled: Boolean)
    fun setWinResolution(res: String)
    fun setWinOneCpu(one: Boolean)
    fun setWinDeviceToggle(key: String, enabled: Boolean)
    fun showWinDriverLog()
    fun expandWinDisk(newDiskGib: Int)
    fun cancelInstall()
    fun finishInstall()

    fun dismissDialog()
    fun dialogConfirm()
    fun dialogChoice(index: Int)
    fun dialogSaveInput(text: String)

    fun setDrawerOpen(open: Boolean)
    fun sendHotkey(hotkey: String)
    fun minimizeSession()
    fun restartSession()

    // RuntimeTransition controls (boot / shutdown / error states)
    fun transitionWait()
    fun transitionStop()
    fun transitionDismiss()
    fun transitionReport()

    // Modular component manager actions
    fun checkComponentUpdates()
    fun downloadComponent(id: String)
    fun downloadComponentVersion(id: String, version: String)
    fun selectComponentVersion(id: String, version: String, useBundled: Boolean)
    fun deleteComponentVersion(id: String, version: String)
    fun cancelQueuedComponent(id: String)
    fun discardPartialComponent(id: String)
    fun cancelComponentDownload()
    fun rollbackComponent(id: String)
    fun removeComponent(id: String)
    fun importComponentArchive(componentId: String)
}
