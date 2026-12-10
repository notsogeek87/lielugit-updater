package com.lielu.githubupdater.core

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Bundle
import java.util.concurrent.ConcurrentHashMap

/** Receives status only through the session owner's explicit PendingIntent. */
internal class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val sessionId = intent.data?.schemeSpecificPart?.toIntOrNull() ?: return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirmation = intent.confirmation()
            if (confirmation == null) {
                finish(sessionId, PackageInstaller.STATUS_FAILURE, "Android did not supply a confirmation screen")
                abandon(context, sessionId)
                return
            }
            val app = context.applicationContext as Application
            val session = sessions.computeIfAbsentCompat(app, sessionId)
            session.confirm(confirmation) {
                finish(sessionId, PackageInstaller.STATUS_FAILURE, "Cannot open the Android confirmation screen")
                abandon(context, sessionId)
            }
        } else {
            finish(sessionId, status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
        }
    }

    @Suppress("DEPRECATION")
    private fun Intent.confirmation(): Intent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        } else {
            getParcelableExtra(Intent.EXTRA_INTENT)
        }

    private fun abandon(context: Context, sessionId: Int) {
        runCatching { context.packageManager.packageInstaller.abandonSession(sessionId) }
    }

    private class Session(
        private val application: Application,
        val result: (Int, String?) -> Unit,
        initiallyForeground: Boolean,
    ) : Application.ActivityLifecycleCallbacks {
        private var pending: (() -> Unit)? = null
        private var confirmationLaunched = false
        private var foreground = initiallyForeground

        init {
            application.registerActivityLifecycleCallbacks(this)
        }

        fun confirm(intent: Intent, onFailure: () -> Unit) {
            if (confirmationLaunched || pending != null) return
            pending = {
                try {
                    application.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    confirmationLaunched = true
                } catch (_: RuntimeException) {
                    onFailure()
                }
            }
            if (foreground) launchPending()
        }

        private fun launchPending() {
            val launch = pending ?: return
            pending = null
            launch()
        }

        override fun onActivityResumed(activity: Activity) {
            foreground = true
            launchPending()
        }
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) {
            foreground = false
        }
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit

        fun close() {
            application.unregisterActivityLifecycleCallbacks(this)
        }
    }

    companion object {
        private val sessions = ConcurrentHashMap<Int, Session>()

        fun watch(context: Context, id: Int, result: (Int, String?) -> Unit) {
            val process = ActivityManager.RunningAppProcessInfo()
            ActivityManager.getMyMemoryState(process)
            val foreground = process.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
            sessions[id] = Session(context.applicationContext as Application, result, foreground)
        }

        fun forget(id: Int) {
            sessions.remove(id)?.close()
        }

        private fun finish(id: Int, status: Int, message: String?) {
            sessions.remove(id)?.let {
                it.close()
                it.result(status, message)
            }
        }

        private fun ConcurrentHashMap<Int, Session>.computeIfAbsentCompat(app: Application, id: Int): Session {
            get(id)?.let { return it }
            val newSession = Session(app, { _, _ -> }, false)
            val existing = putIfAbsent(id, newSession)
            if (existing != null) newSession.close()
            return existing ?: newSession
        }
    }
}
