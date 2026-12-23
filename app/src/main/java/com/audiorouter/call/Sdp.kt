package com.audiorouter.call

/**
 * Asks for high-quality voice: Opus at 48 kHz full band, 64 kbps, with in-band error
 * correction for lossy mobile networks. These are receive preferences, so each phone puts them
 * in its own offer/answer and the other phone's encoder follows them.
 *
 * "Use less data" asks for 16 kbps, 40 ms packets and no packets during silence instead, and
 * caps what this phone sends the same way by editing the other phone's offer/answer before
 * WebRTC reads it ([limitSending]): so it saves data both ways even when only one phone has it on.
 */
object Sdp {
    /** Opus's bitrate with "Use less data". Still clear speech, a bit less full than 64 kbps. */
    const val LOW_BITRATE = 16_000

    /**
     * Packet length with "Use less data". Each packet carries about 50 bytes of headers, which
     * at the usual 20 ms costs about as much as the voice itself at 16 kbps; 40 ms halves it,
     * for 20 ms more delay.
     */
    const val LOW_PTIME = 40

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

    private val lowDataParams = mapOf(
        "maxaveragebitrate" to "$LOW_BITRATE",
        // Silence isn't sent (a small packet now and then instead): most of a call is one person listening.
        "usedtx" to "1",
    )

    /** For this phone's own offer/answer: what it would like to receive. */
    fun tuneOpus(sdp: String, lowData: Boolean = false): String =
        editOpus(sdp, ptime = { if (lowData) LOW_PTIME else it }) { if (lowData) opusParams + lowDataParams else opusParams }

    /**
     * For the other phone's offer/answer, with "Use less data" on: what this phone sends never
     * goes above [LOW_BITRATE], whatever the other phone asked for.
     */
    fun limitSending(sdp: String): String = editOpus(sdp, ptime = { maxOf(it ?: 0, LOW_PTIME) }) { existing ->
        val asked = existing["maxaveragebitrate"]?.toIntOrNull() ?: LOW_BITRATE
        mapOf("maxaveragebitrate" to minOf(asked, LOW_BITRATE).toString(), "usedtx" to "1")
    }

    /**
     * Rewrites Opus's fmtp line with [params] (given the existing ones) and sets the audio
     * section's packet length to what [ptime] returns for the current one (null: no a=ptime line).
     */
    private fun editOpus(sdp: String, ptime: (Int?) -> Int?, params: (Map<String, String>) -> Map<String, String>): String {
        val separator = if (sdp.contains("\r\n")) "\r\n" else "\n"
        val lines = sdp.split(separator).toMutableList()
        val payload = lines.firstNotNullOfOrNull { Regex("^a=rtpmap:(\\d+) opus/48000").find(it)?.groupValues?.get(1) }
            ?: return sdp

        val fmtpIndex = lines.indexOfFirst { it.startsWith("a=fmtp:$payload ") }
        val existing = if (fmtpIndex < 0) {
            emptyMap()
        } else {
            lines[fmtpIndex].substringAfter(' ').split(';')
                .map { it.trim() }
                .filter { it.contains('=') }
                .associate { it.substringBefore('=') to it.substringAfter('=') }
        }
        val merged = LinkedHashMap(existing).apply { putAll(params(existing)) }
        val fmtp = "a=fmtp:$payload " + merged.entries.joinToString(";") { "${it.key}=${it.value}" }
        val at = if (fmtpIndex >= 0) {
            lines[fmtpIndex] = fmtp
            fmtpIndex
        } else {
            val rtpmapIndex = lines.indexOfFirst { it.startsWith("a=rtpmap:$payload ") }
            lines.add(rtpmapIndex + 1, fmtp)
            rtpmapIndex + 1
        }

        // The packet length belongs to the audio section: from its m= line to the next one.
        val start = (at downTo 0).firstOrNull { lines[it].startsWith("m=") } ?: 0
        val end = (at + 1 until lines.size).firstOrNull { lines[it].startsWith("m=") } ?: lines.size
        val ptimeIndex = (start until end).firstOrNull { lines[it].startsWith("a=ptime:") }
        val current = ptimeIndex?.let { lines[it].substringAfter(':').trim().toIntOrNull() }
        val wanted = ptime(current)
        when {
            wanted == current -> Unit
            ptimeIndex != null && wanted == null -> lines.removeAt(ptimeIndex)
            ptimeIndex != null -> lines[ptimeIndex] = "a=ptime:$wanted"
            wanted != null -> lines.add(at + 1, "a=ptime:$wanted")
        }
        return lines.joinToString(separator)
    }
}
