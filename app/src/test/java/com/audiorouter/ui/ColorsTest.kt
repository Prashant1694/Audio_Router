package com.audiorouter.ui

import com.audiorouter.ui.theme.avatarColor
import com.audiorouter.ui.theme.avatarColors
import org.junit.Assert.assertEquals
import org.junit.Test

/** People's colours on a shared map. */
class ColorsTest {
    @Test
    fun everyoneHasTheirOwn() {
        val names = listOf("Asha", "Ben", "Chandra", "Dilip", "Esha", "Farid")
        val colors = avatarColors(names)
        assertEquals("all different", names.size, colors.toSet().size)
        assertEquals("the first one keeps theirs", avatarColor("Asha"), colors[0])
        // The same name twice, and more people than colours: nobody is left without one.
        assertEquals(2, avatarColors(listOf("Asha", "Asha")).toSet().size)
        assertEquals(20, avatarColors(List(20) { "Rider $it" }).size)
    }
}
