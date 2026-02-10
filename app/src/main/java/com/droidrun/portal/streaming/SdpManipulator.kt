package com.droidrun.portal.streaming

/**
 * Pure utility functions for manipulating SDP (Session Description Protocol) strings
 * to prefer or force H264 codec in WebRTC negotiations.
 */
object SdpManipulator {

    /**
     * Reorders the m=video line to prefer H264 payloads (and associated RTX payloads)
     * while keeping all other codecs available as fallback.
     *
     * @return Modified SDP with H264 preferred, or original SDP if no changes needed.
     */
    fun preferH264(sdp: String): String {
        val lines = sdp.split("\r\n").toMutableList()
        val mLineIndex = lines.indexOfFirst { it.startsWith("m=video ") }
        if (mLineIndex == -1) return sdp

        val h264Payloads = mutableSetOf<String>()
        val rtxAptMap = mutableMapOf<String, String>()

        val rtpmapRegex = Regex("^a=rtpmap:(\\d+) ([a-zA-Z0-9-]+)/\\d+.*")
        val fmtpRegex = Regex("^a=fmtp:(\\d+) apt=(\\d+).*")

        for (line in lines) {
            val rtpmapMatch = rtpmapRegex.find(line)
            if (rtpmapMatch != null) {
                val payload = rtpmapMatch.groupValues[1]
                val codec = rtpmapMatch.groupValues[2]
                if (codec.equals("H264", ignoreCase = true)) {
                    h264Payloads.add(payload)
                }
            } else {
                val fmtpMatch = fmtpRegex.find(line)
                if (fmtpMatch != null) {
                    val payload = fmtpMatch.groupValues[1]
                    val apt = fmtpMatch.groupValues[2]
                    rtxAptMap[payload] = apt
                }
            }
        }

        if (h264Payloads.isEmpty()) return sdp

        val rtxPayloads = rtxAptMap.filter { it.value in h264Payloads }.keys
        val parts = lines[mLineIndex].split(" ").filter { it.isNotBlank() }
        if (parts.size <= 3) return sdp

        val header = parts.take(3)
        val payloads = parts.drop(3)

        val preferred = payloads.filter { it in h264Payloads || it in rtxPayloads }
        if (preferred.isEmpty()) return sdp

        val remaining = payloads.filter { it !in h264Payloads && it !in rtxPayloads }
        val newLine = (header + preferred + remaining).joinToString(" ")

        if (newLine == lines[mLineIndex]) return sdp

        lines[mLineIndex] = newLine

        return lines.joinToString("\r\n")
    }

    /**
     * Removes all non-H264 video codecs from the SDP, keeping only H264 payloads
     * and their associated RTX payloads. Also strips unrelated rtpmap/fmtp/rtcp-fb lines.
     *
     * @return Modified SDP with only H264, or null if H264 is not available.
     */
    fun forceH264(sdp: String): String? {
        val lines = sdp.split("\r\n").toMutableList()
        val mLineIndex = lines.indexOfFirst { it.startsWith("m=video ") }
        if (mLineIndex == -1) return null

        val rtpmapRegex = Regex("^a=rtpmap:(\\d+) ([a-zA-Z0-9-]+)/\\d+.*")
        val fmtpRegex = Regex("^a=fmtp:(\\d+) .*")
        val rtcpFbRegex = Regex("^a=rtcp-fb:(\\d+) .*")
        val aptRegex = Regex("\\bapt=(\\d+)\\b")

        val h264Payloads = mutableSetOf<String>()
        val rtxAptMap = mutableMapOf<String, String>()

        for (line in lines) {
            val rtpmapMatch = rtpmapRegex.find(line)
            if (rtpmapMatch != null) {
                val payload = rtpmapMatch.groupValues[1]
                val codec = rtpmapMatch.groupValues[2]
                if (codec.equals("H264", ignoreCase = true)) {
                    h264Payloads.add(payload)
                }
                continue
            }

            val fmtpMatch = fmtpRegex.find(line)
            if (fmtpMatch != null) {
                val payload = fmtpMatch.groupValues[1]
                val aptMatch = aptRegex.find(line)
                if (aptMatch != null) {
                    rtxAptMap[payload] = aptMatch.groupValues[1]
                }
            }
        }

        if (h264Payloads.isEmpty()) return null

        val rtxPayloads = rtxAptMap.filter { it.value in h264Payloads }.keys
        val allowed = (h264Payloads + rtxPayloads).toSet()

        val parts = lines[mLineIndex].split(" ").filter { it.isNotBlank() }
        if (parts.size <= 3) return null
        val header = parts.take(3)
        val payloads = parts.drop(3)
        val filteredPayloads = payloads.filter { it in allowed }
        if (filteredPayloads.isEmpty()) return null
        lines[mLineIndex] = (header + filteredPayloads).joinToString(" ")

        val filteredLines =
            lines.filter { line ->
                val rtpmapMatch = rtpmapRegex.find(line)
                if (rtpmapMatch != null) {
                    return@filter allowed.contains(rtpmapMatch.groupValues[1])
                }
                val fmtpMatch = fmtpRegex.find(line)
                if (fmtpMatch != null) {
                    return@filter allowed.contains(fmtpMatch.groupValues[1])
                }
                val rtcpFbMatch = rtcpFbRegex.find(line)
                if (rtcpFbMatch != null) {
                    return@filter allowed.contains(rtcpFbMatch.groupValues[1])
                }
                true
            }

        return filteredLines.joinToString("\r\n")
    }
}
