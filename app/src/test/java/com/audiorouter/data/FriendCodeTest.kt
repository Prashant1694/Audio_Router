package com.audiorouter.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FriendCodeTest {
    @Test
    fun acceptsTheWaysPeopleTypeOrShareACode() {
        assertEquals("ABCD2345", FriendCode.normalize("ABCD2345"))
        assertEquals("ABCD2345", FriendCode.normalize("abcd-2345"))
        assertEquals("ABCD2345", FriendCode.normalize("  abcd 2345 "))
        assertEquals("ABCD2345", FriendCode.normalize("https://audio-router.example.workers.dev/add/ABCD2345"))
        assertEquals("ABCD2345", FriendCode.normalize("https://x.dev/add/abcd-2345/?from=share#top"))
        assertEquals("ABCD2345", FriendCode.normalize("audiorouter://add/ABCD2345"))
        assertEquals("ABCD2345", FriendCode.normalize("Add me on Audio Router: https://x.dev/add/ABCD2345"))
    }

    @Test
    fun rejectsWhatIsntACode() {
        assertNull(FriendCode.normalize(""))
        assertNull(FriendCode.normalize("ABCD234")) // too short
        assertNull(FriendCode.normalize("ABCD23456")) // too long
        assertNull(FriendCode.normalize("ABCD0OIL")) // 0, O, I, L are never used
        assertNull(FriendCode.normalize("ABCD-1234"))
        assertNull(FriendCode.normalize("https://x.dev/people/ABCD2345"))
        assertNull(FriendCode.normalize("A".repeat(600)))
    }

    @Test
    fun formatsWithADash() {
        assertEquals("ABCD-2345", FriendCode.format("ABCD2345"))
        assertEquals("https://x.dev/add/ABCD2345", FriendCode.link("https://x.dev/", "ABCD2345"))
    }
}
