package com.audiorouter.call

/**
 * Asks for high-quality voice: Opus at 48 kHz full band, 64 kbps, with in-band error
 * correction for lossy mobile networks. These are receive preferences, so each phone puts them
 * in its own offer/answer and the other phone's encoder follows them.
 */
object Sdp {
    private val opusParams = linkedMapOf(
        "minptime" to "10",
        "useinbandfec" to "1",
        "usedtx" to "0",
        "stereo" to "0",
        "sprop-stereo" to "0",
        "maxplaybackrate" to "48000",
        "sprop-maxcapturerate" to "48000",
        "maxaveragebitrate" to "64000",
    )

    fun tuneOpus(sdp: String): String {
        val separator = if (sdp.contains("\r\n")) "\r\n" else "\n"
        val lines = sdp.split(separator).toMutableList()
        val payload = lines.firstNotNullOfOrNull { Regex("^a=rtpmap:(\\d+) opus/48000").find(it)?.groupValues?.get(1) }
            ?: return sdp

        val fmtpIndex = lines.indexOfFirst { it.startsWith("a=fmtp:$payload ") }
        if (fmtpIndex >= 0) {
            val existing = lines[fmtpIndex].substringAfter(' ').split(';')
                .map { it.trim() }
                .filter { it.contains('=') }
                .associate { it.substringBefore('=') to it.substringAfter('=') }
            val merged = LinkedHashMap(existing).apply { putAll(opusParams) }
            lines[fmtpIndex] = "a=fmtp:$payload " + merged.entries.joinToString(";") { "${it.key}=${it.value}" }
        } else {
            val rtpmapIndex = lines.indexOfFirst { it.startsWith("a=rtpmap:$payload ") }
            lines.add(rtpmapIndex + 1, "a=fmtp:$payload " + opusParams.entries.joinToString(";") { "${it.key}=${it.value}" })
        }
        return lines.joinToString(separator)
    }
}
