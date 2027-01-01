// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.util.Log
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 1-tap AVF permission granter via Shizuku with safe fallback to `adb shell pm grant`.
 *
 * MediaTek compatibility note (Shizuku issue #1198):
 * Shizuku `UserService` (`Shizuku.bindUserService`) crashes on several MediaTek/Dimensity
 * devices. This implementation intentionally avoids `UserService` altogether:
 *  1) Primary path: direct `IPackageManager.grantRuntimePermission` via `ShizukuBinderWrapper`
 *     under a strict timeout.
 *  2) Secondary path: bounded `Shizuku.newProcess("sh", "-c", "pm grant ...")` with hard
 *     timeout and forced process teardown so a wedged Shizuku daemon cannot hang or crash OpenAVF.
 *  3) Clean fallback to `adb shell pm grant` commands when Shizuku is missing, stopped,
 *     denied, dead, or timed out.
 */
object ShizukuAvfGranter {
    private const val TAG = "OpenAVF-Shizuku"
    private const val SHIZUKU_PKG = "moe.shizuku.privileged.api"
    private const val REQ_CODE = 17801
    internal const val PERMISSION_TIMEOUT_MS = 30_000L
    internal const val BINDER_GRANT_TIMEOUT_MS = 6_000L
    internal const val SHELL_GRANT_TIMEOUT_MS = 6_000L

    val PERMS = arrayOf(
        // Grant USE_CUSTOM_VIRTUAL_MACHINE (gids=[]) BEFORE MANAGE_VIRTUAL_MACHINE (gids=[3013]).
        // Granting MANAGE_VIRTUAL_MACHINE changes the UID's GIDs and causes ActivityManager to
        // kill and restart the process immediately; granting it last ensures both permissions
        // are committed before the GID-change restart happens.
        "android.permission.USE_CUSTOM_VIRTUAL_MACHINE",
        "android.permission.MANAGE_VIRTUAL_MACHINE",
    )

    enum class Status { GRANTED, READY, NEEDS_AUTH, NOT_RUNNING, NOT_INSTALLED }

    private val worker = Executors.newCachedThreadPool { r ->
        Thread(r, "OpenAVF-Shizuku").apply { isDaemon = true }
    }
    private val main: Handler by lazy { Handler(Looper.getMainLooper()) }
    private val inFlight = AtomicBoolean(false)

    @Volatile
    private var binderCallback: (() -> Unit)? = null
    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        main.post { binderCallback?.invoke() }
    }
    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        Log.w(TAG, "Shizuku binder died (MediaTek=${isMediaTekDevice()})")
        main.post { binderCallback?.invoke() }
    }
    private val listenersRegistered = AtomicBoolean(false)

    fun registerBinderListeners(onChanged: () -> Unit) {
        binderCallback = onChanged
        if (listenersRegistered.compareAndSet(false, true)) {
            runCatching { Shizuku.addBinderReceivedListenerSticky(binderReceivedListener) }
                .onFailure { Log.w(TAG, "addBinderReceivedListenerSticky failed", it) }
            runCatching { Shizuku.addBinderDeadListener(binderDeadListener) }
                .onFailure { Log.w(TAG, "addBinderDeadListener failed", it) }
        }
    }

    fun unregisterBinderListeners() {
        binderCallback = null
        if (listenersRegistered.compareAndSet(true, false)) {
            runCatching { Shizuku.removeBinderReceivedListener(binderReceivedListener) }
            runCatching { Shizuku.removeBinderDeadListener(binderDeadListener) }
        }
    }

    /** Returns the exact `adb shell` fallback commands (AVF permissions + hidden_api_policy fallback). */
    fun adbGrantCommands(packageName: String): String =
        (PERMS.map { perm -> "adb shell pm grant $packageName $perm" }
            + "adb shell settings put global hidden_api_policy 1").joinToString("\n")

    /** Pure helper to detect MediaTek/Dimensity SoCs affected by Shizuku #1198. */
    internal fun isMediaTekDevice(
        socManufacturer: String?,
        hardware: String?,
        board: String?,
        socModel: String?,
    ): Boolean {
        val combined = listOfNotNull(socManufacturer, hardware, board, socModel)
            .joinToString(" ")
            .lowercase(Locale.ROOT)
        return combined.contains("mediatek")
            || combined.contains("dimensity")
            || Regex("\\bmt[68][0-9]{3}").containsMatchIn(combined)
    }

    fun isMediaTekDevice(): Boolean = runCatching {
        isMediaTekDevice(
            socManufacturer = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MANUFACTURER else null,
            hardware = Build.HARDWARE,
            board = Build.BOARD,
            socModel = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else null,
        )
    }.getOrDefault(false)

    internal fun resolveStatus(
        hasPermissions: Boolean,
        running: Boolean,
        installed: Boolean,
        authorized: Boolean,
    ): Status = when {
        hasPermissions -> Status.GRANTED
        running && authorized -> Status.READY
        running -> Status.NEEDS_AUTH
        installed -> Status.NOT_RUNNING
        else -> Status.NOT_INSTALLED
    }

    fun hasAllAvfPermissions(context: Context): Boolean = runCatching {
        PERMS.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    }.getOrDefault(false)

    fun isShizukuInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getPackageInfo(SHIZUKU_PKG, 0)
        true
    }.getOrDefault(false)

    fun isShizukuRunning(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    private fun isShizukuAuthorized(): Boolean = runCatching {
        !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    fun status(context: Context): Status {
        val granted = hasAllAvfPermissions(context)
        if (granted) return Status.GRANTED
        val running = isShizukuRunning()
        val authorized = if (running) isShizukuAuthorized() else false
        val installed = running || isShizukuInstalled(context)
        return resolveStatus(granted, running, installed, authorized)
    }

    fun requestOrGrant(context: Context, onResult: (Boolean, String?) -> Unit) {
        val appCtx = context.applicationContext
        if (hasAllAvfPermissions(appCtx)) {
            main.post { onResult(true, null) }
            return
        }
        if (!isShizukuRunning()) {
            val msg = if (isShizukuInstalled(appCtx)) {
                "Shizuku service is not running — start Shizuku or use adb shell pm grant"
            } else {
                "Shizuku is not installed — use adb shell pm grant"
            }
            main.post { onResult(false, msg) }
            return
        }
        if (!inFlight.compareAndSet(false, true)) {
            main.post { onResult(false, "Shizuku grant already in progress") }
            return
        }

        val finish: (Boolean, String?) -> Unit = { ok, err ->
            inFlight.set(false)
            main.post { onResult(ok, err) }
        }

        if (!isShizukuAuthorized()) {
            val completed = AtomicBoolean(false)
            lateinit var timeoutTask: Runnable
            val listener = object : Shizuku.OnRequestPermissionResultListener {
                override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                    if (requestCode != REQ_CODE) return
                    if (!completed.compareAndSet(false, true)) return
                    main.removeCallbacks(timeoutTask)
                    runCatching { Shizuku.removeRequestPermissionResultListener(this) }
                    if (grantResult == PackageManager.PERMISSION_GRANTED) {
                        grantNowAsync(appCtx, finish)
                    } else {
                        finish(false, "Shizuku access denied — use adb shell pm grant")
                    }
                }
            }
            timeoutTask = Runnable {
                if (!completed.compareAndSet(false, true)) return@Runnable
                runCatching { Shizuku.removeRequestPermissionResultListener(listener) }
                val mtkHint = if (isMediaTekDevice()) " (MediaTek Shizuku fallback)" else ""
                Log.w(TAG, "Shizuku permission dialog timed out$mtkHint")
                finish(false, "Shizuku timed out$mtkHint — use adb shell pm grant")
            }
            runCatching {
                Shizuku.addRequestPermissionResultListener(listener)
                main.postDelayed(timeoutTask, PERMISSION_TIMEOUT_MS)
                Shizuku.requestPermission(REQ_CODE)
            }.onFailure { err ->
                if (completed.compareAndSet(false, true)) {
                    main.removeCallbacks(timeoutTask)
                    runCatching { Shizuku.removeRequestPermissionResultListener(listener) }
                    finish(false, err.message ?: "Shizuku request failed — use adb shell pm grant")
                }
            }
            return
        }
        grantNowAsync(appCtx, finish)
    }

    private fun currentUserId(): Int {
        return runCatching {
            val method = UserHandle::class.java.getMethod("myUserId")
            (method.invoke(null) as? Int) ?: 0
        }.getOrElse {
            runCatching { Process.myUserHandle().hashCode() }.getOrDefault(0)
        }
    }

    private fun grantNowAsync(context: Context, finish: (Boolean, String?) -> Unit) {
        worker.execute {
            val pkg = context.packageName
            val mtk = isMediaTekDevice()
            var lastError: String? = null

            // Ensure hidden AVF APIs are accessible: HiddenApiBypass is primary in-process,
            // and if it did not unlock them, set `hidden_api_policy 1` via Shizuku as a fallback
            // BEFORE granting MANAGE_VIRTUAL_MACHINE (which triggers a GID-change process restart).
            if (!HiddenApiAccess.canSeeHiddenAvfApi() && isShizukuRunning()) {
                applyHiddenApiPolicyViaShizuku()
            }

            // Primary path: direct IPackageManager.grantRuntimePermission via ShizukuBinderWrapper
            // (avoids Shizuku UserService completely to prevent MediaTek #1198 crashes).
            val binderFuture = worker.submit(Callable<Unit> {
                if (!isShizukuRunning()) error("Shizuku binder disconnected")
                val rawBinder = SystemServiceHelper.getSystemService("package")
                    ?: error("package service unavailable")
                val wrapped: IBinder = ShizukuBinderWrapper(rawBinder)
                val stubClass = Class.forName("android.content.pm.IPackageManager\$Stub")
                val pm = stubClass.getMethod("asInterface", IBinder::class.java).invoke(null, wrapped)
                val userId = currentUserId()
                val grantMethod = pm.javaClass.getMethod(
                    "grantRuntimePermission",
                    String::class.java,
                    String::class.java,
                    Int::class.javaPrimitiveType,
                )
                for (perm in PERMS) {
                    if (context.checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) {
                        grantMethod.invoke(pm, pkg, perm, userId)
                    }
                }
            })
            runCatching {
                binderFuture.get(BINDER_GRANT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            }.onFailure { err ->
                binderFuture.cancel(true)
                lastError = when (err) {
                    is TimeoutException -> "Shizuku binder timed out after ${BINDER_GRANT_TIMEOUT_MS}ms"
                    else -> err.cause?.cause?.message ?: err.cause?.message ?: err.message
                }
                Log.w(TAG, "IPackageManager grant path failed (mtk=$mtk): $lastError")
            }

            // Secondary path: bounded `pm grant` via Shizuku.newProcess (also no UserService).
            if (!hasAllAvfPermissions(context) && isShizukuRunning()) {
                var proc: java.lang.Process? = null
                runCatching {
                    val newProc = Shizuku::class.java.getDeclaredMethod(
                        "newProcess",
                        Array<String>::class.java,
                        Array<String>::class.java,
                        String::class.java,
                    )
                    newProc.isAccessible = true
                    val cmd = PERMS.joinToString(" && ") { "pm grant $pkg $it" }
                    proc = newProc.invoke(null, arrayOf("sh", "-c", cmd), null, null) as java.lang.Process
                    val completed = proc!!.waitFor(SHELL_GRANT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    if (!completed) {
                        proc!!.destroyForcibly()
                        lastError = "Shizuku shell timed out after ${SHELL_GRANT_TIMEOUT_MS}ms"
                    } else {
                        val rc = proc!!.exitValue()
                        val errText = runCatching { proc!!.errorStream.bufferedReader().readText().trim() }.getOrNull()
                        if (rc != 0 && !errText.isNullOrEmpty()) lastError = errText
                    }
                }.onFailure { err ->
                    runCatching { proc?.destroyForcibly() }
                    lastError = err.cause?.message ?: err.message
                    Log.w(TAG, "Shizuku pm grant fallback failed (mtk=$mtk): $lastError")
                }
            }

            val granted = hasAllAvfPermissions(context)
            val finalError = if (granted) {
                null
            } else {
                val base = lastError ?: "Grant did not take effect"
                if (mtk) "$base (MediaTek Shizuku fallback: use adb shell pm grant)" else base
            }
            Log.i(TAG, "Shizuku AVF grant result=$granted mtk=$mtk err=$finalError")
            finish(granted, finalError)
        }
    }

    /** Fallback: sets `settings put global hidden_api_policy 1` via bounded Shizuku shell. */
    private fun applyHiddenApiPolicyViaShizuku() {
        var proc: java.lang.Process? = null
        runCatching {
            val newProc = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java,
            )
            newProc.isAccessible = true
            proc = newProc.invoke(
                null,
                arrayOf("sh", "-c", "settings put global hidden_api_policy 1"),
                null,
                null,
            ) as java.lang.Process
            if (!proc!!.waitFor(SHELL_GRANT_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                proc!!.destroyForcibly()
                Log.w(TAG, "Shizuku hidden_api_policy fallback timed out")
            } else {
                Log.i(TAG, "Shizuku hidden_api_policy fallback exit=${proc!!.exitValue()}")
            }
        }.onFailure { err ->
            runCatching { proc?.destroyForcibly() }
            Log.w(TAG, "Shizuku hidden_api_policy fallback failed: ${err.message}")
        }
    }
}
