package com.jubran.naqil

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.edit
import com.jubran.naqil.core.Failure
import com.jubran.naqil.core.NaqilException
import com.jubran.naqil.core.Offer
import com.jubran.naqil.core.OutgoingFile
import com.jubran.naqil.core.PeerName
import com.jubran.naqil.core.ReceiveSession
import com.jubran.naqil.core.SendSession
import com.jubran.naqil.core.Session
import com.jubran.naqil.core.cleanLabel
import java.io.IOException
import java.net.Socket
import java.util.UUID
import java.util.concurrent.Semaphore
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class Phase { PREPARING, CONNECTING, WAITING, ASKING, MOVING, DONE, FAILED }

data class Transfer(
    val sending: Boolean,
    val peer: String,
    val phase: Phase,
    val code: String = "",
    val names: List<String> = emptyList(),
    val total: Long = 0,
    val fileIndex: Int = 0,
    val bytes: Long = 0,
    val bytesPerSecond: Long = 0,
    val fits: Boolean = true,
    /** What arrived, once it is over. */
    val saved: List<SavedFile> = emptyList(),
    val problem: Problem? = null,
) {
    val isOver get() = phase == Phase.DONE || phase == Phase.FAILED
}

enum class Problem { UNREACHABLE, UNREADABLE, LOST, INCOMPATIBLE, TAMPERED, REJECTED, BUSY, CANCELLED, FILE_CHANGED, NOT_SAVED, TIMEOUT }

/** The one place that knows about the running transfer. It outlives the screen. */
class Transfers(private val app: Application) {
    private val preferences = app.getSharedPreferences("naqil", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private val handshakes = Semaphore(4)
    val nearby = Nearby(app, ::onConnection)
    val updater = Updater(app)

    private val _current = MutableStateFlow<Transfer?>(null)
    val current: StateFlow<Transfer?> = _current
    private val _received = MutableStateFlow<List<SavedFile>>(emptyList())
    val received: StateFlow<List<SavedFile>> = _received
    private val _deviceName = MutableStateFlow(preferences.getString("name", null) ?: defaultName())
    val deviceName: StateFlow<String> = _deviceName

    private val id = preferences.getString("id", null)
        ?: UUID.randomUUID().toString().take(8).also { preferences.edit { putString("id", it) } }

    // Guarded by this. A number tells late callbacks of an old transfer from the current one.
    private var turn = 0
    private var session: Session? = null

    // Region: life of the screen

    private val stopNearby = Runnable { nearby.stop() }

    @Volatile private var isVisible = false
    /** Nobody is looking at the app and nothing is moving, so it can be replaced. */
    val isIdle get() = !isVisible && _current.value?.isOver != false

    fun onVisible() {
        isVisible = true
        UpdateJob.notNow(app)
        thread { updater.check() }
        main.removeCallbacks(stopNearby)
        nearby.start(PeerName(_deviceName.value, id, 'a'))
        refreshReceived()
    }

    /** Waits a little: picking files also hides the screen, and the other device should keep seeing us. */
    fun onHidden() {
        isVisible = false
        main.postDelayed(stopNearby, 60_000)
        UpdateJob.soon(app)
    }

    fun rename(raw: String) {
        val name = cleanLabel(raw).ifEmpty { defaultName() }
        _deviceName.value = name
        preferences.edit { putString("name", name) }
        nearby.stop()
        nearby.start(PeerName(name, id, 'a'))
    }

    fun refreshReceived() { thread { _received.value = Storage.received(app) } }

    fun delete(file: SavedFile) { thread { Storage.delete(app, file); _received.value = Storage.received(app) } }

    // Region: sending

    fun send(peer: Peer, uris: List<Uri>) = send(peer.name.name, uris) { nearby.connect(peer) }

    fun send(address: String, uris: List<Uri>) = send(address, uris) { nearby.connect(address) }

    private fun send(peerName: String, uris: List<Uri>, connect: () -> Socket) {
        val turn = begin(Transfer(sending = true, peer = peerName, phase = Phase.PREPARING)) ?: return
        thread(name = "naqil-send") {
            val files = uris.map { Storage.outgoing(app, it) }
            if (files.isEmpty() || files.any { it == null }) return@thread end(turn, Problem.UNREADABLE)
            val ready = files.filterNotNull()
            update(turn) { it.copy(phase = Phase.CONNECTING, names = ready.map(OutgoingFile::name), total = ready.sumOf(OutgoingFile::size)) }
            val socket = try { connect() } catch (_: IOException) { return@thread end(turn, Problem.UNREACHABLE) }
            val meter = Meter(turn)
            val session = SendSession(socket, _deviceName.value, "android", ready, object : SendSession.Listener {
                override fun onCode(code: String) = update(turn) { it.copy(phase = Phase.WAITING, code = code) }
                override fun onAccepted() { meter.start(); TransferService.start(app) }
                override fun onProgress(fileIndex: Int, sentBytes: Long) = meter.report(fileIndex, sentBytes)
            })
            if (!attach(turn, session)) { runCatching { socket.close() }; return@thread }
            run(turn, session)
        }
    }

    // Region: receiving

    private fun onConnection(socket: Socket) {
        if (!handshakes.tryAcquire()) { runCatching { socket.close() }; return }
        thread(name = "naqil-receive") {
            var turn: Int? = null
            var meter: Meter? = null
            lateinit var session: ReceiveSession
            val sink = DownloadsSink(app.contentResolver)
            session = ReceiveSession(socket, sink, object : ReceiveSession.Listener {
                override fun onOffer(offer: Offer, code: String) {
                    val mine = begin(
                        Transfer(
                            sending = false, peer = offer.device, phase = Phase.ASKING, code = code,
                            names = offer.files.map { it.name }, total = offer.totalSize,
                            fits = offer.totalSize < Storage.freeSpace(),
                        ),
                        session,
                    )
                    if (mine == null) return session.refuseAsBusy()
                    turn = mine
                    meter = Meter(mine)
                }
                override fun onProgress(fileIndex: Int, receivedBytes: Long) { meter?.report(fileIndex, receivedBytes) }
            })
            try {
                val problem = result(session)
                turn?.let { end(it, problem, sink.saved) }
            } finally {
                handshakes.release()
            }
        }
    }

    fun accept() {
        val (turn, session) = synchronized(this) { this.turn to (session as? ReceiveSession ?: return) }
        update(turn) { if (it.phase == Phase.ASKING) it.copy(phase = Phase.MOVING) else it }
        TransferService.start(app)
        session.accept()
    }

    fun reject() {
        val session = synchronized(this) {
            val session = session as? ReceiveSession
            clear()
            session
        }
        session?.reject()
    }

    // Region: both

    fun cancel() {
        val session = synchronized(this) { session.also { clear() } }
        session?.let { thread { it.cancel() } }
    }

    /** Closes the result. */
    fun dismiss() = synchronized(this) { if (_current.value?.isOver == true) clear() }

    private fun clear() {
        turn++
        session = null
        _current.value = null
        TransferService.stop(app)
    }

    @Synchronized
    private fun begin(transfer: Transfer, session: Session? = null): Int? {
        if (_current.value?.isOver == false) return null
        turn++
        this.session = session
        _current.value = transfer
        return turn
    }

    /** False when the person cancelled before there was a session. */
    @Synchronized
    private fun attach(turn: Int, session: Session): Boolean {
        if (turn != this.turn) return false
        this.session = session
        return true
    }

    @Synchronized
    private fun update(turn: Int, change: (Transfer) -> Transfer) {
        if (turn == this.turn) _current.value = _current.value?.let(change)
    }

    private fun run(turn: Int, session: Session) = end(turn, result(session))

    private fun result(session: Session): Problem? = try {
        session.run()
        null
    } catch (e: NaqilException) {
        when (e.failure) {
            Failure.CONNECTION_LOST -> Problem.LOST
            Failure.INCOMPATIBLE -> Problem.INCOMPATIBLE
            Failure.TAMPERED -> Problem.TAMPERED
            Failure.REJECTED -> Problem.REJECTED
            Failure.BUSY -> Problem.BUSY
            Failure.CANCELLED, Failure.CANCELLED_BY_PEER -> Problem.CANCELLED
            Failure.FILE_CHANGED -> Problem.FILE_CHANGED
            Failure.NO_SPACE -> Problem.NOT_SAVED
            Failure.TIMEOUT -> Problem.TIMEOUT
        }
    }

    private fun end(turn: Int, problem: Problem?, saved: List<SavedFile> = emptyList()) {
        synchronized(this) {
            if (turn != this.turn) return@synchronized
            session = null
            update(turn) {
                val over = it.copy(saved = saved)
                if (problem == null) over.copy(phase = Phase.DONE, bytes = it.total) else over.copy(phase = Phase.FAILED, problem = problem)
            }
            TransferService.stop(app)
        }
        refreshReceived()
    }

    /** Turns byte counts into a few screen updates a second. */
    private inner class Meter(private val turn: Int) {
        private var started = 0L
        private var last = 0L

        fun start() {
            started = SystemClock.elapsedRealtime()
            update(turn) { it.copy(phase = Phase.MOVING) }
        }

        fun report(fileIndex: Int, bytes: Long) {
            val now = SystemClock.elapsedRealtime()
            if (started == 0L) start()
            if (now - last < 100) return
            last = now
            val elapsed = now - started
            update(turn) {
                it.copy(fileIndex = fileIndex, bytes = bytes, bytesPerSecond = if (elapsed > 700) bytes * 1000 / elapsed else 0)
            }
        }
    }

    private fun defaultName(): String =
        cleanLabel(runCatching { Settings.Global.getString(app.contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull())
            .ifEmpty { cleanLabel(Build.MODEL) }.ifEmpty { "Android" }
}

class NaqilApp : Application() {
    val transfers by lazy { Transfers(this) }

    override fun onCreate() {
        super.onCreate()
        UpdateJob.schedule(this)
    }
}
