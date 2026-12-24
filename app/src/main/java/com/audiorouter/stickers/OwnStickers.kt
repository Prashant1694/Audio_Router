package com.audiorouter.stickers

/**
 * The app's own pack, drawn for it (see OwnStickerArt in the tests, which makes the files in
 * assets/stickers). Every phone with the app has it, so sending one sends only its name.
 */
object OwnStickers {
    /** [words]: what it says, read aloud on a ride and shown in notifications. */
    data class Entry(val name: String, val emoji: String, val words: String)

    const val PACK = "own"
    const val TITLE = "On the road"
    /** Raise it when a picture changes: phones then take over the new ones. */
    const val VERSION = 1

    val all = listOf(
        Entry("hello", "👋", "Hello!"),
        Entry("way", "🏍️", "On my way"),
        Entry("reached", "🏁", "Reached!"),
        Entry("ok", "👍", "OK!"),
        Entry("lol", "😂", "Hahaha!"),
        Entry("love", "😍", "Love it!"),
        Entry("thanks", "🙏", "Thank you"),
        Entry("sorry", "🥺", "Sorry!"),
        Entry("where", "📍", "Where are you?"),
        Entry("minutes", "⏱️", "5 minutes!"),
        Entry("traffic", "🚦", "Traffic!"),
        Entry("chai", "☕", "Chai?"),
        Entry("fuel", "⛽", "Fuel stop"),
        Entry("flat", "🛞", "Flat tyre!"),
        Entry("rain", "🌧️", "It's raining"),
        Entry("call", "📞", "Call me"),
        Entry("safe", "🛡️", "Ride safe"),
        Entry("ride", "🤩", "Let's ride!"),
        Entry("morning", "☀️", "Good morning"),
        Entry("night", "🌙", "Good night"),
    )

    fun emoji(name: String): String? = all.firstOrNull { it.name == name }?.emoji

    fun words(name: String): String? = all.firstOrNull { it.name == name }?.words
}
