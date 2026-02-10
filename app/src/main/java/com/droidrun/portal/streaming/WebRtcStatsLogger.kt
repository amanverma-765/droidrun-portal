package com.droidrun.portal.streaming

import android.os.Handler
import android.util.Log
import org.webrtc.PeerConnection
import org.webrtc.RTCStatsReport
import java.util.Locale

/**
 * Handles periodic WebRTC stats collection and logging.
 * Extracted from WebRtcManager to reduce class size.
 */
class WebRtcStatsLogger(private val statsHandler: Handler) {

    companion object {
        private const val TAG = "WebRtcManager"
        private const val STATS_INTERVAL_MS = 5000L
    }

    private var statsRunnable: Runnable? = null
    private var lastStatsBytesSent: Long? = null
    private var lastStatsTimestampMs: Long? = null

    /**
     * Start periodic stats logging.
     * @param getActiveConnection Returns the current PeerConnection if the stream is active, or null if stale.
     */
    fun startStatsLogging(getActiveConnection: () -> PeerConnection?) {
        stopStatsLogging()
        lastStatsBytesSent = null
        lastStatsTimestampMs = null
        val runnable =
            object : Runnable {
                override fun run() {
                    val connection = getActiveConnection() ?: return
                    connection.getStats { report ->
                        if (getActiveConnection() == null) return@getStats
                        logStats(report)
                        statsHandler.postDelayed(this, STATS_INTERVAL_MS)
                    }
                }
            }
        statsRunnable = runnable
        statsHandler.postDelayed(runnable, STATS_INTERVAL_MS)
    }

    fun stopStatsLogging() {
        statsRunnable?.let { statsHandler.removeCallbacks(it) }
        statsRunnable = null
        lastStatsBytesSent = null
        lastStatsTimestampMs = null
    }

    private fun logStats(report: RTCStatsReport) {
        val statsMap = report.statsMap
        val outboundVideo =
            statsMap.values.firstOrNull { stats ->
                stats.type == "outbound-rtp" &&
                        !getBooleanMember(stats.members, "isRemote", false) &&
                        isVideoStats(stats.members)
            }
                ?: return

        val members = outboundVideo.members
        val bytesSent = getLongMember(members, "bytesSent")
        val framesSent =
            getLongMember(members, "framesSent") ?: getLongMember(members, "framesEncoded")
        val framesDropped = getLongMember(members, "framesDropped")
        val fps = getDoubleMember(members, "framesPerSecond")
        val width = getLongMember(members, "frameWidth")
        val height = getLongMember(members, "frameHeight")
        val qualityReason = members["qualityLimitationReason"] as? String
        val codecId = members["codecId"] as? String
        val codecMime = codecId?.let { statsMap[it]?.members?.get("mimeType") as? String }

        val timestampMs = (outboundVideo.timestampUs / 1000.0).toLong()
        val bitrateKbps =
            if (bytesSent != null && lastStatsBytesSent != null && lastStatsTimestampMs != null
            ) {
                val deltaBytes = bytesSent - lastStatsBytesSent!!
                val deltaMs = timestampMs - lastStatsTimestampMs!!
                if (deltaMs > 0 && deltaBytes >= 0) {
                    ((deltaBytes * 8.0) / deltaMs).toInt()
                } else {
                    null
                }
            } else {
                null
            }
        lastStatsBytesSent = bytesSent
        lastStatsTimestampMs = timestampMs

        val candidatePair =
            statsMap.values.firstOrNull { stats ->
                stats.type == "candidate-pair" &&
                        getStringMember(stats.members, "state") == "succeeded" &&
                        getBooleanMember(stats.members, "nominated", false)
            }
        val rttMs =
            candidatePair
                ?.let { getDoubleMember(it.members, "currentRoundTripTime") }
                ?.times(1000.0)
        val availableOutKbps =
            candidatePair
                ?.let { getDoubleMember(it.members, "availableOutgoingBitrate") }
                ?.div(1000.0)

        val parts = ArrayList<String>(8)
        codecMime?.let { parts.add("codec=$it") }
        bitrateKbps?.let { parts.add("send=${it}kbps") }
        if (width != null && height != null) {
            parts.add("res=${width}x$height")
        }
        fps?.let { parts.add("fps=${String.format(Locale.US, "%.1f", it)}") }
        framesSent?.let { parts.add("sent=$it") }
        framesDropped?.let { parts.add("dropped=$it") }
        rttMs?.let { parts.add("rtt=${String.format(Locale.US, "%.0f", it)}ms") }
        availableOutKbps?.let { parts.add("avail=${String.format(Locale.US, "%.0f", it)}kbps") }
        qualityReason?.let { parts.add("qlim=$it") }

        if (parts.isNotEmpty()) {
            Log.d(TAG, "Stats: ${parts.joinToString(" | ")}")
        }
    }

    private fun isVideoStats(members: Map<String, Any>): Boolean {
        val kind = (members["kind"] ?: members["mediaType"]) as? String
        return kind == "video"
    }

    private fun getStringMember(members: Map<String, Any>, key: String): String? {
        return members[key] as? String
    }

    private fun getBooleanMember(
        members: Map<String, Any>,
        key: String,
        default: Boolean
    ): Boolean {
        return when (val value = members[key]) {
            is Boolean -> value
            is String -> value.toBooleanStrictOrNull() ?: default
            else -> default
        }
    }

    private fun getLongMember(members: Map<String, Any>, key: String): Long? {
        return when (val value = members[key]) {
            is Number -> value.toLong()
            is String -> value.toLongOrNull()
            else -> null
        }
    }

    private fun getDoubleMember(members: Map<String, Any>, key: String): Double? {
        return when (val value = members[key]) {
            is Number -> value.toDouble()
            is String -> value.toDoubleOrNull()
            else -> null
        }
    }
}
