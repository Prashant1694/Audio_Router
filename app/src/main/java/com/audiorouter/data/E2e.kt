package com.audiorouter.data

import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * End-to-end encryption for messages and files: only the two phones can read them, not our
 * server (which stores them until delivered) and not anyone in between.
 *
 * Each install has a P-256 key pair. The public key is published through the server with your
 * contact entry; the private key never leaves the phone. A message from A to B is sealed with
 * AES-256-GCM under a key derived (HKDF-SHA256) from ECDH(A's private key, B's public key), with
 * the direction (A→B) in the derivation and the message id in the authenticated data, so a
 * sealed body can't be replayed as another message or in the other direction. Only A or B
 * can compute that key, so B also knows the message really came from A.
 *
 * Files are sealed with a fresh random key that travels inside the (sealed) message.
 *
 * Sealed text: "1.<recipient key id>.<sender key id>.<base64url(iv ‖ ciphertext ‖ tag)>", where a
 * key id is the first 8 bytes of SHA-256 over the public key, to spot messages sealed for an
 * older key (an app reinstall makes a new one).
 *
 * Pure JVM code (no Android APIs), so it is unit-tested on the computer.
 */
object E2e {
    private const val VERSION = "1"
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128
    private val SALT = "audio-router e2e v1".toByteArray()
    private val random = SecureRandom()

    class OpenError(message: String) : Exception(message)

    fun generate(): KeyPair = KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec("secp256r1"), random)
        generateKeyPair()
    }

    fun publicText(key: PublicKey): String = b64(key.encoded)

    fun parsePublic(text: String): PublicKey =
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(unb64(text)))

    fun privateBytes(key: PrivateKey): ByteArray = key.encoded

    fun parsePrivate(bytes: ByteArray): PrivateKey =
        KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(bytes))

    /** Short id of a public key (as published), shown nowhere; used to notice key changes. */
    fun keyId(publicText: String): String = b64(sha256(unb64(publicText)).copyOf(8))

    /** Seals [plain] from [me] to [them]. [context] is bound in, e.g. "<message id>|<kind>". */
    fun seal(
        myKey: PrivateKey,
        myPublic: String,
        theirPublic: String,
        me: String,
        them: String,
        context: String,
        plain: ByteArray,
    ): String {
        val key = pairKey(myKey, parsePublic(theirPublic), "msg:$me>$them")
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(context.toByteArray())
        val sealed = iv + cipher.doFinal(plain)
        return listOf(VERSION, keyId(theirPublic), keyId(myPublic), b64(sealed)).joinToString(".")
    }

    /**
     * Opens a body [them] sealed for [me]. Throws [OpenError] if it isn't for this key, was
     * changed on the way, or doesn't come from [theirPublic].
     */
    fun open(
        myKey: PrivateKey,
        myPublic: String,
        theirPublic: String,
        me: String,
        them: String,
        context: String,
        sealedText: String,
    ): ByteArray {
        val parts = sealedText.split('.')
        if (parts.size != 4 || parts[0] != VERSION) throw OpenError("unknown format")
        if (parts[1] != keyId(myPublic)) throw OpenError("sealed for another key of yours")
        if (parts[2] != keyId(theirPublic)) throw OpenError("sealed with a key of theirs this phone doesn't know")
        val sealed = try {
            unb64(parts[3])
        } catch (_: IllegalArgumentException) {
            throw OpenError("bad encoding")
        }
        if (sealed.size < IV_BYTES + TAG_BITS / 8) throw OpenError("too short")
        val key = pairKey(myKey, parsePublic(theirPublic), "msg:$them>$me")
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES))
            cipher.updateAAD(context.toByteArray())
            cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
        } catch (e: java.security.GeneralSecurityException) {
            throw OpenError("couldn't decrypt (${e.javaClass.simpleName})")
        }
    }

    /** The key id a sealed text was made for (recipient), or null. */
    fun sealedFor(sealedText: String): String? = sealedText.split('.').getOrNull(1)

    /** The key id of the sender's key that sealed it, or null. */
    fun sealedBy(sealedText: String): String? = sealedText.split('.').getOrNull(2)

    /**
     * A number two people can compare (side by side, or read out on a call) to check that their
     * messages really are sealed between their two phones: the same on both phones, whatever
     * the order of the keys. Six groups of five digits.
     */
    fun safetyCode(keyA: String, keyB: String): String {
        val (first, second) = listOf(keyA, keyB).sorted()
        val hash = sha256(unb64(first) + unb64(second))
        return (0 until 6).joinToString(" ") { i ->
            val n = ((hash[i * 3].toInt() and 0xff) shl 16) or ((hash[i * 3 + 1].toInt() and 0xff) shl 8) or (hash[i * 3 + 2].toInt() and 0xff)
            "%05d".format(n % 100_000)
        }
    }

    // ---------------------------------------------------------------- files

    /** A file's key: 32 random bytes, base64url, sent inside the sealed message. */
    fun newFileKey(): String = b64(ByteArray(32).also(random::nextBytes))

    fun sealFile(fileKey: String, plain: ByteArray): ByteArray = sealBytes(fileKey, plain, FILE_AAD)

    fun openFile(fileKey: String, sealed: ByteArray): ByteArray = openBytes(fileKey, sealed, FILE_AAD)

    /**
     * Piece [index] of a file sent in [count] pieces (a video). Its place is bound in, so pieces
     * can't be swapped, repeated or left out on the way.
     */
    fun sealPart(fileKey: String, plain: ByteArray, index: Int, count: Int): ByteArray =
        sealBytes(fileKey, plain, partAad(index, count))

    fun openPart(fileKey: String, sealed: ByteArray, index: Int, count: Int): ByteArray =
        openBytes(fileKey, sealed, partAad(index, count))

    // ---------------------------------------------------------------- live rides

    /**
     * Something short that's sent over and over with one key ([newFileKey]). [context] says what
     * it is and where it belongs, so it can't be passed off as something else.
     */
    fun sealLive(key: String, plain: ByteArray, context: String): String = b64(sealBytes(key, plain, liveAad(context)))

    fun openLive(key: String, sealed: String, context: String): ByteArray {
        val bytes = try {
            unb64(sealed)
        } catch (_: IllegalArgumentException) {
            throw OpenError("bad encoding")
        }
        return openBytes(key, bytes, liveAad(context))
    }

    private fun sealBytes(fileKey: String, plain: ByteArray, context: ByteArray): ByteArray {
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(unb64(fileKey), "AES"), GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(context)
        return iv + cipher.doFinal(plain)
    }

    private fun openBytes(fileKey: String, sealed: ByteArray, context: ByteArray): ByteArray {
        if (sealed.size < IV_BYTES + TAG_BITS / 8) throw OpenError("file too short")
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(unb64(fileKey), "AES"), GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES))
            cipher.updateAAD(context)
            cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
        } catch (e: java.security.GeneralSecurityException) {
            throw OpenError("couldn't decrypt the file (${e.javaClass.simpleName})")
        } catch (e: IllegalArgumentException) {
            throw OpenError("bad file key")
        }
    }

    // ---------------------------------------------------------------- helpers

    private val FILE_AAD = "audio-router file v1".toByteArray()

    private fun partAad(index: Int, count: Int): ByteArray = "audio-router file v1 part $index of $count".toByteArray()

    private fun liveAad(context: String): ByteArray = "audio-router live v1 $context".toByteArray()

    private fun pairKey(mine: PrivateKey, theirs: PublicKey, info: String): ByteArray {
        val agreement = KeyAgreement.getInstance("ECDH")
        agreement.init(mine)
        agreement.doPhase(theirs, true)
        return hkdf(agreement.generateSecret(), SALT, info.toByteArray(), 32)
    }

    /** HKDF-SHA256 (RFC 5869). */
    fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val extract = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(salt, "HmacSHA256")) }.doFinal(ikm)
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(extract, "HmacSHA256")) }
        val out = ByteArray(length)
        var previous = ByteArray(0)
        var written = 0
        var counter = 1
        while (written < length) {
            mac.update(previous)
            mac.update(info)
            mac.update(counter.toByte())
            previous = mac.doFinal()
            val n = minOf(previous.size, length - written)
            previous.copyInto(out, written, 0, n)
            written += n
            counter++
        }
        return out
    }

    private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    fun b64(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    fun unb64(text: String): ByteArray = Base64.getUrlDecoder().decode(text)
}
