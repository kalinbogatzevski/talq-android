package talq.app.ui.call

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.BlurOn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import talq.app.appContainer
import talq.app.call.BackgroundMode
import talq.app.call.CallBackgroundStore
import talq.app.call.CallController
import talq.app.theme.TalqTheme
import talq.app.theme.ZoomedModalBottomSheet
import talq.app.ui.common.StatusDisc

/**
 * The call background's button, on the own preview (the call's button row is full on a phone, and the preview is there
 * exactly while the camera is). A painted disc in the accent colour says a background is on.
 */
@Composable
fun BackgroundButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = TalqTheme.colors
    val choice by LocalContext.current.appContainer.callBackgrounds.choice.collectAsStateWithLifecycle()
    val on = choice.mode != BackgroundMode.Off
    val word = choice.mode.label
    Box(
        modifier.size(40.dp).clickable(onClickLabel = "Choose the background", onClick = onClick)
            .semantics { contentDescription = "Background: $word" },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(30.dp).clip(CircleShape).background(colors.bgPrimary.copy(alpha = 0.72f)), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.BlurOn, contentDescription = null, tint = colors.textPrimary, modifier = Modifier.size(18.dp))
        }
        if (on) Box(Modifier.align(Alignment.TopEnd).padding(top = 6.dp, end = 6.dp)) { StatusDisc(colors.accent, 9.dp) }
    }
}

/**
 * Off, Blur, or an image behind the user, as TalQ for desktop offers them (the in-call menu's Off / Blur / Image, and
 * its picker's pictures and "Choose your own…"). A pick applies at once and is remembered on this phone.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackgroundSheet(call: CallController.ActiveCall, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val colors = TalqTheme.colors
    val store = context.appContainer.callBackgrounds
    val choice by store.choice.collectAsStateWithLifecycle()
    val own by store.own.collectAsStateWithLifecycle()
    val trouble by call.engine.background.trouble.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var importFailed by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch { importFailed = !store.importOwn(uri) }
    }

    ZoomedModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text("Background", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
            Spacer(Modifier.height(2.dp))
            Text(
                "Off, Blur, or replace with an image. Applies live during calls.",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textSecondary,
            )
            if (trouble && choice.mode != BackgroundMode.Off) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "This phone could not tell you apart from the room, so your whole picture is covered.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.amber,
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (mode in BackgroundMode.entries) {
                    ModeOption(mode.label, selected = choice.mode == mode, modifier = Modifier.weight(1f)) { store.setMode(mode) }
                }
            }
            Spacer(Modifier.height(20.dp))
            Text("Background image", style = MaterialTheme.typography.labelLarge, color = colors.textSecondary)
            Spacer(Modifier.height(8.dp))
            if (importFailed) {
                Text("That picture could not be used.", style = MaterialTheme.typography.bodyMedium, color = colors.amber)
                Spacer(Modifier.height(8.dp))
            }
            // The pictures that come with the app, the user's own one, then the way to choose another.
            val tiles: List<String?> = CallBackgroundStore.bundled.map { it.key } + listOfNotNull(own) + listOf(null)
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                for (row in tiles.chunked(TILES_PER_ROW)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        for (key in row) {
                            val tileModifier = Modifier.weight(1f)
                            if (key == null) {
                                ChooseOwnTile(tileModifier) {
                                    importFailed = false
                                    picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                }
                            } else {
                                val label = CallBackgroundStore.bundled.firstOrNull { it.key == key }?.label ?: "Your picture"
                                PictureTile(key, label, selected = choice.mode == BackgroundMode.Image && choice.picture == key, modifier = tileModifier) {
                                    store.setPicture(key)
                                }
                            }
                        }
                        // Keeps the last row's tiles as wide as the others.
                        repeat(TILES_PER_ROW - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

/** One of Off / Blur / Image: a painted ring, filled while it is the one in use, and its word. */
@Composable
private fun ModeOption(label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = TalqTheme.colors
    Row(
        modifier.clip(RoundedCornerShape(12.dp))
            .background(if (selected) colors.bgSelected else colors.bgSecondary)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(16.dp).clip(CircleShape).border(2.dp, if (selected) colors.accent else colors.textSecondary, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) StatusDisc(colors.accent, 8.dp)
        }
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PictureTile(key: String, label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val context = LocalContext.current
    val colors = TalqTheme.colors
    val thumb by produceState<ImageBitmap?>(null, key) {
        value = withContext(Dispatchers.IO) { CallBackgroundStore.decode(context, key, THUMB_EDGE_PX)?.asImageBitmap() }
    }
    Column(modifier.selectable(selected = selected, role = Role.RadioButton, onClick = onClick)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 10f).clip(RoundedCornerShape(8.dp)).background(colors.bgSecondary)
                .then(if (selected) Modifier.border(2.dp, colors.accent, RoundedCornerShape(8.dp)) else Modifier),
        ) {
            thumb?.let { Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            if (selected) {
                Box(Modifier.align(Alignment.TopEnd).padding(6.dp).size(14.dp).clip(CircleShape).background(colors.bgPrimary), contentAlignment = Alignment.Center) {
                    StatusDisc(colors.accent, 10.dp)
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(label, style = MaterialTheme.typography.bodySmall, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ChooseOwnTile(modifier: Modifier, onClick: () -> Unit) {
    val colors = TalqTheme.colors
    Column(modifier.clickable(onClickLabel = "Choose your own picture", onClick = onClick)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 10f).clip(RoundedCornerShape(8.dp)).background(colors.bgSecondary)
                .clearAndSetSemantics { },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.AddPhotoAlternate, contentDescription = null, tint = colors.textSecondary)
        }
        Spacer(Modifier.height(4.dp))
        Text("Choose your own…", style = MaterialTheme.typography.bodySmall, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private const val TILES_PER_ROW = 3
private const val THUMB_EDGE_PX = 320
