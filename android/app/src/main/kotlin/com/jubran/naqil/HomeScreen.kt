package com.jubran.naqil

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PhoneIphone
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

class HomeActions(
    val rename: (String) -> Unit = {},
    val sendShared: (Target) -> Unit = {},
    val dropShared: () -> Unit = {},
    val pickMedia: (Target) -> Unit = {},
    val pickFiles: (Target) -> Unit = {},
    val open: (SavedFile) -> Unit = {},
    val share: (SavedFile) -> Unit = {},
    val delete: (SavedFile) -> Unit = {},
    val update: () -> Unit = {},
)

private val card = RoundedCornerShape(20.dp)

@Composable
fun HomeScreen(
    deviceName: String,
    address: String?,
    peers: List<Peer>,
    received: List<SavedFile>,
    sharedCount: Int,
    actions: HomeActions,
    updateReady: Boolean = false,
) {
    var picking by remember { mutableStateOf<Target?>(null) }
    var renaming by remember { mutableStateOf(false) }
    var typingAddress by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<SavedFile?>(null) }
    fun choose(target: Target) { if (sharedCount > 0) actions.sendShared(target) else picking = target }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        val insets = WindowInsets.safeDrawing.asPaddingValues()
        LazyColumn(
            Modifier.fillMaxSize().padding(horizontal = 20.dp),
            contentPadding = PaddingValues(top = insets.calculateTopPadding() + 16.dp, bottom = insets.calculateBottomPadding() + 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item { Header(deviceName, address) { renaming = true } }
            if (updateReady) item { UpdateBanner(actions.update) }
            if (sharedCount > 0) item { SharedBanner(sharedCount, actions.dropShared) }

            item { SectionTitle("الأجهزة القريبة") }
            if (peers.isEmpty()) item { Searching() }
            items(peers, key = { it.name.id }) { PeerRow(it) { choose(Target.Nearby(it)) } }
            item {
                TextButton(onClick = { typingAddress = true }) { Text("اتصال بعنوان الجهاز") }
            }

            if (received.isNotEmpty()) {
                item { SectionTitle("المستلمة") }
                items(received, key = { it.uri.toString() }) {
                    ReceivedRow(it, { actions.open(it) }, { actions.share(it) }, { deleting = it })
                }
            }
        }
    }

    picking?.let { target ->
        SourceSheet(
            title = "إرسال إلى " + isolated(if (target is Target.Nearby) target.peer.name.name else (target as Target.Address).text),
            media = { picking = null; actions.pickMedia(target) },
            files = { picking = null; actions.pickFiles(target) },
            dismiss = { picking = null },
        )
    }
    if (renaming) TextDialog("اسم هذا الجهاز", deviceName, "حفظ", KeyboardType.Text, { it.isNotBlank() }, { renaming = false }) { actions.rename(it) }
    if (typingAddress) {
        TextDialog("عنوان الجهاز الثاني", "", "متابعة", KeyboardType.Uri, { Nearby.parseAddress(it) != null }, { typingAddress = false }) {
            choose(Target.Address(it.trim()))
        }
    }
    deleting?.let { file ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("حذف ${isolated(file.name)}؟") },
            confirmButton = {
                TextButton(onClick = { actions.delete(file); deleting = null }) { Text("حذف", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("إلغاء") } },
        )
    }
}

@Composable
private fun Header(name: String, address: String?, rename: () -> Unit) {
    Column {
        Text("ناقل", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
        Row(
            Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClickLabel = "تغيير الاسم", onClick = rename).padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Icon(Icons.Rounded.Edit, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
            address?.let {
                Text(isolated(it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, Modifier.padding(top = 14.dp, bottom = 2.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun SharedBanner(count: Int, drop: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = card) {
        Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "اختر الجهاز لإرسال ${filesText(count)}", Modifier.weight(1f).padding(vertical = 14.dp),
                style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            IconButton(onClick = drop) { Icon(Icons.Rounded.Close, "إلغاء", tint = MaterialTheme.colorScheme.onSecondaryContainer) }
        }
    }
}

@Composable
private fun UpdateBanner(update: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = card) {
        Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "تحديث ناقل جاهز", Modifier.weight(1f).padding(vertical = 14.dp),
                style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            TextButton(onClick = update) { Text("تثبيت") }
        }
    }
}

@Composable
private fun Searching() {
    val color = MaterialTheme.colorScheme.primary
    val progress by rememberInfiniteTransition(label = "search")
        .animateFloat(0f, 1f, infiniteRepeatable(tween(2600, easing = LinearEasing)), label = "ring")
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(170.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                repeat(3) {
                    val step = (progress + it / 3f) % 1f
                    drawCircle(color.copy(alpha = (1f - step) * 0.5f), radius = size.minDimension / 2 * (0.28f + 0.72f * step), style = Stroke(2.dp.toPx()))
                }
            }
            Box(Modifier.size(46.dp).background(color, CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.PhoneAndroid, null, tint = MaterialTheme.colorScheme.onPrimary)
            }
        }
        Text("افتح ناقل على الجهاز الثاني", style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
    }
}

@Composable
private fun PeerRow(peer: Peer, onClick: () -> Unit) {
    val isPhone = peer.name.platform == 'i'
    Surface(onClick = onClick, shape = card, color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Badge(if (isPhone) Icons.Rounded.PhoneIphone else Icons.Rounded.PhoneAndroid, true)
            Column(Modifier.weight(1f)) {
                Text(peer.name.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (isPhone) "آيفون" else "أندرويد", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("إرسال", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun Badge(icon: ImageVector, strong: Boolean) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.size(44.dp).background(if (strong) colors.secondaryContainer else colors.surfaceVariant, RoundedCornerShape(14.dp)),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, tint = if (strong) colors.onSecondaryContainer else colors.onSurfaceVariant) }
}

@Composable
private fun ReceivedRow(file: SavedFile, open: () -> Unit, share: () -> Unit, delete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clip(card).clickable(onClick = open).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Badge(
            when (file.mime.substringBefore('/')) {
                "image" -> Icons.Rounded.Image
                "video" -> Icons.Rounded.Movie
                "audio" -> Icons.Rounded.AudioFile
                else -> Icons.Rounded.Description
            },
            false,
        )
        Column(Modifier.weight(1f)) {
            Text(file.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            Text(sizeText(file.size), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "خيارات ${file.name}") }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text("مشاركة") }, { menu = false; share() })
                DropdownMenuItem({ Text("حذف", color = MaterialTheme.colorScheme.error) }, { menu = false; delete() })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SourceSheet(title: String, media: () -> Unit, files: () -> Unit, dismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = dismiss, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(2.dp))
            SourceRow(Icons.Rounded.PhotoLibrary, "صور وفيديو", media)
            SourceRow(Icons.Rounded.Folder, "ملفات", files)
        }
    }
}

@Composable
private fun SourceRow(icon: ImageVector, text: String, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = card, color = MaterialTheme.colorScheme.primaryContainer) {
        Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
            Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
        }
    }
}

@Composable
private fun TextDialog(
    title: String, initial: String, confirm: String, keyboard: KeyboardType,
    isValid: (String) -> Boolean, dismiss: () -> Unit, done: (String) -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                text, { text = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                placeholder = if (keyboard == KeyboardType.Uri) { { Text("192.168.1.5") } } else null,
                keyboardOptions = KeyboardOptions(keyboardType = keyboard),
            )
        },
        confirmButton = { TextButton(enabled = isValid(text), onClick = { dismiss(); done(text) }) { Text(confirm) } },
        dismissButton = { TextButton(onClick = dismiss) { Text("إلغاء") } },
    )
}
