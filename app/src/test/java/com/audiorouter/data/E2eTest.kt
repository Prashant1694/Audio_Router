package com.audiorouter.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class E2eTest {
    private val alice = E2e.generate()
    private val bob = E2e.generate()
    private val alicePub = E2e.publicText(alice.public)
    private val bobPub = E2e.publicText(bob.public)

    private fun sealAtoB(text: String, context: String = "id1|msg") =
        E2e.seal(alice.private, alicePub, bobPub, "A", "B", context, text.toByteArray())

    private fun openAtB(sealed: String, context: String = "id1|msg") =
        String(E2e.open(bob.private, bobPub, alicePub, "B", "A", context, sealed))

    @Test
    fun roundTrip() {
        val sealed = sealAtoB("Reached home 🏍️")
        assertEquals("Reached home 🏍️", openAtB(sealed))
        assertEquals(E2e.keyId(bobPub), E2e.sealedFor(sealed))
        // Fresh IV each time.
        assertNotEquals(sealed, sealAtoB("Reached home 🏍️"))
    }

    @Test
    fun publicKeyIsSpkiOfTheServerShape() {
        assertEquals(122, alicePub.length) // what the server's KEY_RE expects for P-256
        assertEquals(alicePub, E2e.publicText(E2e.parsePublic(alicePub)))
        val restored = E2e.parsePrivate(E2e.privateBytes(alice.private))
        val sealed = E2e.seal(restored, alicePub, bobPub, "A", "B", "c", "x".toByteArray())
        assertEquals("x", String(E2e.open(bob.private, bobPub, alicePub, "B", "A", "c", sealed)))
    }

    @Test
    fun wrongContextDirectionOrKeyFails() {
        val sealed = sealAtoB("secret")
        // Replayed as another message.
        assertThrows(E2e.OpenError::class.java) { openAtB(sealed, context = "id2|msg") }
        // Reflected back to Alice as if Bob sent it.
        assertThrows(E2e.OpenError::class.java) {
            E2e.open(alice.private, alicePub, bobPub, "A", "B", "id1|msg", sealed)
        }
        // Someone else's key.
        val eve = E2e.generate()
        val evePub = E2e.publicText(eve.public)
        assertThrows(E2e.OpenError::class.java) {
            E2e.open(eve.private, evePub, alicePub, "B", "A", "id1|msg", sealed)
        }
        // A forger who knows Bob's public key but not Alice's private key.
        val forged = E2e.seal(eve.private, alicePub, bobPub, "A", "B", "id1|msg", "pay me".toByteArray())
        assertThrows(E2e.OpenError::class.java) { openAtB(forged) }
        // Tampered ciphertext.
        val parts = sealed.split('.').toMutableList()
        val bytes = E2e.unb64(parts[3]).also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        parts[3] = E2e.b64(bytes)
        assertThrows(E2e.OpenError::class.java) { openAtB(parts.joinToString(".")) }
        assertThrows(E2e.OpenError::class.java) { openAtB("garbage") }
    }

    @Test
    fun files() {
        val key = E2e.newFileKey()
        val data = ByteArray(100_000) { (it % 253).toByte() }
        val sealed = E2e.sealFile(key, data)
        assertEquals(data.size + 28, sealed.size)
        assertArrayEquals(data, E2e.openFile(key, sealed))
        assertThrows(E2e.OpenError::class.java) { E2e.openFile(E2e.newFileKey(), sealed) }
        sealed[40] = (sealed[40].toInt() xor 0x55).toByte()
        assertThrows(E2e.OpenError::class.java) { E2e.openFile(key, sealed) }
    }

    @Test
    fun filesInPieces() {
        val key = E2e.newFileKey()
        val pieces = List(3) { i -> ByteArray(50_000) { (it * (i + 1) % 251).toByte() } }
        val sealed = pieces.mapIndexed { i, piece -> E2e.sealPart(key, piece, i, 3) }
        sealed.forEachIndexed { i, piece -> assertArrayEquals(pieces[i], E2e.openPart(key, piece, i, 3)) }
        // Not in another place, not as part of a shorter file, not as a whole one, not with another key.
        assertThrows(E2e.OpenError::class.java) { E2e.openPart(key, sealed[0], 1, 3) }
        assertThrows(E2e.OpenError::class.java) { E2e.openPart(key, sealed[0], 0, 2) }
        assertThrows(E2e.OpenError::class.java) { E2e.openFile(key, sealed[0]) }
        assertThrows(E2e.OpenError::class.java) { E2e.openPart(E2e.newFileKey(), sealed[0], 0, 3) }
    }

    @Test
    fun safetyCodeIsTheSameOnBothPhonesAndChangesWithTheKeys() {
        val code = E2e.safetyCode(alicePub, bobPub)
        assertEquals(code, E2e.safetyCode(bobPub, alicePub))
        assertEquals(6, code.split(' ').size)
        assert(code.split(' ').all { it.length == 5 && it.all(Char::isDigit) })
        val carol = E2e.publicText(E2e.generate().public)
        assertNotEquals(code, E2e.safetyCode(alicePub, carol))
        assertEquals(E2e.keyId(alicePub), E2e.sealedBy(sealAtoB("hi")))
    }

    @Test
    fun hkdfMatchesRfc5869TestCase1() {
        val ikm = ByteArray(22) { 0x0b }
        val salt = ByteArray(13) { it.toByte() }
        val info = ByteArray(10) { (0xf0 + it).toByte() }
        val okm = E2e.hkdf(ikm, salt, info, 42)
        assertEquals(
            "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865",
            okm.joinToString("") { "%02x".format(it) },
        )
    }
}
