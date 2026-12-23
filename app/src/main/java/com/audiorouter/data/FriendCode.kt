package com.audiorouter.data

/**
 * Friend codes: 8 letters and digits (no 0/O, 1/I/L, so they are easy to read out), shown as
 * "ABCD-2345". Entering someone's code makes you contacts. Same rules as the server's util.js.
 */
object FriendCode {
    const val LENGTH = 8
    private const val ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ"
    private val LINK = Regex("/add/([A-Za-z0-9 -]+)/?(?:[?#].*)?$")

    /** The plain code in [input] (typed with or without the dash or spaces, or a share link), or null. */
    fun normalize(input: String): String? {
        if (input.length > 512) return null
        val text = input.trim()
        val candidate = LINK.find(text)?.groupValues?.get(1) ?: text
        val code = candidate.uppercase().filter { it != '-' && !it.isWhitespace() }
        if (code.length != LENGTH || code.any { it !in ALPHABET }) return null
        return code
    }

    /** "ABCD2345" → "ABCD-2345". */
    fun format(code: String): String = if (code.length == LENGTH) code.substring(0, 4) + "-" + code.substring(4) else code

    /** The link to share: opens the app on phones that have it, else a page that explains. */
    fun link(serverUrl: String, code: String): String = "${serverUrl.trimEnd('/')}/add/$code"
}
