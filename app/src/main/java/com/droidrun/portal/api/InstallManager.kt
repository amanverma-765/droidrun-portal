package com.droidrun.portal.api

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.net.toUri
import com.droidrun.portal.state.StateRepository
import com.droidrun.portal.autoaccept.AutoAcceptGate
import com.droidrun.portal.state.AppVisibilityTracker
import com.droidrun.portal.ui.PermissionDialogActivity
import com.droidrun.portal.util.NotificationHelper
import org.json.JSONArray
import org.json.JSONObject
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class InstallManager(
    private val getPackageManager: () -> PackageManager,
    private val stateRepo: StateRepository,
    private val context: Context,
) {
    companion object {
        private const val TAG = "InstallManager"
        const val ACTION_INSTALL_RESULT = "com.droidrun.portal.action.INSTALL_RESULT"
        const val EXTRA_INSTALL_SUCCESS = "install_success"
        const val EXTRA_INSTALL_MESSAGE = "install_message"
        const val EXTRA_INSTALL_PACKAGE = "install_package"
        private const val INSTALL_NOTIFICATION_CHANNEL_ID = "install_result_channel"
        private const val INSTALL_NOTIFICATION_ID = 4001
        private const val MAX_APK_BYTES = 2L * 1024 * 1024 * 1024
        private const val INSTALL_FREE_SPACE_MARGIN_BYTES = 200L * 1024 * 1024
        private const val INSTALL_UI_DELAY_MS = 1000L
        private const val MAX_ERROR_BODY_SIZE = 2048
    }

    private val installLock = Any()

    private fun getAvailableInternalBytes(): Long? {
        return try {
            StatFs(Environment.getDataDirectory().absolutePath).availableBytes
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read free space", e)
            null
        }
    }

    private class SizeLimitedInputStream(
        inputStream: InputStream,
        private val maxBytes: Long,
    ) : FilterInputStream(inputStream) {
        private var totalRead: Long = 0

        private fun onBytesRead(count: Int) {
            if (count <= 0) return
            totalRead += count.toLong()
            if (totalRead > maxBytes)
                throw IOException("APK exceeds max allowed size (${maxBytes} bytes)")

        }

        override fun read(): Int {
            val value = super.read()
            if (value != -1) onBytesRead(1)
            return value
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val count = super.read(b, off, len)
            if (count > 0) onBytesRead(count)
            return count
        }
    }

    /**
     * Check if install permission is granted. Returns null if granted, or ApiResponse.Error if denied.
     */
    private fun checkInstallPermission(): ApiResponse? {
        if (!context.packageManager.canRequestPackageInstalls()) {
            Log.e(TAG, "Install permission not granted (canRequestPackageInstalls = false)")
            // Show permission dialog to guide the user
            showInstallPermissionDialog()
            return ApiResponse.Error("Install permission denied. Please enable 'Install unknown apps' for Droidrun Portal in Settings.")
        }
        return null
    }

    fun installApp(
        apkStream: InputStream,
        hideOverlay: Boolean = false,
        expectedSizeBytes: Long = -1L,
    ): ApiResponse {
        return try {
            checkInstallPermission()?.let { return it }

            if (expectedSizeBytes > MAX_APK_BYTES) {
                return ApiResponse.Error("APK too large: $expectedSizeBytes bytes (max $MAX_APK_BYTES)")
            }

            if (expectedSizeBytes > 0) {
                val availableBytes = getAvailableInternalBytes()
                if (availableBytes != null) {
                    val requiredBytes = expectedSizeBytes + INSTALL_FREE_SPACE_MARGIN_BYTES
                    if (availableBytes < requiredBytes) {
                        return ApiResponse.Error(
                            "Insufficient storage: need ~$requiredBytes bytes, have $availableBytes bytes",
                        )
                    }
                }
            }

            val packageInstaller = getPackageManager().packageInstaller
            val params =
                PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            val sessionId = packageInstaller.createSession(params)
            val session = packageInstaller.openSession(sessionId)

            session.use {
                val totalBytes = writeApkToSession(it, "base_apk", apkStream, expectedSizeBytes)
                Log.i("InstallManager", "Written $totalBytes decoded bytes to install session")
                commitInstallSession(sessionId, it, hideOverlay)
            }
        } catch (e: Exception) {
            Log.e("InstallManager", "Install failed", e)
            ApiResponse.Error("Install exception: ${e.message}")
        }
    }

    private fun writeApkToSession(
        session: PackageInstaller.Session,
        entryName: String,
        apkStream: InputStream,
        expectedSizeBytes: Long,
    ): Long {
        val writeSize = if (expectedSizeBytes > 0) expectedSizeBytes else -1L
        val out = session.openWrite(entryName, 0, writeSize)
        var totalBytes = 0L
        apkStream.use { rawInput ->
            val input = SizeLimitedInputStream(rawInput, MAX_APK_BYTES)
            val buffer = ByteArray(65536)
            var c: Int
            while (input.read(buffer).also { c = it } != -1) {
                out.write(buffer, 0, c)
                totalBytes += c
            }
        }
        session.fsync(out)
        out.close()
        return totalBytes
    }

    private fun commitInstallSession(
        sessionId: Int,
        session: PackageInstaller.Session,
        hideOverlay: Boolean,
    ): ApiResponse {
        val latch = CountDownLatch(1)
        var success = false
        var errorMsg = ""
        var confirmationLaunched = false
        var installedPackageName: String? = null
        val wasOverlayVisible = stateRepo.isOverlayVisible()
        val shouldHideOverlay = hideOverlay && wasOverlayVisible
        var receiverRegistered = false

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                val status =
                    intent?.getIntExtra(
                        PackageInstaller.EXTRA_STATUS,
                        PackageInstaller.STATUS_FAILURE,
                    )
                val message = intent?.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                val packageName = intent?.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME)
                if (!packageName.isNullOrBlank()) installedPackageName = packageName

                Log.d("InstallManager", "Install Status Received: $status, Message: $message")

                if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    val confirmationIntent =
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            intent?.getParcelableExtra(
                                Intent.EXTRA_INTENT,
                                Intent::class.java,
                            )
                        } else {
                            @Suppress("DEPRECATION")
                            (intent?.getParcelableExtra(Intent.EXTRA_INTENT))
                        }

                    if (confirmationIntent == null) {
                        errorMsg = "Install confirmation intent missing"
                        latch.countDown()
                        return
                    }

                    if (!confirmationLaunched) {
                        confirmationIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        try {
                            AutoAcceptGate.armInstall()
                            context.startActivity(confirmationIntent)
                        } catch (e: Exception) {
                            errorMsg = "Failed to launch install confirmation: ${e.message}"
                            latch.countDown()
                        }
                    }
                    return
                }

                if (status == PackageInstaller.STATUS_SUCCESS) {
                    success = true
                    latch.countDown()
                    return
                }

                errorMsg = message ?: "Unknown error (Status Code: $status)"
                if (status == PackageInstaller.STATUS_FAILURE_INVALID) errorMsg += " [INVALID]"
                if (status == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE) errorMsg += " [INCOMPATIBLE]"
                if (status == PackageInstaller.STATUS_FAILURE_STORAGE) errorMsg += " [STORAGE]"
                latch.countDown()
            }
        }

        val action = "com.droidrun.portal.INSTALL_COMPLETE_${sessionId}"
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            sessionId,
            Intent(action).setPackage(context.packageName),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(
                    receiver,
                    IntentFilter(action),
                    Context.RECEIVER_NOT_EXPORTED,
                )
            } else {
                @Suppress("DEPRECATION")
                context.registerReceiver(receiver, IntentFilter(action))
            }
            receiverRegistered = true

            if (shouldHideOverlay) {
                Log.i(TAG, "Hiding overlay to prevent Tapjacking protection...")
                stateRepo.setOverlayVisible(false)
            }

            // bring the app to the foreground
            Log.i(TAG, "Bringing app to foreground for install prompt...")
            val foregroundIntent =
                Intent(context, com.droidrun.portal.ui.MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                }
            context.startActivity(foregroundIntent)

            try {
                Thread.sleep(INSTALL_UI_DELAY_MS)
            } catch (ignored: InterruptedException) {
            }

            Log.i(TAG, "Committing install session...")
            session.commit(pendingIntent.intentSender)

            val completed =
                latch.await(3, TimeUnit.MINUTES) // timeout for user interaction
            if (!completed && errorMsg.isBlank()) {
                errorMsg = "Timed out waiting for install result"
            }
        } finally {
            AutoAcceptGate.disarmInstall()
            if (receiverRegistered) {
                try {
                    context.unregisterReceiver(receiver)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to unregister install receiver", e)
                }
            }
            if (shouldHideOverlay) {
                stateRepo.setOverlayVisible(wasOverlayVisible)
            }
        }

        val packageSuffix = installedPackageName?.let { " ($it)" } ?: ""
        val response = if (success) {
            ApiResponse.Success("App installed successfully")
        } else {
            ApiResponse.Error("Install failed: $errorMsg")
        }

        val message = if (success) {
            "App installed successfully$packageSuffix"
        } else {
            "Install failed$packageSuffix: $errorMsg"
        }

        notifyInstallResult(success, message, installedPackageName)
        return response
    }

    private fun notifyInstallResult(success: Boolean, message: String, packageName: String?) {
        try {
            val intent = Intent(ACTION_INSTALL_RESULT)
                .setPackage(context.packageName)
                .putExtra(EXTRA_INSTALL_SUCCESS, success)
                .putExtra(EXTRA_INSTALL_MESSAGE, message)
                .putExtra(EXTRA_INSTALL_PACKAGE, packageName ?: "")
            context.sendBroadcast(intent)

            if (!AppVisibilityTracker.isInForeground()) {
                showInstallNotification(success, message)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to broadcast install result", e)
        }
    }

    private fun showInstallNotification(success: Boolean, message: String) {
        NotificationHelper.ensureChannel(context, INSTALL_NOTIFICATION_CHANNEL_ID, "Install Results", NotificationManager.IMPORTANCE_HIGH)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val icon = if (success) {
            android.R.drawable.stat_sys_download_done
        } else {
            android.R.drawable.stat_notify_error
        }

        val notification = NotificationCompat.Builder(context, INSTALL_NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(icon)
            .setContentTitle("App install")
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()

        nm.notify(INSTALL_NOTIFICATION_ID, notification)
    }

    private fun installSplitApksFromUrls(urls: List<String>, hideOverlay: Boolean): ApiResponse {
        val invalidUrl = urls.firstOrNull { url ->
            val scheme = url.toUri().scheme?.lowercase()
            scheme != "https" && scheme != "http"
        }
        if (invalidUrl != null) {
            val scheme = invalidUrl.toUri().scheme?.lowercase()
            return ApiResponse.Error("Unsupported URL scheme: ${scheme ?: "null"}")
        }

        val packageInstaller = getPackageManager().packageInstaller
        val params =
            PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        val sessionId = packageInstaller.createSession(params)
        val session = packageInstaller.openSession(sessionId)

        session.use {
            var totalBytes = 0L
            urls.forEachIndexed { index, urlString ->
                val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 15_000
                    readTimeout = 60_000
                    requestMethod = "GET"
                    setRequestProperty(
                        "Accept",
                        "application/vnd.android.package-archive,application/octet-stream,*/*",
                    )
                }

                try {
                    val code = connection.responseCode
                    if (code !in 200..299) {
                        val errorBody =
                            connection.errorStream?.bufferedReader()?.use { reader ->
                                val text = reader.readText()
                                if (text.length > MAX_ERROR_BODY_SIZE) text.take(
                                    MAX_ERROR_BODY_SIZE
                                ) else text
                            }
                        session.abandon()
                        return ApiResponse.Error(
                            buildString {
                                append("Download failed: HTTP $code")
                                connection.responseMessage?.let { msg ->
                                    if (msg.isNotBlank()) append(" $msg")
                                }
                                if (!errorBody.isNullOrBlank()) append(": $errorBody")
                            },
                        )
                    }

                    val contentLength = connection.contentLengthLong
                    if (contentLength > MAX_APK_BYTES) {
                        session.abandon()
                        return ApiResponse.Error(
                            "APK too large: $contentLength bytes (max $MAX_APK_BYTES)",
                        )
                    }

                    val availableBytes = getAvailableInternalBytes()
                    if (availableBytes != null) {
                        val requiredBytes = when {
                            contentLength > 0 -> contentLength + INSTALL_FREE_SPACE_MARGIN_BYTES
                            else -> INSTALL_FREE_SPACE_MARGIN_BYTES
                        }
                        if (availableBytes < requiredBytes) {
                            session.abandon()
                            return ApiResponse.Error(
                                "Insufficient storage: need ~$requiredBytes bytes, have $availableBytes bytes",
                            )
                        }
                    }

                    val entryName = "apk_${index}.apk"
                    val writtenBytes = connection.inputStream.use { stream ->
                        writeApkToSession(session, entryName, stream, contentLength)
                    }
                    totalBytes += writtenBytes
                } finally {
                    try {
                        connection.disconnect()
                    } catch (_: Exception) {
                    }
                }
            }

            Log.i("InstallManager", "Written $totalBytes decoded bytes to install session")
            return commitInstallSession(sessionId, it, hideOverlay)
        }
    }

    fun installFromUrls(urls: List<String>, hideOverlay: Boolean = false): ApiResponse {
        if (urls.isEmpty()) return ApiResponse.Error("No APK URLs provided")

        checkInstallPermission()?.let { return it }

        val results = JSONArray()
        var successCount = 0
        val uniqueUrls = urls.map { it.trim() }.filter { it.isNotEmpty() }.distinct()

        synchronized(installLock) {
            if (uniqueUrls.size > 1) {
                val installResponse = installSplitApksFromUrls(uniqueUrls, hideOverlay)
                val success = installResponse is ApiResponse.Success
                val message = when (installResponse) {
                    is ApiResponse.Success -> installResponse.data.toString()
                    is ApiResponse.Error -> installResponse.message
                    else -> "Unexpected install response: ${installResponse.javaClass.simpleName}"
                }

                for (urlString in uniqueUrls) {
                    val result = JSONObject().apply { put("url", urlString) }
                    if (success) {
                        successCount += 1
                        result.put("success", true)
                        result.put("message", message)
                    } else {
                        result.put("success", false)
                        result.put("error", message)
                    }
                    results.put(result)
                }
            } else {
                for (urlString in uniqueUrls) {
                    val result = JSONObject().apply { put("url", urlString) }

                    try {
                        val uri = urlString.toUri()
                        val scheme = uri.scheme?.lowercase()
                        if (scheme != "https" && scheme != "http") {
                            result.put("success", false)
                            result.put("error", "Unsupported URL scheme: ${scheme ?: "null"}")
                            results.put(result)
                            continue
                        }

                        val connection =
                            (URL(urlString).openConnection() as HttpURLConnection).apply {
                                instanceFollowRedirects = true
                                connectTimeout = 15_000
                                readTimeout = 60_000
                                requestMethod = "GET"
                                setRequestProperty(
                                    "Accept",
                                    "application/vnd.android.package-archive,application/octet-stream,*/*",
                                )
                            }

                        try {
                            val code = connection.responseCode
                            if (code !in 200..299) {
                                val errorBody =
                                    connection.errorStream?.bufferedReader()?.use { reader ->
                                        val text = reader.readText()
                                        if (text.length > MAX_ERROR_BODY_SIZE) text.take(
                                            MAX_ERROR_BODY_SIZE
                                        ) else text
                                    }
                                result.put("success", false)
                                result.put(
                                    "error",
                                    buildString {
                                        append("Download failed: HTTP $code")
                                        connection.responseMessage?.let { msg ->
                                            if (msg.isNotBlank()) append(" $msg")
                                        }
                                        if (!errorBody.isNullOrBlank()) append(": $errorBody")
                                    },
                                )
                                results.put(result)
                                continue
                            }

                            val contentLength = connection.contentLengthLong

                            if (contentLength > MAX_APK_BYTES) {
                                result.put("success", false)
                                result.put(
                                    "error",
                                    "APK too large: $contentLength bytes (max $MAX_APK_BYTES)",
                                )
                                results.put(result)
                                continue
                            }

                            val availableBytes = getAvailableInternalBytes()
                            if (availableBytes != null) {
                                val requiredBytes = when {
                                    contentLength > 0 -> contentLength + INSTALL_FREE_SPACE_MARGIN_BYTES
                                    else -> INSTALL_FREE_SPACE_MARGIN_BYTES
                                }
                                if (availableBytes < requiredBytes) {
                                    result.put("success", false)
                                    result.put(
                                        "error",
                                        "Insufficient storage: need ~$requiredBytes bytes, have $availableBytes bytes",
                                    )
                                    results.put(result)
                                    continue
                                }
                            }

                            val installResponse =
                                connection.inputStream.use { stream ->
                                    installApp(
                                        stream,
                                        hideOverlay,
                                        expectedSizeBytes = contentLength
                                    )
                                }

                            when (installResponse) {
                                is ApiResponse.Success -> {
                                    successCount += 1
                                    result.put("success", true)
                                    result.put("message", installResponse.data.toString())
                                }

                                is ApiResponse.Error -> {
                                    result.put("success", false)
                                    result.put("error", installResponse.message)
                                }

                                else -> {
                                    result.put("success", false)
                                    result.put(
                                        "error",
                                        "Unexpected install response: ${installResponse.javaClass.simpleName}",
                                    )
                                }
                            }
                        } finally {
                            try {
                                connection.disconnect()
                            } catch (_: Exception) {
                            }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Install from URL failed: $urlString", e)
                        result.put("success", false)
                        result.put("error", e.message ?: "Install from URL failed")
                    }

                    results.put(result)
                }
            }
        }

        val summary = JSONObject().apply {
            put("overallSuccess", successCount == uniqueUrls.size)
            put("successCount", successCount)
            put("failureCount", uniqueUrls.size - successCount)
            put("results", results)
        }

        return ApiResponse.RawObject(summary)
    }

    /**
     * Shows a dialog prompting the user to enable "Install unknown apps" permission.
     */
    private fun showInstallPermissionDialog() {
        try {
            val intent = PermissionDialogActivity.createInstallPermissionIntent(context)
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to show install permission dialog", e)
        }
    }
}
