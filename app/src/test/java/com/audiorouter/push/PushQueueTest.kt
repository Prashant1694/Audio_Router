package com.audiorouter.push

import android.app.Application
import android.content.Intent
import com.google.firebase.messaging.ServiceStarter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/**
 * The way around the flaw in Firebase's own queue (see PushService.getStartCommandIntent). It
 * looks into Firebase's insides: if this fails after an update of Firebase, check there first
 * whether the flaw is still the same.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PushQueueTest {
    private val firebase: ServiceStarter = ReflectionHelpers.callStaticMethod(ServiceStarter::class.java, "getInstance")
    private val service = Robolectric.buildService(PushService::class.java).get()

    private fun push(id: String) = Intent("test").putExtra("google.message_id", id)

    private fun id(push: Intent?) = push?.getStringExtra("google.message_id")

    /** Firebase puts a push in its queue, then asks Android to start the service. */
    private fun arrives(push: Intent) {
        firebase.startMessagingService(RuntimeEnvironment.getApplication(), push)
    }

    /** Android started the service: which push does it take? */
    private fun started(): Intent? =
        ReflectionHelpers.callInstanceMethod(service, "getStartCommandIntent", ClassParameter.from(Intent::class.java, null))

    @Test
    fun aPushLeftInTheQueueDoesntHoldUpTheNext() {
        arrives(push("a1"))
        val first = started()!!
        assertEquals("a1", id(first))
        service.handleIntent(first)
        // Android refuses to start the service: Firebase hands this one over itself, but leaves it in its queue.
        val second = push("a2")
        arrives(second)
        service.handleIntent(second)
        // The next one gets its own turn, not the one before it.
        arrives(push("a3"))
        assertEquals("a3", id(started()))
        assertNull(started())
    }

    @Test
    fun severalWaitingAreAllHandledAtOnce() {
        arrives(push("b1"))
        arrives(push("b2"))
        arrives(push("b3"))
        val first = started()!!
        assertEquals("b1", id(first))
        service.handleIntent(first) // (and the two behind it)
        for (repeated in listOf("b1", "b2", "b3")) arrives(push(repeated))
        assertNull(started())
        arrives(push("b4"))
        assertEquals("b4", id(started()))
    }
}
