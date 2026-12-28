package com.morgan.minimallauncher

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPrivateKeySpec
import java.security.spec.ECPublicKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The two small formats doorbell alerts arrive in: Google's compact message format (protocol buffers), and the web's
 * locked push messages ("aesgcm", draft-ietf-webpush-encryption-03). Plain Java only, so it can be tested on its own.
 * How the pieces fit follows push-receiver by Matthieu Lemoine and contributors (MIT licence).
 */
object PushCodec {

    /** Writes a message, field by field. */
    class Out {
        private val b = ByteArrayOutputStream()
        fun bytes(): ByteArray = b.toByteArray()
        private fun raw(v: Long) { var x = v; while (x and 0x7FL.inv() != 0L) { b.write(((x and 0x7F) or 0x80).toInt()); x = x ushr 7 }; b.write(x.toInt()) }
        fun int(field: Int, v: Long) = apply { raw((field shl 3).toLong()); raw(v) }
        fun bool(field: Int, v: Boolean) = int(field, if (v) 1 else 0)
        fun fixed64(field: Int, v: Long) = apply { raw((field shl 3 or 1).toLong()); for (i in 0..7) b.write((v ushr (8 * i)).toInt() and 0xFF) }
        fun data(field: Int, v: ByteArray) = apply { raw((field shl 3 or 2).toLong()); raw(v.size.toLong()); b.write(v, 0, v.size) }
        fun text(field: Int, v: String) = data(field, v.toByteArray())
        fun sub(field: Int, build: Out.() -> Unit) = data(field, Out().apply(build).bytes())
        /** The message with its length in front, as sent down the line. */
        fun withLength(): ByteArray { val body = bytes(); return Out().apply { raw(body.size.toLong()) }.bytes() + body }
    }

    /** One field that was read: a number, or bytes. */
    class Field(val number: Int, val value: Long, val bytes: ByteArray) { val text get() = String(bytes) }

    fun read(b: ByteArray): List<Field> {
        val out = ArrayList<Field>(); var at = 0
        fun varint(): Long {
            var r = 0L; var shift = 0
            while (true) { val x = b[at++].toInt(); r = r or ((x and 0x7F).toLong() shl shift); if (x and 0x80 == 0) return r; shift += 7; require(shift < 70) { "number too long" } }
        }
        fun fixed(n: Int): Long { var r = 0L; for (i in 0 until n) r = r or ((b[at + i].toLong() and 0xFF) shl (8 * i)); at += n; return r }
        while (at < b.size) {
            val tag = varint().toInt(); val n = tag ushr 3
            when (tag and 7) {
                0 -> out += Field(n, varint(), EMPTY)
                1 -> out += Field(n, fixed(8), EMPTY)
                2 -> { val len = varint().toInt(); require(len >= 0 && at + len <= b.size) { "cut short" }; out += Field(n, 0, b.copyOfRange(at, at + len)); at += len }
                5 -> out += Field(n, fixed(4), EMPTY)
                else -> throw IllegalArgumentException("unknown field type")
            }
        }
        return out
    }
    private val EMPTY = ByteArray(0)

    // ---------- Locked messages ----------

    /** This TV's own lock: only it can open what's sent to [pub]. */
    class Keys(val priv: ByteArray, val pub: ByteArray, val auth: ByteArray)

    private val curve: ECParameterSpec by lazy { AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }.getParameterSpec(ECParameterSpec::class.java) }
    private fun fit(n: BigInteger): ByteArray { val a = n.toByteArray(); return if (a.size >= 32) a.copyOfRange(a.size - 32, a.size) else ByteArray(32 - a.size) + a }

    fun newKeys(): Keys {
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val w = (pair.public as ECPublicKey).w
        return Keys(fit((pair.private as ECPrivateKey).s), byteArrayOf(4) + fit(w.affineX) + fit(w.affineY), ByteArray(16).also { java.security.SecureRandom().nextBytes(it) })
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }
    private fun expand(prk: ByteArray, info: ByteArray, len: Int) = hmac(prk, info + 1.toByte()).copyOf(len)          // never more than 32 here
    private fun info(name: String, more: ByteArray = EMPTY) = "Content-Encoding: $name\u0000".toByteArray() + more
    private fun sized(b: ByteArray) = byteArrayOf((b.size shr 8).toByte(), b.size.toByte()) + b

    /** What only the holders of these two locks can work out. */
    private fun secret(keys: Keys, sender: ByteArray): ByteArray {
        require(sender.size == 65 && sender[0] == 4.toByte()) { "odd sender key" }
        val kf = KeyFactory.getInstance("EC")
        val theirs = kf.generatePublic(ECPublicKeySpec(ECPoint(BigInteger(1, sender.copyOfRange(1, 33)), BigInteger(1, sender.copyOfRange(33, 65))), curve))
        val mine = kf.generatePrivate(ECPrivateKeySpec(BigInteger(1, keys.priv), curve))
        return KeyAgreement.getInstance("ECDH").run { init(mine); doPhase(theirs, true); generateSecret() }
    }

    /** One key for a whole conversation with [sender], for [seal] and [unseal]. */
    fun sharedKey(keys: Keys, sender: ByteArray, salt: ByteArray, label: String): ByteArray =
        expand(hmac(salt, secret(keys, sender)), label.toByteArray() + keys.pub + sender, 32)

    /** Locks [plain]; [place] (who and which message) has to match when it's opened. The first 12 bytes are the nonce. */
    fun seal(key: ByteArray, plain: ByteArray, place: String, nonce: ByteArray = ByteArray(12).also { java.security.SecureRandom().nextBytes(it) }): ByteArray =
        nonce + Cipher.getInstance("AES/GCM/NoPadding").run { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce)); updateAAD(place.toByteArray()); doFinal(plain) }

    fun unseal(key: ByteArray, locked: ByteArray, place: String): ByteArray {
        require(locked.size >= 28) { "too short" }
        return Cipher.getInstance("AES/GCM/NoPadding").run { init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, locked, 0, 12)); updateAAD(place.toByteArray()); doFinal(locked, 12, locked.size - 12) }
    }

    /** Opens a locked message. [sender] is their public key (65 bytes); throws if it wasn't meant for these keys. */
    fun open(raw: ByteArray, keys: Keys, sender: ByteArray, salt: ByteArray, record: Int = 4096): ByteArray {
        val secret = secret(keys, sender)
        val context = "P-256\u0000".toByteArray() + sized(keys.pub) + sized(sender)
        val prk = hmac(salt, expand(hmac(keys.auth, secret), info("auth"), 32))
        val key = SecretKeySpec(expand(prk, info("aesgcm", context), 16), "AES")
        val base = expand(prk, info("nonce", context), 12)
        val out = ByteArrayOutputStream(); var at = 0; var seq = 0L
        while (at < raw.size) {
            val end = minOf(at + record + 16, raw.size)
            val nonce = base.copyOf(); for (i in 0..5) nonce[11 - i] = (nonce[11 - i].toInt() xor (seq ushr (8 * i)).toInt()).toByte()
            val part = Cipher.getInstance("AES/GCM/NoPadding").run { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, nonce)); doFinal(raw, at, end - at) }
            val pad = ((part[0].toInt() and 0xFF) shl 8) or (part[1].toInt() and 0xFF)
            require(2 + pad <= part.size) { "odd padding" }
            out.write(part, 2 + pad, part.size - 2 - pad)
            at = end; seq++
        }
        return out.toByteArray()
    }

    /** "dh=AAA; p256ecdsa=BBB" → AAA for dh. */
    fun param(header: String, name: String): String? = header.split(';', ',').map { it.trim() }.firstOrNull { it.startsWith("$name=") }?.removePrefix("$name=")?.trim('"', ' ')
}
