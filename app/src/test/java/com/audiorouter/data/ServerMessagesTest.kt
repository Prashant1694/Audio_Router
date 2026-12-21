package com.audiorouter.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The server's call messages (see server/README.md) parse the way the call code expects. */
class ServerMessagesTest {

    @Test
    fun parsesAnAnsweredCall() {
        val view = CallView.parse(
            JSONObject(
                """
                {"callId":"abcDEF123_-abcDEF123_-xy","callerId":"caller-uid","calleeId":"callee-uid",
                 "callerName":"Asha","calleeName":"Ravi","state":"accepted","delivered":true,
                 "offer":{"sdp":"v=0 offer","rev":2},"answer":{"sdp":"v=0 answer","rev":2},
                 "endedBy":null,"createdAt":1766300000000,"ring":"sent"}
                """.trimIndent(),
            ),
        )!!
        assertEquals("abcDEF123_-abcDEF123_-xy", view.callId)
        assertEquals("caller-uid", view.callerId)
        assertEquals("callee-uid", view.calleeId)
        assertEquals("Asha", view.callerName)
        assertEquals("Ravi", view.calleeName)
        assertEquals(CallStates.ACCEPTED, view.state)
        assertTrue(view.delivered)
        assertEquals("v=0 offer", view.offerSdp)
        assertEquals(2, view.offerRev)
        assertEquals("v=0 answer", view.answerSdp)
        assertEquals(2, view.answerRev)
        assertNull(view.endedBy)
    }

    @Test
    fun nullsStayNullNotTheWordNull() {
        val view = CallView.parse(
            JSONObject(
                """
                {"callId":"abcDEF123_-abcDEF123_-xy","callerId":"a","calleeId":"b","callerName":"A",
                 "calleeName":"B","state":"ringing","delivered":false,"offer":{"sdp":"v=0","rev":1},
                 "answer":null,"endedBy":null,"createdAt":1,"ring":null}
                """.trimIndent(),
            ),
        )!!
        assertFalse(view.delivered)
        assertNull(view.answerSdp)
        assertEquals(0, view.answerRev)
        assertNull(view.endedBy)
    }

    @Test
    fun endedCallKeepsWhoEndedIt() {
        val view = CallView.parse(
            JSONObject("""{"callId":"x","callerId":"a","calleeId":"b","state":"ended","endedBy":"server"}"""),
        )!!
        assertEquals(CallStates.ENDED, view.state)
        assertEquals("server", view.endedBy)
        assertNull(view.offerSdp)
    }

    @Test
    fun rejectsACallWithoutItsParties() {
        assertNull(CallView.parse(JSONObject("""{"callId":"x","state":"ringing"}""")))
    }

    @Test
    fun callIdsLookTheWayTheServerRequires() {
        val pattern = Regex("^[A-Za-z0-9_-]{16,64}$")
        val ids = List(200) { CallSignaling.newCallId() }
        ids.forEach { assertTrue("bad call id: $it", pattern.matches(it)) }
        assertEquals("call ids repeat", ids.size, ids.toSet().size)
    }
}
