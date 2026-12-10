package com.lielu.githubupdater.core

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.lielu.githubupdater.UpdateError
import com.lielu.githubupdater.UpdateException
import com.lielu.githubupdater.UpdateInfo
import java.io.File
import java.security.DigestInputStream
import java.security.MessageDigest

internal class ApkInstaller(
    private val context: Context,
    private val directory: File,
) {
    fun canInstall(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    fun permissionSettingsIntent(): Intent =
        (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
        } else {
            Intent(Settings.ACTION_SECURITY_SETTINGS)
        }).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun install(apk: File, update: UpdateInfo, sha256: ByteArray, onResult: (Int, String?) -> Unit) {
        if (!canInstall()) throw UpdateException(UpdateError.InstallationNotAllowed)

        try {
            if (!apk.isFile || apk.canonicalFile.parentFile != directory.canonicalFile) {
                throw failure("Only APKs downloaded by this library can be installed")
            }
            validateArchive(apk, update)

            val installer = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setAppPackageName(context.packageName)
            params.setSize(apk.length())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }

            val sessionId = installer.createSession(params)
            var committed = false
            val intent = Intent(context, InstallResultReceiver::class.java)
                .setData(Uri.fromParts("lielugit-install", sessionId.toString(), null))
            val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val callback = PendingIntent.getBroadcast(context, sessionId, intent, mutable)
            try {
                InstallResultReceiver.watch(context, sessionId, onResult)
                installer.openSession(sessionId).use { session ->
                    val digest = MessageDigest.getInstance("SHA-256")
                    DigestInputStream(apk.inputStream(), digest).use { input ->
                        session.openWrite("base.apk", 0, apk.length()).use { output ->
                            input.copyTo(output)
                            if (!MessageDigest.isEqual(digest.digest(), sha256)) {
                                throw failure("The downloaded APK changed before installation")
                            }
                            session.fsync(output)
                        }
                    }

                    session.commit(callback.intentSender)
                    committed = true
                }
            } finally {
                if (!committed) {
                    callback.cancel()
                    InstallResultReceiver.forget(sessionId)
                    runCatching { installer.abandonSession(sessionId) }
                }
            }
        } catch (e: UpdateException) {
            throw e
        } catch (e: Exception) {
            throw UpdateException(UpdateError.InstallationError("Cannot install the update: ${e.message}", e))
        }
    }

    @Suppress("DEPRECATION")
    private fun validateArchive(apk: File, update: UpdateInfo) {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val archive = pm.getPackageArchiveInfo(apk.absolutePath, flags)
            ?: throw failure("The download is not a readable, signed APK")
        if (archive.packageName != context.packageName) {
            throw failure("The APK belongs to a different application")
        }
        val installed = pm.getPackageInfo(context.packageName, flags)
        val installedSigners = installed.currentSigners()
        if (installedSigners.isEmpty() || archive.currentSigners() != installedSigners) {
            throw failure("The APK signing certificate differs from the installed application")
        }
        val versionCode = archive.code()
        val releaseVersion = Version.parseOrNull(update.versionName)
        if (versionCode <= installed.code() || (update.versionCode != null && update.versionCode != versionCode) ||
            releaseVersion == null || Version.parseOrNull(archive.versionName) != releaseVersion
        ) {
            throw failure("The APK version does not match the newer release")
        }
    }

    @Suppress("DEPRECATION")
    private fun PackageInfo.currentSigners(): Set<android.content.pm.Signature> =
        (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) signingInfo?.apkContentsSigners else signatures)
            ?.toSet().orEmpty()

    @Suppress("DEPRECATION")
    private fun PackageInfo.code(): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) longVersionCode else versionCode.toLong()

    private fun failure(message: String): UpdateException =
        UpdateException(UpdateError.InstallationError(message))
}
