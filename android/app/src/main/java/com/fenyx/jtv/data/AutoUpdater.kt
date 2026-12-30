package com.fenyx.jtv.data

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import java.io.File

/**
 * Settings → Automatic updates (#80), Android 12 and newer: a new version is downloaded quietly and
 * installed when JTV goes to the background (Home, TV off), so a show is never cut off.
 *
 * On by default. Android installs without asking only when JTV is the installer of record. The first update
 * after a sideload therefore shows the usual pop-up; its Update button ([installNow]) asks once, and after
 * that updates are silent. With the setting off, Update opens the system installer ([AppUpdateManager.installApk]).
 */
object AutoUpdater {
    private const val TAG = "AutoUpdater"

    /** Silent installs need [PackageInstaller.SessionParams.setRequireUserAction] (API 31). */
    val supported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    /** Downloaded, waiting for JTV to go to the background. */
    @Volatile private var ready: File? = null
    /** Android asked for a confirmation while JTV was in the background: shown when it is back. */
    @Volatile private var confirm: Intent? = null
    @Volatile private var observing = false
    private lateinit var app: Context

    fun init(context: Context) {
        if (!supported || observing) return
        app = context.applicationContext
        observing = true
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStop(owner: LifecycleOwner) {
                ready?.takeIf { it.exists() }?.let { ready = null; commit(app, it, silent = true) }
            }
            override fun onStart(owner: LifecycleOwner) {
                confirm?.let { confirm = null; showConfirm(app, it) }
            }
        })
    }

    /** True when an update can install without asking: JTV installed the current version itself. */
    fun installerOfRecord(context: Context): Boolean = supported && runCatching {
        context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName == context.packageName
    }.getOrDefault(false)

    /**
     * [apk] is downloaded: installed silently next time JTV leaves the screen. Only for an
     * [installerOfRecord]; elsewhere the Update button ([installNow]) has to be used once first.
     */
    fun install(context: Context, apk: File) {
        init(context)
        ready = apk
    }

    /** Drops a downloaded update that is still waiting: the user changed between stable and beta. */
    fun forget() { ready = null; confirm = null }

    /** Installs [apk] now, after Android's question. This makes JTV the installer of record. False when it couldn't start. */
    fun installNow(context: Context, apk: File): Boolean {
        init(context)
        return commit(context, apk, silent = false)
    }

    private fun commit(context: Context, apk: File, silent: Boolean): Boolean {
        if (!supported) return false
        return try {
            val installer = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(context.packageName)
                setSize(apk.length())
                setRequireUserAction(
                    if (silent) PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED
                    else PackageInstaller.SessionParams.USER_ACTION_REQUIRED
                )
            }
            val id = installer.createSession(params)
            installer.openSession(id).use { s ->
                s.openWrite("base.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out) }
                    s.fsync(out)
                }
                val pending = PendingIntent.getBroadcast(
                    context, id, Intent(context, UpdateStatusReceiver::class.java).setPackage(context.packageName),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                s.commit(pending.intentSender)
            }
            Log.d(TAG, "Update committed (silent=$silent)")
            true
        } catch (e: Exception) {
            Log.w(TAG, "Update install failed: ${e.javaClass.simpleName}")
            false
        }
    }

    private fun showConfirm(context: Context, intent: Intent) {
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { Log.w(TAG, "Could not show the update confirmation: ${it.javaClass.simpleName}") }
    }

    /** Session results. Android asking for a confirmation: shown now if JTV is on screen, else when it is back. */
    class UpdateStatusReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
            when (status) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    @Suppress("DEPRECATION")
                    val ask = (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                               else intent.getParcelableExtra(Intent.EXTRA_INTENT)) ?: return
                    val onScreen = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                    if (onScreen) showConfirm(context, ask) else confirm = ask
                }
                PackageInstaller.STATUS_SUCCESS -> Log.d(TAG, "Update installed")
                else -> Log.w(TAG, "Update not installed: status $status ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()}")
            }
        }
    }
}
