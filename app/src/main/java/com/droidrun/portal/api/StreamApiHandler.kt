package com.droidrun.portal.api

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import com.droidrun.portal.streaming.ScreenCaptureService
import com.droidrun.portal.streaming.WebRtcManager
import com.droidrun.portal.util.NotificationHelper
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.IceCandidate
import org.webrtc.PeerConnection

class StreamApiHandler(private val context: Context) {
    companion object {
        private const val TAG = "StreamApiHandler"
    }

    fun startStream(params: JSONObject): ApiResponse {
        val width = params.optInt("width", 720).coerceIn(144, 1920)
        val height = params.optInt("height", 1280).coerceIn(256, 3840)
        val fps = params.optInt("fps", 30).coerceIn(1, 60)
        val sessionId = params.optString("sessionId")
        val waitForOffer = params.optBoolean("waitForOffer", false)
        val manager = WebRtcManager.getInstance(context)
        manager.setStreamRequestId(sessionId)
        params.optJSONArray("iceServers")?.let {
            manager.setPendingIceServers(parseIceServers(it))
        }

        if (manager.isCaptureActive()) {
            return try {
                manager.startStreamWithExistingCapture(width, height, fps, waitForOffer)
                ApiResponse.Success("reusing_capture")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to reuse active capture", e)
                ApiResponse.Error("stream_restart_failed: ${e.message}")
            }
        }

        val intent =
            Intent(context, com.droidrun.portal.ui.ScreenCaptureActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(ScreenCaptureService.EXTRA_WIDTH, width)
                putExtra(ScreenCaptureService.EXTRA_HEIGHT, height)
                putExtra(ScreenCaptureService.EXTRA_FPS, fps)
                putExtra(ScreenCaptureService.EXTRA_WAIT_FOR_OFFER, waitForOffer)
            }

        try {
            context.startActivity(intent)
            return ApiResponse.Success("prompting_user")
        } catch (e: Exception) {
            Log.w(
                TAG,
                "Failed to start ScreenCaptureActivity directly: ${e.message}. Trying notification trampoline."
            )

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val notificationPermission =
                    context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                if (notificationPermission != PackageManager.PERMISSION_GRANTED) {
                    Log.e(
                        TAG,
                        "POST_NOTIFICATIONS permission not granted, opening app notification settings"
                    )

                    try {
                        val settingsIntent =
                            Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                putExtra(
                                    android.provider.Settings.EXTRA_APP_PACKAGE,
                                    context.packageName
                                )
                            }
                        context.startActivity(settingsIntent)
                    } catch (settingsEx: Exception) {
                        Log.e(TAG, "Failed to open notification settings: ${settingsEx.message}")
                    }

                    manager.setStreamRequestId(null)
                    return ApiResponse.Error("stream_start_failed: Notification permission required. Please enable notifications and try again.")
                }
            }

            val pendingIntent = PendingIntent.getActivity(
                context,
                0,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val channelId = "stream_start_channel"
            NotificationHelper.ensureChannel(context, channelId, "Start Streaming", NotificationManager.IMPORTANCE_HIGH)
            val notificationManager = context.getSystemService(NotificationManager::class.java)

            val notification = NotificationCompat.Builder(context, channelId)
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle("Start Screen Streaming")
                .setContentText("Tap to allow cloud screen sharing")
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build()

            notificationManager.notify(3001, notification)

            return ApiResponse.Success("waiting_for_user_notification_tap")
        }
    }

    fun stopStream(graceful: Boolean = false): ApiResponse {
        if (graceful) {
            val manager = WebRtcManager.getInstance(context)
            manager.requestGracefulStop("cloud_stop")
            return ApiResponse.Success("Stop stream requested")
        }

        val intent = Intent(context, ScreenCaptureService::class.java).apply {
            action = ScreenCaptureService.ACTION_STOP_STREAM
        }
        // stopService instead of startService to avoid IllegalStateException on API 26+
        context.stopService(intent)
        return ApiResponse.Success("Stop stream requested")
    }

    fun handleWebRtcAnswer(sdp: String): ApiResponse {
        val manager = WebRtcManager.getInstance(context)
        if (!manager.isStreamActive())
            return ApiResponse.Error("No active stream")

        manager.handleAnswer(sdp)
        return ApiResponse.Success("SDP Answer processed")
    }

    fun handleWebRtcIce(candidateSdp: String, sdpMid: String, sdpMLineIndex: Int): ApiResponse {
        val manager = WebRtcManager.getInstance(context)
        if (!manager.isStreamActive())
            return ApiResponse.Error("No active stream")

        manager.handleIceCandidate(
            IceCandidate(sdpMid, sdpMLineIndex, candidateSdp)
        )
        return ApiResponse.Success("ICE Candidate processed")
    }

    fun handleWebRtcOffer(sdp: String, sessionId: String): ApiResponse {
        val manager = WebRtcManager.getInstance(context)
        if (!manager.isStreamActive())
            return ApiResponse.Error("No active stream - call stream/start first")

        manager.handleOffer(sdp, sessionId)
        return ApiResponse.Success("SDP Offer processed, answer will be sent")
    }

    private fun parseIceServers(json: JSONArray): List<PeerConnection.IceServer> {
        return (0 until json.length()).map { i ->
            val obj = json.getJSONObject(i)
            val urlsArray = obj.getJSONArray("urls")
            val urls = (0 until urlsArray.length()).map { urlsArray.getString(it) }
            if (urls.isEmpty()) {
                throw IllegalArgumentException("ICE server at index $i has empty urls array")
            }
            PeerConnection.IceServer.builder(urls)
                .setUsername(obj.optString("username", ""))
                .setPassword(obj.optString("credential", ""))
                .createIceServer()
        }
    }
}
