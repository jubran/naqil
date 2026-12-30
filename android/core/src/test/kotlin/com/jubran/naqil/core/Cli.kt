package com.jubran.naqil.core

import java.io.File
import java.io.FileOutputStream
import java.net.ServerSocket
import java.net.Socket
import kotlin.system.exitProcess

class FolderSink(private val folder: File) : FileSink {
    private var part: File? = null
    private var stream: FileOutputStream? = null
    private var name = ""
    override fun begin(file: FileInfo) {
        folder.mkdirs()
        name = file.name
        part = File(folder, "$name.part").also { stream = FileOutputStream(it) }
    }
    override fun write(bytes: ByteArray, offset: Int, count: Int) = stream!!.write(bytes, offset, count)
    override fun finish() { stream!!.close(); part!!.renameTo(File(folder, name)); part = null }
    override fun abort() { part?.let { stream?.close(); it.delete() }; part = null }
}

/** `receive <port> <folder> <accept|reject|cancel>` or `send <port> <ok|cancel> <file>…`. Used by scripts/interop.sh. */
fun main(args: Array<String>) {
    try {
        if (args[0] == "receive") {
            val socket = ServerSocket(args[1].toInt()).use { it.accept() }
            lateinit var session: ReceiveSession
            session = ReceiveSession(socket, FolderSink(File(args[2])), object : ReceiveSession.Listener {
                override fun onOffer(offer: Offer, code: String) {
                    println("code $code"); println("offer ${offer.device} ${offer.platform} ${offer.files.size} ${offer.totalSize}")
                    if (args[3] == "reject") session.reject() else session.accept()
                }
                override fun onProgress(fileIndex: Int, receivedBytes: Long) {
                    if (args[3] == "cancel" && receivedBytes > 3_000_000) session.cancel()
                }
            })
            session.run()
        } else {
            val files = args.drop(3).map { File(it) }.map { OutgoingFile(it.name, it.length()) { it.inputStream() } }
            lateinit var session: SendSession
            session = SendSession(Socket("127.0.0.1", args[1].toInt()), "جالكسي", "android", files, object : SendSession.Listener {
                override fun onCode(code: String) = println("code $code")
                override fun onAccepted() = println("accepted")
                override fun onProgress(fileIndex: Int, sentBytes: Long) {
                    if (args[2] == "cancel" && sentBytes > 3_000_000) session.cancel()
                }
            })
            session.run()
        }
        println("result OK")
    } catch (e: NaqilException) {
        println("result ${e.failure}")
    }
    exitProcess(0)
}
