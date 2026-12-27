// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf

import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.util.Log
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import java.util.concurrent.Executors

/**
 * 1-tap AVF permission granter via Shizuku with safe fallback to ADB commands.
 * Grants MANAGE_VIRTUAL_MACHINE and USE_CUSTOM_VIRTUAL_MACHINE without a PC.
 */
object ShizukuAvfGranter {
    private const val TAG = "OpenAVF-Shizuku"
    private const val SHIZUKU_PKG = "moe.shizuku.privileged.api"
    private const val REQ_CODE = 17801
    private val PERMS = arrayOf(
        "android.permission.MANAGE_VIRTUAL_MACHINE",
        "android.permission.USE_CUSTOM_VIRTUAL_MACHINE",
    )

    enum class Status { GRANTED, READY, NEEDS_AUTH, NOT_RUNNING, NOT_INSTALLED }

    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    fun hasAllAvfPermissions(context: Context): Boolean =
        PERMS.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    fun isShizukuInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getPackageInfo(SHIZUKU_PKG, 0)
        true
    }.getOrDefault(false)

    fun isShizukuRunning(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun status(context: Context): Status {
        if (hasAllAvfPermissions(context)) return Status.GRANTED
        if (isShizukuRunning()) {
            val ok = runCatching {
                !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            }.getOrDefault(false)
            return if (ok) Status.READY else Status.NEEDS_AUTH
        }
        return if (isShizukuInstalled(context)) Status.NOT_RUNNING else Status.NOT_INSTALLED
    }

    fun requestOrGrant(context: Context, onResult: (Boolean, String?) -> Unit) {
        val appCtx = context.applicationContext
        if (hasAllAvfPermissions(appCtx)) {
            main.post { onResult(true, null) }
            return
        }
        if (!isShizukuRunning()) {
            val msg = if (isShizukuInstalled(appCtx)) "Shizuku service is not running" else "Shizuku is not installed"
            main.post { onResult(false, msg) }
            return
        }
        val authorized = runCatching {
            !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (!authorized) {
            val listener = object : Shizuku.OnRequestPermissionResultListener {
                override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                    if (requestCode != REQ_CODE) return
                    runCatching { Shizuku.removeRequestPermissionResultListener(this) }
                    if (grantResult == PackageManager.PERMISSION_GRANTED) {
                        grantNowAsync(appCtx, onResult)
                    } else {
                        main.post { onResult(false, "Shizuku access denied") }
                    }
                }
            }
            runCatching {
                Shizuku.addRequestPermissionResultListener(listener)
                Shizuku.requestPermission(REQ_CODE)
            }.onFailure { err ->
                runCatching { Shizuku.removeRequestPermissionResultListener(listener) }
                main.post { onResult(false, err.message ?: "Shizuku request failed") }
            }
            return
        }
        grantNowAsync(appCtx, onResult)
    }

    private fun grantNowAsync(context: Context, onResult: (Boolean, String?) -> Unit) {
        worker.execute {
            val pkg = context.packageName
            var lastError: String? = null

            // Primary path: IPackageManager.grantRuntimePermission via ShizukuBinderWrapper
            runCatching {
                val rawBinder = SystemServiceHelper.getSystemService("package")
                    ?: error("package service unavailable")
                val wrapped: IBinder = ShizukuBinderWrapper(rawBinder)
                val stubClass = Class.forName("android.content.pm.IPackageManager\$Stub")
                val pm = stubClass.getMethod("asInterface", IBinder::class.java).invoke(null, wrapped)
                val userId = Process.myUserHandle().hashCode()
                val grantMethod = pm.javaClass.getMethod(
                    "grantRuntimePermission",
                    String::class.java,
                    String::class.java,
                    Int::class.javaPrimitiveType,
                )
                for (perm in PERMS) {
                    grantMethod.invoke(pm, pkg, perm, userId)
                }
            }.onFailure { err ->
                lastError = err.cause?.message ?: err.message
                Log.w(TAG, "IPackageManager grant path failed: $lastError")
            }

            // Fallback path: Shizuku.newProcess("pm grant ...") via reflection
            if (!hasAllAvfPermissions(context)) {
                runCatching {
                    val newProc = Shizuku::class.java.getDeclaredMethod(
                        "newProcess",
                        Array<String>::class.java,
                        Array<String>::class.java,
                        String::class.java,
                    )
                    newProc.isAccessible = true
                    val cmd = PERMS.joinToString(" && ") { "pm grant $pkg $it" }
                    val proc = newProc.invoke(null, arrayOf("sh", "-c", cmd), null, null) as java.lang.Process
                    val rc = proc.waitFor()
                    val errText = runCatching { proc.errorStream.bufferedReader().readText().trim() }.getOrNull()
                    if (rc != 0 && !errText.isNullOrEmpty()) lastError = errText
                }.onFailure { err ->
                    lastError = err.cause?.message ?: err.message
                    Log.w(TAG, "Shizuku pm grant fallback failed: $lastError")
                }
            }

            val granted = hasAllAvfPermissions(context)
            Log.i(TAG, "Shizuku AVF grant result=$granted err=$lastError")
            main.post { onResult(granted, if (granted) null else (lastError ?: "Grant did not take effect")) }
        }
    }
}
