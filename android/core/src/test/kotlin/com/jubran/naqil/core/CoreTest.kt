package com.jubran.naqil.core

import java.io.ByteArrayInputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CompletableFuture
import kotlin.concurrent.thread
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class CoreTest {
    private class MemorySink : FileSink {
        val finished = mutableListOf<Pair<String, ByteArray>>()
        private var name: String? = null
        private val bytes = java.io.ByteArrayOutputStream()
        override fun begin(file: FileInfo) { name = file.name; bytes.reset() }
        override fun write(bytes: ByteArray, offset: Int, count: Int) = this.bytes.write(bytes, offset, count)
        override fun finish() { finished += name!! to bytes.toByteArray(); name = null }
        override fun abort() { name = null }
    }

    private fun pair(): Pair<Socket, Socket> = ServerSocket(0).use { server ->
        val client = Socket("127.0.0.1", server.localPort)
        client to server.accept()
    }

    private class Result(val sender: Failure?, val receiver: Failure?, val sink: MemorySink, val codes: List<String>)

    private fun transfer(files: List<OutgoingFile>, onOffer: (ReceiveSession, Offer) -> Unit = { s, _ -> s.accept() }): Result {
        val (a, b) = pair()
        val sink = MemorySink()
        val codes = java.util.Collections.synchronizedList(mutableListOf<String>())
        val receiverResult = CompletableFuture<Failure?>()
        thread {
            lateinit var session: ReceiveSession
            session = ReceiveSession(b, sink, object : ReceiveSession.Listener {
                override fun onOffer(offer: Offer, code: String) { codes += code; onOffer(session, offer) }
                override fun onProgress(fileIndex: Int, receivedBytes: Long) {}
            })
            receiverResult.complete(try { session.run(); null } catch (e: NaqilException) { e.failure })
        }
        val sender = SendSession(a, "Pixel", "android", files, object : SendSession.Listener {
            override fun onCode(code: String) { codes += code }
            override fun onAccepted() {}
            override fun onProgress(fileIndex: Int, sentBytes: Long) {}
        })
        val senderResult = try { sender.run(); null } catch (e: NaqilException) { e.failure }
        return Result(senderResult, receiverResult.get(), sink, codes)
    }

    private fun file(name: String, bytes: ByteArray) = OutgoingFile(name, bytes.size.toLong()) { ByteArrayInputStream(bytes) }

    @Test fun filesArriveWhole() {
        val big = Random(1).nextBytes(3_000_001)
        val result = transfer(listOf(file("فارغ.txt", ByteArray(0)), file("a.bin", big), file("b.txt", "سلام".toByteArray()), file("end", ByteArray(0))))
        assertNull(result.sender); assertNull(result.receiver)
        assertEquals(listOf("فارغ.txt", "a.bin", "b.txt", "end"), result.sink.finished.map { it.first })
        assertArrayEquals(big, result.sink.finished[1].second)
        assertEquals(2, result.codes.size); assertEquals(result.codes[0], result.codes[1])
    }

    @Test fun onlyEmptyFiles() {
        val result = transfer(listOf(file("x", ByteArray(0))))
        assertNull(result.sender); assertEquals(1, result.sink.finished.size)
    }

    @Test fun rejectAndBusy() {
        assertEquals(Failure.REJECTED, transfer(listOf(file("x", ByteArray(9)))) { s, _ -> s.reject() }.sender)
        val busy = transfer(listOf(file("x", ByteArray(9)))) { s, _ -> s.refuseAsBusy() }
        assertEquals(Failure.BUSY, busy.sender); assertEquals(0, busy.sink.finished.size)
    }

    @Test fun shorterFileFailsOnBothSides() {
        val result = transfer(listOf(OutgoingFile("x", 100) { ByteArrayInputStream(ByteArray(50)) }))
        assertEquals(Failure.FILE_CHANGED, result.sender)
        assertEquals(Failure.CANCELLED_BY_PEER, result.receiver)
        assertEquals(0, result.sink.finished.size)
    }

    @Test fun changedBytesAreRefused() {
        // A middleman that flips one bit of the first encrypted frame.
        val (a, near) = pair(); val (far, b) = pair()
        thread { runCatching { far.getInputStream().copyTo(near.getOutputStream()) } }
        thread {
            runCatching {
                val input = java.io.DataInputStream(near.getInputStream())
                val hello = ByteArray(5 + 32 + 65).also { input.readFully(it, 0, 37) }
                far.getOutputStream().write(hello, 0, 37)
                input.readFully(hello, 37, 65)
                far.getOutputStream().write(hello, 37, 65)
                val frame = ByteArray(40).also(input::readFully)
                frame[20] = (frame[20].toInt() xor 1).toByte()
                far.getOutputStream().write(frame)
                input.copyTo(far.getOutputStream())
            }
        }
        thread { runCatching { SecureChannel.asSender(a.getInputStream(), a.getOutputStream()).send(1, ByteArray(100)) } }
        val receiver = SecureChannel.asReceiver(b.getInputStream(), b.getOutputStream())
        assertEquals(Failure.TAMPERED, assertThrows(NaqilException::class.java) { receiver.receive() }.failure)
    }

    @Test fun offCurveKeyIsRefused() {
        assertThrows(NaqilException::class.java) { P256.decode(ByteArray(65).also { it[0] = 4; it[40] = 7 }) }
    }

    @Test fun namesAreMadeSafe() {
        assertEquals("passwd", safeFileName("../../etc/passwd"))
        assertEquals("x.txt", safeFileName("C:\\a\\x.txt"))
        assertEquals("bashrc", safeFileName(".bashrc"))
        assertEquals("file", safeFileName("../.."))
        assertEquals("gpj.exe", safeFileName("\u202Egpj.exe"))
        val long = safeFileName("ص".repeat(300) + ".jpeg")
        assert(long.endsWith(".jpeg") && long.toByteArray().size <= 200)
    }

    @Test fun peerNames() {
        val peer = PeerName("جوال iMR~", "ab12cd34", 'a')
        assertEquals(PeerName("جوال iMR", "ab12cd34", 'a'), PeerName.decode(peer.encode()))
        assert(PeerName("ط".repeat(80), "ab12cd34", 'a').encode().toByteArray().size <= 63)
        assertEquals('i', PeerName.decode("x~id~i (2)")!!.platform)
        assertNull(PeerName.decode("other"))
        assertNotEquals("", PeerName.decode("~id~i")!!.name)
    }
}
