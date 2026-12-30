package com.jubran.naqil.core

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.Socket
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private const val KIND_JSON = 1
private const val KIND_DATA = 2
private const val CHUNK = 256 * 1024
const val MAX_FILES = 2000

private const val HANDSHAKE_SECONDS = 15
private const val DECISION_SECONDS = 180
private const val IDLE_SECONDS = 45

@Serializable
data class FileInfo(val name: String, val size: Long)

@Serializable
private data class Message(
    @SerialName("t") val type: String,
    val device: String? = null,
    val platform: String? = null,
    val files: List<FileInfo>? = null,
)

private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

private fun SecureChannel.send(message: Message) =
    send(KIND_JSON, json.encodeToString(Message.serializer(), message).toByteArray())

private fun parse(frame: ByteArray): Message = try {
    json.decodeFromString(Message.serializer(), String(frame, 1, frame.size - 1, Charsets.UTF_8))
} catch (e: IllegalArgumentException) {
    throw NaqilException(Failure.TAMPERED, e)
}

class OutgoingFile(val name: String, val size: Long, val open: () -> InputStream)

data class Offer(val device: String, val platform: String, val files: List<FileInfo>) {
    val totalSize: Long get() = files.sumOf { it.size }
}

/** Where received bytes go. Called from one thread, in order. */
interface FileSink {
    fun begin(file: FileInfo)
    fun write(bytes: ByteArray, offset: Int, count: Int)
    fun finish()
    /** Drops the file in progress, if there is one. Finished files stay. */
    fun abort()
}

/** What sending and receiving share: one socket, one outcome, a deadline and cancelling. */
abstract class Session(protected val socket: Socket) {
    private val outcome = AtomicReference<Failure?>()
    @Volatile private var deadline = Long.MAX_VALUE
    @Volatile private var finished = false
    @Volatile private var goodbye: Thread? = null
    @Volatile protected var channel: SecureChannel? = null

    /** Runs to the end on the calling thread. Throws only [NaqilException]. */
    fun run() {
        val watchdog = thread(isDaemon = true, name = "naqil-watchdog") {
            while (!finished) {
                if (System.nanoTime() > deadline) fail(Failure.TIMEOUT)
                try { Thread.sleep(500) } catch (_: InterruptedException) { break }
            }
        }
        try {
            socket.tcpNoDelay = true
            allow(HANDSHAKE_SECONDS)
            work()
        } catch (e: Exception) {
            val failure = outcome.get()
                ?: (e as? NaqilException)?.failure
                ?: if (e is IOException) Failure.CONNECTION_LOST else throw e
            throw NaqilException(failure, e)
        } finally {
            synchronized(this) { finished = true }
            goodbye?.join()
            watchdog.interrupt()
            cleanUp()
            closeQuietly()
        }
    }

    /** Tells the other side, then closes. [run] waits for this, so the notice is not cut off. */
    fun cancel() {
        synchronized(this) {
            if (finished || !outcome.compareAndSet(null, Failure.CANCELLED)) return
            goodbye = thread(isDaemon = true, name = "naqil-goodbye") {
                // A stuck connection must not hold the cancel back.
                thread(isDaemon = true) { runCatching { channel?.send(Message("cancel")) } }.join(1000)
                // Closing with unread data resets the connection and could drop the notice.
                runCatching { socket.shutdownOutput() }
                Thread.sleep(300)
                closeQuietly()
            }
        }
    }

    protected fun checkCancelled() { outcome.get()?.let { throw NaqilException(it) } }

    protected fun allow(seconds: Int) { deadline = System.nanoTime() + seconds * 1_000_000_000L }

    protected fun fail(failure: Failure) {
        outcome.compareAndSet(null, failure)
        closeQuietly()
    }

    protected abstract fun work()
    protected open fun cleanUp() {}
    private fun closeQuietly() { runCatching { socket.close() } }
}

class SendSession(
    socket: Socket,
    private val device: String,
    private val platform: String,
    private val files: List<OutgoingFile>,
    private val listener: Listener,
) : Session(socket) {
    interface Listener {
        fun onCode(code: String)
        fun onAccepted()
        fun onProgress(fileIndex: Int, sentBytes: Long)
    }

    override fun work() {
        val channel = SecureChannel.asSender(socket.getInputStream(), socket.getOutputStream())
        this.channel = channel
        listener.onCode(channel.code)
        channel.send(Message("offer", device, platform, files.map { FileInfo(it.name, it.size) }))

        allow(DECISION_SECONDS)
        when (parse(channel.receive()).type) {
            "accept" -> listener.onAccepted()
            "reject" -> throw NaqilException(Failure.REJECTED)
            "busy" -> throw NaqilException(Failure.BUSY)
            "cancel" -> throw NaqilException(Failure.CANCELLED_BY_PEER)
            else -> throw NaqilException(Failure.TAMPERED)
        }

        // The receiver can cancel while we are busy writing, so its answer is read on the side.
        var done = false
        val reader = thread(isDaemon = true, name = "naqil-answer") {
            try {
                when (parse(channel.receive()).type) {
                    "done" -> done = true
                    "cancel" -> fail(Failure.CANCELLED_BY_PEER)
                    else -> fail(Failure.TAMPERED)
                }
            } catch (e: NaqilException) {
                fail(e.failure)
            } catch (_: IOException) {
                fail(Failure.CONNECTION_LOST)
            }
        }

        allow(IDLE_SECONDS)
        val buffer = ByteArray(CHUNK)
        var total = 0L
        files.forEachIndexed { index, file ->
            listener.onProgress(index, total)
            if (file.size == 0L) return@forEachIndexed
            val stream = try { file.open() } catch (e: Exception) { throw unreadable(e) }
            stream.use {
                var left = file.size
                while (left > 0) {
                    checkCancelled()
                    val count = try {
                        it.read(buffer, 0, minOf(left, CHUNK.toLong()).toInt())
                    } catch (e: Exception) { throw unreadable(e) }
                    if (count < 0) throw unreadable(EOFException())
                    channel.send(KIND_DATA, buffer, count)
                    allow(IDLE_SECONDS)
                    left -= count
                    total += count
                    listener.onProgress(index, total)
                }
            }
        }
        channel.send(Message("end"))
        reader.join()
        if (!done) { checkCancelled(); throw NaqilException(Failure.CONNECTION_LOST) }
    }

    private fun unreadable(cause: Exception): NaqilException {
        runCatching { channel?.send(Message("cancel")) }
        return NaqilException(Failure.FILE_CHANGED, cause)
    }
}

class ReceiveSession(
    socket: Socket,
    private val sink: FileSink,
    private val listener: Listener,
) : Session(socket) {
    interface Listener {
        /** Answer with [accept] or [reject], from any thread. */
        fun onOffer(offer: Offer, code: String)
        fun onProgress(fileIndex: Int, receivedBytes: Long)
    }

    @Volatile private var accepted = false
    private var open = false

    fun accept() {
        if (accepted) return
        accepted = true
        allow(IDLE_SECONDS)
        answer("accept")
    }

    fun reject() = answer("reject")

    /** Refuses without asking anyone, when another transfer is running. */
    fun refuseAsBusy() = answer("busy")

    private fun answer(type: String) {
        thread(isDaemon = true) {
            try {
                channel?.send(Message(type))
                if (type != "accept") fail(Failure.REJECTED)
            } catch (_: IOException) {
                fail(Failure.CONNECTION_LOST)
            }
        }
    }

    override fun work() {
        val channel = SecureChannel.asReceiver(socket.getInputStream(), socket.getOutputStream())
        this.channel = channel
        val message = parse(channel.receive())
        if (message.type == "cancel") throw NaqilException(Failure.CANCELLED_BY_PEER)
        val files = message.files.orEmpty()
        if (message.type != "offer" || files.isEmpty() || files.size > MAX_FILES || files.any { it.size < 0 || it.size > 1L shl 50 }) {
            throw NaqilException(Failure.TAMPERED)
        }
        val offer = Offer(
            cleanLabel(message.device), message.platform.orEmpty(),
            files.map { it.copy(name = safeFileName(it.name)) },
        )
        allow(DECISION_SECONDS)
        listener.onOffer(offer, channel.code)

        var index = 0
        var left = 0L
        var total = 0L
        fun openNext(): Boolean {
            while (index < offer.files.size) {
                val file = offer.files[index]
                sink.begin(file)
                open = true
                if (file.size > 0) { left = file.size; return true }
                sink.finish()
                open = false
                index++
            }
            return false
        }

        while (true) {
            val frame = channel.receive()
            if (frame[0].toInt() == KIND_DATA) {
                val count = frame.size - 1
                if (!accepted || count == 0) throw NaqilException(Failure.TAMPERED)
                if (!open && !openNext()) throw NaqilException(Failure.TAMPERED)
                if (count > left) throw NaqilException(Failure.TAMPERED)
                sink.write(frame, 1, count)
                left -= count
                total += count
                allow(IDLE_SECONDS)
                listener.onProgress(index, total)
                if (left == 0L) { sink.finish(); open = false; index++ }
            } else when (parse(frame).type) {
                "cancel" -> throw NaqilException(Failure.CANCELLED_BY_PEER)
                "end" -> {
                    if (!accepted || open || openNext()) throw NaqilException(Failure.TAMPERED)
                    channel.send(Message("done"))
                    return
                }
                else -> throw NaqilException(Failure.TAMPERED)
            }
        }
    }

    override fun cleanUp() { sink.abort() }
}

/** Keeps a name from another device from leaving the folder, hiding itself or breaking the screen. */
fun safeFileName(raw: String): String {
    val base = raw.replace('\\', '/').substringAfterLast('/')
        .filterNot { it.isISOControl() || it in ":*?\"<>|" || it in BIDI_CONTROLS }
        .trim().trimStart('.').trim()
    if (base.isEmpty()) return "file"
    if (base.toByteArray().size <= 200) return base
    val extension = base.substringAfterLast('.', "").takeIf { it.isNotEmpty() && it.length <= 12 }?.let { ".$it" }.orEmpty()
    return cutToBytes(base.removeSuffix(extension), 200 - extension.toByteArray().size) + extension
}

fun cleanLabel(raw: String?): String =
    cutToBytes(raw.orEmpty().filterNot { it.isISOControl() || it in BIDI_CONTROLS || it == '~' }.trim(), 48).trim()

private const val BIDI_CONTROLS = "\u200E\u200F\u202A\u202B\u202C\u202D\u202E\u2066\u2067\u2068\u2069"

private fun cutToBytes(text: String, limit: Int): String {
    var used = 0
    val out = StringBuilder()
    text.codePoints().forEach { point ->
        val piece = String(Character.toChars(point))
        used += piece.toByteArray().size
        if (used <= limit) out.append(piece)
    }
    return out.toString()
}

/** What a device advertises on the network: `<name>~<id>~<i|a>`. */
data class PeerName(val name: String, val id: String, val platform: Char) {
    fun encode() = "${cleanLabel(name)}~$id~$platform"

    companion object {
        const val SERVICE_TYPE = "_naqil._tcp"
        const val DEFAULT_PORT = 47821

        fun decode(raw: String): PeerName? {
            val parts = raw.split('~')
            if (parts.size != 3 || parts[1].isEmpty()) return null
            // The system adds " (2)" to the end when a name is taken.
            return PeerName(parts[0].ifBlank { "؟" }, parts[1], parts[2].firstOrNull() ?: '?')
        }
    }
}
