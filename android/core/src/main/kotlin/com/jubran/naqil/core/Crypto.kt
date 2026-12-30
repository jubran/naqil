package com.jubran.naqil.core

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

enum class Failure { CONNECTION_LOST, INCOMPATIBLE, TAMPERED, REJECTED, BUSY, CANCELLED_BY_PEER, CANCELLED, FILE_CHANGED, NO_SPACE, TIMEOUT }

class NaqilException(val failure: Failure, cause: Throwable? = null) : IOException(failure.name, cause)

internal const val PUBLIC_KEY_SIZE = 65
internal const val MAX_FRAME = 1 shl 20
private val HEADER = byteArrayOf('N'.code.toByte(), 'A'.code.toByte(), 'Q'.code.toByte(), 'L'.code.toByte(), 1)

internal object P256 {
    val params: ECParameterSpec = AlgorithmParameters.getInstance("EC").run {
        init(ECGenParameterSpec("secp256r1"))
        getParameterSpec(ECParameterSpec::class.java)
    }

    fun generate(): KeyPair = KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec("secp256r1"))
        generateKeyPair()
    }

    fun encode(key: ECPublicKey): ByteArray =
        byteArrayOf(4) + fixed(key.w.affineX) + fixed(key.w.affineY)

    fun decode(bytes: ByteArray): ECPublicKey {
        if (bytes.size != PUBLIC_KEY_SIZE || bytes[0] != 4.toByte()) throw NaqilException(Failure.TAMPERED)
        val x = BigInteger(1, bytes.copyOfRange(1, 33))
        val y = BigInteger(1, bytes.copyOfRange(33, 65))
        // Not every provider checks that the point is on the curve.
        val p = (params.curve.field as ECFieldFp).p
        val right = (x.pow(3) + params.curve.a * x + params.curve.b).mod(p)
        if (x >= p || y >= p || y.pow(2).mod(p) != right) throw NaqilException(Failure.TAMPERED)
        return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(x, y), params)) as ECPublicKey
    }

    private fun fixed(n: BigInteger): ByteArray {
        val raw = n.toByteArray()
        val out = ByteArray(32)
        val count = minOf(raw.size, 32)
        raw.copyInto(out, 32 - count, raw.size - count)
        return out
    }
}

internal fun sha256(vararg parts: ByteArray): ByteArray =
    MessageDigest.getInstance("SHA-256").run { parts.forEach(::update); digest() }

internal fun hkdf(secret: ByteArray, salt: ByteArray, info: String, size: Int): ByteArray {
    require(size <= 32)
    fun hmac(key: ByteArray, data: ByteArray) =
        Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }
    return hmac(hmac(salt, secret), info.toByteArray() + 1).copyOf(size)
}

/** An encrypted, ordered stream of frames. Any thread may send, one thread receives. */
class SecureChannel private constructor(
    private val input: DataInputStream,
    private val output: OutputStream,
    sendKey: ByteArray,
    receiveKey: ByteArray,
    /** The six digits both people compare. */
    val code: String,
) {
    private val sendKey = SecretKeySpec(sendKey, "AES")
    private val receiveKey = SecretKeySpec(receiveKey, "AES")
    private val sendCipher = Cipher.getInstance("AES/GCM/NoPadding")
    private val receiveCipher = Cipher.getInstance("AES/GCM/NoPadding")
    private var sent = 0L
    private var received = 0L

    @Synchronized
    internal fun send(kind: Int, body: ByteArray, size: Int = body.size) {
        sendCipher.init(Cipher.ENCRYPT_MODE, sendKey, nonce(sent++))
        val frame = ByteArray(4 + 1 + size + 16)
        var at = 4
        at += sendCipher.update(byteArrayOf(kind.toByte()), 0, 1, frame, at)
        at += sendCipher.doFinal(body, 0, size, frame, at)
        ByteBuffer.wrap(frame).putInt(at - 4)
        output.write(frame, 0, at)
        output.flush()
    }

    /** The first byte is the kind, the rest is the body. */
    internal fun receive(): ByteArray {
        val size = input.readInt()
        if (size < 17 || size > MAX_FRAME) throw NaqilException(Failure.TAMPERED)
        val frame = ByteArray(size).also(input::readFully)
        return try {
            receiveCipher.init(Cipher.DECRYPT_MODE, receiveKey, nonce(received++))
            receiveCipher.doFinal(frame)
        } catch (e: java.security.GeneralSecurityException) {
            throw NaqilException(Failure.TAMPERED, e)
        }
    }

    private fun nonce(counter: Long) = GCMParameterSpec(128, ByteBuffer.allocate(12).putInt(0).putLong(counter).array())

    companion object {
        fun asSender(input: InputStream, output: OutputStream): SecureChannel {
            val data = DataInputStream(input.buffered(1 shl 16))
            val own = P256.generate()
            val ownKey = P256.encode(own.public as ECPublicKey)
            output.write(HEADER + sha256(ownKey))
            output.flush()
            readHeader(data)
            val peerKey = ByteArray(PUBLIC_KEY_SIZE).also(data::readFully)
            val keys = Keys(own, peerKey, sender = ownKey, receiver = peerKey)
            output.write(ownKey)
            output.flush()
            return SecureChannel(data, output, keys.senderToReceiver, keys.receiverToSender, keys.code)
        }

        fun asReceiver(input: InputStream, output: OutputStream): SecureChannel {
            val data = DataInputStream(input.buffered(1 shl 16))
            readHeader(data)
            val commitment = ByteArray(32).also(data::readFully)
            val own = P256.generate()
            val ownKey = P256.encode(own.public as ECPublicKey)
            output.write(HEADER + ownKey)
            output.flush()
            val peerKey = ByteArray(PUBLIC_KEY_SIZE).also(data::readFully)
            if (!MessageDigest.isEqual(commitment, sha256(peerKey))) throw NaqilException(Failure.TAMPERED)
            val keys = Keys(own, peerKey, sender = peerKey, receiver = ownKey)
            return SecureChannel(data, output, keys.receiverToSender, keys.senderToReceiver, keys.code)
        }

        private fun readHeader(data: DataInputStream) {
            val header = ByteArray(HEADER.size).also(data::readFully)
            if (!header.contentEquals(HEADER)) throw NaqilException(Failure.INCOMPATIBLE)
        }
    }

    private class Keys(own: KeyPair, peer: ByteArray, sender: ByteArray, receiver: ByteArray) {
        private val secret = KeyAgreement.getInstance("ECDH").run {
            init(own.private)
            doPhase(P256.decode(peer), true)
            generateSecret()
        }
        private val salt = sha256(sender, receiver)
        val senderToReceiver = hkdf(secret, salt, "naqil s2r", 32)
        val receiverToSender = hkdf(secret, salt, "naqil r2s", 32)
        val code: String = run {
            val number = ByteBuffer.wrap(hkdf(secret, salt, "naqil code", 4)).int.toLong() and 0xffffffffL
            (number % 1_000_000).toString().padStart(6, '0')
        }
    }
}
