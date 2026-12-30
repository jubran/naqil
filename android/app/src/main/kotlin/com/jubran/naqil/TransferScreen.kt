package com.jubran.naqil

import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun TransferScreen(transfer: Transfer, accept: () -> Unit, reject: () -> Unit, cancel: () -> Unit, close: () -> Unit, open: (SavedFile) -> Unit) {
    val activity = LocalActivity.current
    DisposableEffect(transfer.isOver) {
        if (!transfer.isOver) activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    // Back must not drop a running transfer by accident.
    BackHandler { if (transfer.isOver) close() }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                when (transfer.phase) {
                    Phase.PREPARING, Phase.CONNECTING -> CircularProgressIndicator(Modifier.size(56.dp))
                    Phase.WAITING, Phase.ASKING -> {}
                    Phase.MOVING -> ProgressRing(transfer)
                    Phase.DONE -> Icon(Icons.Rounded.CheckCircle, null, Modifier.size(96.dp), tint = MaterialTheme.colorScheme.primary)
                    Phase.FAILED -> Icon(Icons.Rounded.ErrorOutline, null, Modifier.size(96.dp), tint = MaterialTheme.colorScheme.error)
                }
                Text(titleOf(transfer), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                when (transfer.phase) {
                    Phase.WAITING, Phase.ASKING -> { Code(transfer.code); Files(transfer) }
                    Phase.MOVING -> Details(transfer)
                    Phase.DONE, Phase.FAILED -> if (transfer.saved.size > 1 || transfer.phase == Phase.FAILED) Arrived(transfer.saved, open)
                    else -> {}
                }
            }
            Buttons(transfer, accept, reject, cancel, close, open)
        }
    }
}

@Composable
private fun Code(code: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("تأكد أن الرمز نفسه على الجهازين", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(24.dp)) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(
                    code.chunked(3).joinToString(" "),
                    Modifier.padding(horizontal = 28.dp, vertical = 16.dp)
                        .semantics { contentDescription = code.toList().joinToString(" ") },
                    fontSize = 44.sp, fontWeight = FontWeight.Bold, letterSpacing = 3.sp, maxLines = 1,
                    style = MaterialTheme.typography.displayMedium.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        }
    }
}

@Composable
private fun Files(transfer: Transfer) {
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            transfer.names.take(4).forEach {
                Text(it, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            }
            val more = transfer.names.size - 4
            val summary = if (more > 0) "و${filesText(more)} غيرها، ${sizeText(transfer.total)}" else sizeText(transfer.total)
            Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!transfer.fits) Text("المساحة ما تكفي", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun Arrived(files: List<SavedFile>, open: (SavedFile) -> Unit) {
    if (files.isEmpty()) return
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.padding(vertical = 8.dp)) {
            files.forEach { file ->
                Row(
                    Modifier.fillMaxWidth().clickable { open(file) }.heightIn(min = 52.dp).padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(file.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                    Text(openText(file), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

@Composable
private fun ProgressRing(transfer: Transfer) {
    val fraction = if (transfer.total > 0) (transfer.bytes.toFloat() / transfer.total).coerceIn(0f, 1f) else 0f
    Box(contentAlignment = Alignment.Center) {
        CircularProgressIndicator(
            { fraction }, Modifier.size(200.dp), strokeWidth = 12.dp, strokeCap = StrokeCap.Round,
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
        )
        Text("\u2066${(fraction * 100).toInt()}%\u2069", fontSize = 44.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun Details(transfer: Transfer) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        transfer.names.getOrNull(transfer.fileIndex)?.let {
            Text(it, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
        }
        val parts = listOfNotNull(
            if (transfer.names.size > 1) "${transfer.fileIndex + 1} من ${transfer.names.size}" else null,
            "${sizeText(transfer.bytes)} من ${sizeText(transfer.total)}",
        )
        Text(parts.joinToString("، "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val pace = listOfNotNull(
            if (transfer.bytesPerSecond > 0) sizeText(transfer.bytesPerSecond) + " في الثانية" else null, timeLeftText(transfer),
        )
        Text(pace.joinToString("، "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Buttons(transfer: Transfer, accept: () -> Unit, reject: () -> Unit, cancel: () -> Unit, close: () -> Unit, open: (SavedFile) -> Unit) {
    val size = Modifier.heightIn(min = 56.dp)
    Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        when {
            transfer.phase == Phase.ASKING -> {
                Button(accept, size.weight(1f), enabled = transfer.fits) { Text("قبول", style = MaterialTheme.typography.titleMedium) }
                OutlinedButton(reject, size.weight(1f)) { Text("رفض", style = MaterialTheme.typography.titleMedium) }
            }
            transfer.phase == Phase.DONE && transfer.saved.size == 1 -> {
                val file = transfer.saved.single()
                Button({ open(file) }, size.weight(1f)) { Text(openText(file), style = MaterialTheme.typography.titleMedium) }
                OutlinedButton(close, size.weight(1f)) { Text("تم", style = MaterialTheme.typography.titleMedium) }
            }
            transfer.isOver -> Button(close, size.weight(1f)) { Text("تم", style = MaterialTheme.typography.titleMedium) }
            else -> OutlinedButton(cancel, size.weight(1f)) { Text("إلغاء", style = MaterialTheme.typography.titleMedium) }
        }
    }
}
