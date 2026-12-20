package talq.app.ui.chatlist

import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.FormatListBulleted
import androidx.compose.material.icons.filled.PriorityHigh
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import talq.app.data.AppearanceStore.Companion.ALL_FOLDERS
import talq.app.status.OwnStatusUi
import talq.app.theme.TalqTheme
import talq.app.ui.adaptive.FolderStripWidth
import talq.app.ui.common.StatusAvatar
import talq.app.ui.common.onSecondaryClick
import talq.core.folders.FolderIcon
import talq.core.folders.FolderRollup
import talq.core.folders.rollupShowsBadge
import talq.core.repo.TalkSession

/** One folder in the strip. [id]: the folder's, empty for "Other", [ALL_FOLDERS] for all conversations. */
internal class StripFolder(val id: String, val name: String, val icon: ImageVector, val rollup: FolderRollup, /** A message in it waits for the user: not sent. */ val failed: Boolean)

internal val AllFoldersIcon: ImageVector get() = Icons.Outlined.Forum
internal val OtherFolderIcon: ImageVector get() = Icons.AutoMirrored.Outlined.FormatListBulleted

internal fun FolderIcon.image(): ImageVector = when (this) {
    FolderIcon.Folder -> Icons.Outlined.Folder
    FolderIcon.Work -> Icons.Outlined.WorkOutline
    FolderIcon.People -> Icons.Outlined.Group
    FolderIcon.Support -> Icons.Outlined.HeadsetMic
    FolderIcon.Home -> Icons.Outlined.Home
    FolderIcon.Heart -> Icons.Outlined.FavoriteBorder
    FolderIcon.Star -> Icons.Outlined.StarOutline
    FolderIcon.Globe -> Icons.Outlined.Language
    FolderIcon.Repair -> Icons.Outlined.Build
    FolderIcon.Code -> Icons.Outlined.Code
    FolderIcon.Shop -> Icons.Outlined.ShoppingBag
    FolderIcon.Card -> Icons.Outlined.CreditCard
    FolderIcon.School -> Icons.Outlined.School
    FolderIcon.Travel -> Icons.Outlined.Flight
    FolderIcon.Sport -> Icons.Outlined.SportsSoccer
    FolderIcon.Music -> Icons.Outlined.MusicNote
    FolderIcon.Games -> Icons.Outlined.SportsEsports
    FolderIcon.Flag -> Icons.Outlined.Flag
    FolderIcon.Idea -> Icons.Outlined.Lightbulb
    FolderIcon.Calendar -> Icons.Outlined.CalendarMonth
}

/**
 * The folders as a strip before the icons of their conversations, as TalQ for desktop's: the own picture on top, the
 * settings at the foot, always in reach. [shown]: the folder whose conversations stand beside it; [openIn]: the one the
 * open conversation is in (null: none is open), marked while another is shown. A tap picks, touch and hold opens the
 * folder's menu.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FolderStrip(
    session: TalkSession,
    status: OwnStatusUi,
    onSetStatus: (() -> Unit)?,
    folders: List<StripFolder>,
    shown: String,
    openIn: String?,
    onPick: (String) -> Unit,
    onMenu: (String) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = TalqTheme.colors
    Column(
        // At its full width whatever of it is out: nothing in it moves while it slides.
        modifier.requiredWidth(FolderStripWidth).fillMaxHeight().background(colors.bgSidebar)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start)),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.height(64.dp), contentAlignment = Alignment.Center) { OwnPicture(session, status, onSetStatus, colors.bgSidebar) }
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            for (folder in folders) {
                val on = folder.id == shown
                val ink = if (on) colors.accentSoftInk else colors.textSecondary
                val r = folder.rollup
                val menu: (() -> Unit)? = if (folder.id.isEmpty() || folder.id == ALL_FOLDERS) null else ({ onMenu(folder.id) })
                Box(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                    Column(
                        Modifier.fillMaxWidth().heightIn(min = 60.dp).clip(RoundedCornerShape(12.dp))
                            .background(if (on) colors.accentSoft else Color.Transparent)
                            .semantics { if (on) stateDescription = "Shown" }
                            .onSecondaryClick(menu)
                            .combinedClickable(
                                role = Role.Button, onClickLabel = "Open the folder",
                                onLongClickLabel = if (menu != null) "Folder menu" else null, onLongClick = menu,
                                onClick = { onPick(folder.id) },
                            )
                            .semantics {
                                contentDescription = listOf(folder.name, if (folder.failed) "Not sent" else "", unreadWords(r.unread, r.mention, r.directMention, muted = r.muted))
                                    .filter { it.isNotEmpty() }.joinToString(", ")
                            }
                            .padding(vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(folder.icon, contentDescription = null, tint = ink, modifier = Modifier.size(24.dp))
                        Text(
                            // Small enough for a word of nine letters or so in one line.
                            folder.name, style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, letterSpacing = 0.sp, lineHeight = 14.sp), color = ink,
                            fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                            textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 4.dp).clearAndSetSemantics { },
                        )
                    }
                    // "All" would only repeat the folders' sums, but for a mention.
                    val ring = if (on) colors.accentSoft else colors.bgSidebar
                    if (folder.id != ALL_FOLDERS || r.mention) GlyphBadge(r, ring, number = folder.id != ALL_FOLDERS)
                    if (folder.failed) FailedMark(ring, Modifier.align(Alignment.TopCenter).offset(x = (-18).dp, y = 1.dp))
                    if (!on && shown != ALL_FOLDERS && folder.id == openIn) {
                        Box(Modifier.align(Alignment.CenterStart).size(width = 3.dp, height = 24.dp).clip(CircleShape).background(colors.accent))
                    }
                }
            }
        }
        IconButton(onClick = onOpenSettings, modifier = Modifier.padding(vertical = 4.dp)) {
            Icon(Icons.Outlined.Settings, contentDescription = "Settings", tint = colors.textSecondary)
        }
    }
}

/** "!": a message that was not sent waits for the user. */
@Composable
internal fun FailedMark(ring: Color, modifier: Modifier = Modifier) {
    val colors = TalqTheme.colors
    Box(
        modifier.clearAndSetSemantics { }.clip(CircleShape).background(ring).padding(1.5.dp).size(16.dp).clip(CircleShape).background(colors.danger),
        contentAlignment = Alignment.Center,
    ) { Icon(Icons.Filled.PriorityHigh, contentDescription = null, tint = colors.inkOn(colors.danger), modifier = Modifier.size(11.dp)) }
}

/**
 * A folder's unread number at the upper end of its glyph, which stands in the middle of the place this is put in: wide
 * numbers grow to the end and stop at the edge, and never move the glyph. [ring]: the ground it lies on.
 */
@Composable
internal fun GlyphBadge(rollup: FolderRollup, ring: Color, /** Without it only the "@" of a mention. */ number: Boolean = true) {
    val loud = rollupShowsBadge(rollup)
    val count = if (loud) rollup.unread else rollup.muted
    if (count <= 0) return
    Box(
        Modifier.clearAndSetSemantics { }
            .layout { measurable, constraints ->
                val badge = measurable.measure(Constraints())
                val across = constraints.maxWidth
                layout(across, 0) { badge.placeRelative(minOf(across / 2 + 6.dp.roundToPx(), across - badge.width).coerceAtLeast(0), 0) }
            }
            .clip(CircleShape).background(ring).padding(1.5.dp),
    ) {
        // Smaller than a conversation's: the glyph under it is half as large as a picture, and must stay to be seen.
        val colors = TalqTheme.colors
        val fill = if (loud) colors.unreadFill(rollup.mention, rollup.directMention) else colors.mutedFill
        Box(
            Modifier.defaultMinSize(minWidth = 18.dp, minHeight = 18.dp).clip(CircleShape).background(fill).padding(horizontal = 5.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                (if (loud && rollup.mention) "@" else "") + if (!number) "" else if (count > 99) "99+" else "$count", maxLines = 1, color = colors.inkOn(fill),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp, lineHeight = 14.sp, letterSpacing = 0.sp), fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

/** The own picture with its status; a tap opens what sets both. */
@Composable
internal fun OwnPicture(session: TalkSession, status: OwnStatusUi, onSetStatus: (() -> Unit)?, ground: Color) {
    Box(
        Modifier.size(48.dp).clip(CircleShape).then(
            if (onSetStatus == null) Modifier
            else Modifier.clickable(role = Role.Button, onClickLabel = "Set your status or picture", onClick = onSetStatus),
        ),
        contentAlignment = Alignment.Center,
    ) {
        StatusAvatar(
            url = session.client.userAvatarUrl(session.user.userId, 128, !TalqTheme.colors.isLight),
            authorization = session.client.authorizationHeader,
            name = session.user.displayName.ifEmpty { session.user.userId },
            ring = ground,
            size = 36.dp,
            presence = if (status.available && status.loaded) status.status.status else "",
            everyState = true,
        )
    }
}
