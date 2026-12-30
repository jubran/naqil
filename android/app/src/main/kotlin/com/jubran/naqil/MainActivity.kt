package com.jubran.naqil

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments
import androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** Where the picked files go. */
sealed interface Target {
    data class Nearby(val peer: Peer) : Target
    data class Address(val text: String) : Target
}

class MainActivity : ComponentActivity() {
    private val transfers get() = (application as NaqilApp).transfers
    /** Files shared from another app, waiting for a device to be picked. */
    private var shared by mutableStateOf<List<Uri>>(emptyList())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) takeShared(intent)
        setContent {
            val peers by transfers.nearby.peers.collectAsStateWithLifecycle()
            val address by transfers.nearby.address.collectAsStateWithLifecycle()
            val name by transfers.deviceName.collectAsStateWithLifecycle()
            val received by transfers.received.collectAsStateWithLifecycle()
            val transfer by transfers.current.collectAsStateWithLifecycle()

            val update by transfers.updater.ready.collectAsStateWithLifecycle()

            var target by remember { mutableStateOf<Target?>(null) }
            fun send(to: Target?, uris: List<Uri>) {
                if (uris.isEmpty()) return
                when (to) {
                    is Target.Nearby -> transfers.send(to.peer, uris)
                    is Target.Address -> transfers.send(to.text, uris)
                    null -> {}
                }
            }
            val media = rememberLauncherForActivityResult(PickMultipleVisualMedia(100)) { send(target, it) }
            val documents = rememberLauncherForActivityResult(OpenMultipleDocuments()) { send(target, it) }

            NaqilTheme {
                HomeScreen(
                    deviceName = name, address = address, peers = peers, received = received, sharedCount = shared.size,
                    actions = HomeActions(
                        rename = transfers::rename,
                        sendShared = { send(it, shared); shared = emptyList() },
                        dropShared = { shared = emptyList() },
                        pickMedia = { target = it; media.launch(PickVisualMediaRequest(PickVisualMedia.ImageAndVideo)) },
                        pickFiles = { target = it; documents.launch(arrayOf("*/*")) },
                        open = ::open, share = ::share, delete = transfers::delete,
                        update = { transfers.updater.install(silently = false) },
                    ),
                    updateReady = update,
                )
                transfer?.let {
                    TransferScreen(
                        it, accept = transfers::accept, reject = transfers::reject,
                        cancel = transfers::cancel, close = transfers::dismiss, open = ::open,
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeShared(intent)
    }

    override fun onStart() { super.onStart(); transfers.onVisible() }
    override fun onStop() { super.onStop(); transfers.onHidden() }

    private fun takeShared(intent: Intent) {
        val uris = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> return
        }
        // Another app must not make us send our own private files.
        shared = uris.filter { it.scheme == "content" }
    }

    private fun open(file: SavedFile) = launch(
        Intent(Intent.ACTION_VIEW).setDataAndType(file.uri, file.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
    )

    private fun share(file: SavedFile) = launch(
        Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType(file.mime).putExtra(Intent.EXTRA_STREAM, file.uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null,
        ),
    )

    private fun launch(intent: Intent) {
        runCatching { startActivity(intent) }.onFailure { Toast.makeText(this, "ما فيه تطبيق يفتح هذا الملف", Toast.LENGTH_SHORT).show() }
    }
}
