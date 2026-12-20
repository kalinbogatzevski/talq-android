package talq.app.ui.adaptive

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.State
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.min
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import kotlinx.coroutines.flow.emptyFlow
import talq.app.data.AppearanceStore
import talq.app.theme.TalqTheme
import talq.core.model.ListMode
import talq.core.model.PaneLayout
import talq.core.model.PaneWidths
import talq.core.model.paneLayout

/** A window at least this wide shows the conversation list beside the open conversation... */
val TwoPaneMinWidth = 600.dp

/**
 * ...when it is also at least this tall: a phone turned sideways (wide but short) keeps the
 * phone layout. Taken from the configuration, which the on-screen keyboard does not change.
 */
const val TWO_PANE_MIN_HEIGHT_DP = 480

/**
 * True below a [TwoPane] that shows both panes (a tablet, an unfolded phone, a wide window):
 * the list is already on screen, so the conversation needs no back arrow, and its messages may
 * be wider.
 */
val LocalTwoPane = compositionLocalOf { false }

/** Which open conversations have topics, as their screens know it (token -> yes or no). */
/**
 * The open conversation's topics as its screen has them, for the conversation list to show under its row ([TopicView.List]);
 * null while they are shown elsewhere.
 */
class ListTopics(
    val token: String,
    val chips: List<talq.app.ui.room.StripChip>,
    val selected: talq.app.ui.room.RoomTab?,
    val onPick: (talq.app.ui.room.RoomTab) -> Unit,
    val onMenu: (talq.app.ui.room.RoomTab) -> Unit,
    val onNew: (() -> Unit)?,
)

val LocalListTopics = staticCompositionLocalOf<androidx.compose.runtime.MutableState<ListTopics?>> { mutableStateOf(null) }

val LocalRoomTopics = staticCompositionLocalOf<SnapshotStateMap<String, Boolean>> { mutableStateMapOf() }

/**
 * The place for the open conversation's topics beside its messages, which its own screen draws.
 * [fits]: there is room for it, if it is chosen; [on]: it is shown; [width]: its full width; [share]: how much of it is
 * out, 0 to 1 (it slides together with the list).
 */
class TopicColumnPlace(val fits: Boolean, val on: Boolean, val width: Dp, val share: State<Float>)

val LocalTopicColumn = compositionLocalOf<TopicColumnPlace?> { null }

/** The list beside the conversation is icons just now: what it would say in words has to be said beside it. */
val LocalListIsIcons = compositionLocalOf { false }

/**
 * The conversation list as it is to be drawn. [rail]: icons and counters only. [strip]: how much of the folders' strip
 * before it is out, 0 to 1 (null: it has none). [over]: whole for the moment, over what stands beside the icons, until
 * [onClose] or, to stay, [onPin]. [onShrink]: makes it icons; null without a button for it.
 */
class ListPane(
    val rail: Boolean,
    val strip: State<Float>?,
    val over: Boolean,
    val onOpen: () -> Unit,
    val onClose: () -> Unit,
    val onPin: () -> Unit,
    val onShrink: (() -> Unit)?,
)

/** The two lists slide past each other in this time (at once where the phone has animations off). */
const val PANE_MILLIS = 260

private val RailWidth = PaneWidths.RAIL.dp
val FolderStripWidth = PaneWidths.STRIP.dp

/** What of the conversation stays in sight beside a list that lies over it: a place to tap it away. */
private val BesideOpenList = 56.dp

/** A list at least this wide has a button that makes it icons. */
private val ShrinkButtonMin = 340.dp

/** Dragged this far past its narrowest, the list becomes icons. */
private val DragToRail = 64.dp

private val ListMin = 280.dp
/** How far the list gives way in the narrowest two-pane windows, so the conversation keeps [DetailMin]. */
private val ListFloor = 240.dp
private val ListMax = 560.dp
private val DetailMin = 320.dp
private val Gap = 24.dp
private val Step = 40.dp

/**
 * The conversation list beside [detail] when the window is at least [TwoPaneMinWidth] wide and
 * [TWO_PANE_MIN_HEIGHT_DP] tall and [enabled]; otherwise [detail] alone, full size. [detail] keeps its place in the composition
 * either way, so folding, unfolding or resizing keeps everything in it (the open chat, its tab,
 * its draft).
 *
 * The list is as wide as it was last dragged to (kept in [store]), within 280 to 560 dp and
 * always leaving 320 dp for [detail] (in the narrowest windows the list gives way, down to 256 dp
 * at 600 dp, and cannot be dragged). On a foldable held half open like a book,
 * the divider sits on the hinge instead and does not move.
 *
 * The list can be a strip of icons and counters ([ListMode], [paneLayout]): by default while the topics of the open
 * conversation ([openToken]) stand beside its messages ([wantsColumn]). Made icons by hand, it is so until another
 * conversation is opened; pinned, it is whole beside every one ([AppearanceStore.pinList]). From the icons it opens over
 * the panes beside them, which keep their places; [onListClosed] tells when that ends. With [folders] their strip stands
 * before the icons, where there is room. [screen] (what is on top in [detail]) and [request] (it is to show something in
 * the open conversation): a new one of either closes the opened list, which would lie over it. [searching]: a search is typed in the list, which stays whole then, and also
 * once the search is emptied, so its field does not go away under the fingers. [noRows]: the list has only a line to
 * say, which needs the room.
 */
@Composable
fun TwoPane(
    enabled: Boolean,
    store: AppearanceStore,
    openToken: String?,
    wantsColumn: Boolean,
    /** The open conversation's topics go under it in the list: beside it only while the list is icons by choice. */
    topicsInList: Boolean = false,
    searching: Boolean,
    noRows: Boolean,
    folders: Boolean,
    screen: String?,
    request: Any?,
    onListClosed: () -> Unit,
    list: @Composable (ListPane) -> Unit,
    detail: @Composable () -> Unit,
) {
    val activity = LocalActivity.current
    val layout by remember(activity) {
        activity?.let { WindowInfoTracker.getOrCreate(it).windowLayoutInfo(it) } ?: emptyFlow()
    }.collectAsState(initial = null)
    val hinge = layout?.displayFeatures?.filterIsInstance<FoldingFeature>()?.firstOrNull {
        it.isSeparating && it.orientation == FoldingFeature.Orientation.VERTICAL
    }
    var originX by remember { mutableFloatStateOf(0f) }
    var preferred by remember { mutableStateOf(store.listPaneWidthDp.dp) }
    // Where the divider was dragged to, also past the list's narrowest.
    var dragged by remember { mutableStateOf<Dp?>(null) }
    // With its conversation ("1token" = icons, "0token" = whole): after a turn of the screen the conversation is known a
    // moment later than this, and one that was left on the way must not bring its choice back.
    var handed by rememberSaveable { mutableStateOf<String?>(null) }
    var searchedIn by rememberSaveable { mutableStateOf<String?>(null) }
    val here = openToken.orEmpty()
    LaunchedEffect(openToken) {
        if (openToken == null) return@LaunchedEffect
        if (handed?.drop(1) != here) handed = null
        if (searchedIn != here) searchedIn = null
    }
    // The conversation it was opened over the icons for: another one, however it was opened, has it closed again.
    var openedFor by rememberSaveable { mutableStateOf<String?>(null) }
    val opened = openedFor == here
    val listClosed by rememberUpdatedState(onListClosed)
    fun close() {
        if (openedFor == null) return
        openedFor = null
        listClosed()
    }
    // The screen it was opened beside, saved like it: right after a turn of the device [screen] is not known yet.
    var openedBeside by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(here, screen) {
        if (openedFor != null && (openedFor != here || (screen != null && openedBeside != null && screen != openedBeside))) close()
    }
    LaunchedEffect(request) { if (request != null) close() }
    val searchingWhole = searching && openedFor == null
    SideEffect { if (searchingWhole && searchedIn != here) searchedIn = here }
    val byHand = handed?.takeIf { it.drop(1) == here }?.startsWith("1") ?: if (searchedIn == here) false else null
    fun byHand(icons: Boolean) {
        handed = (if (icons) "1" else "0") + here
    }
    val mode by store.listMode.collectAsStateWithLifecycle()
    val density = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val tallEnough = LocalConfiguration.current.screenHeightDp >= TWO_PANE_MIN_HEIGHT_DP

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .onGloballyPositioned { originX = it.positionInWindow().x },
    ) {
        val total = maxWidth
        val wide = enabled && tallEnough && total >= TwoPaneMinWidth
        // The hinge, measured from the start edge of this layout (the list's side).
        val hingeStart: Dp? = hinge?.let {
            with(density) {
                if (rtl) total - (it.bounds.right - originX).toDp() else (it.bounds.left - originX).toDp()
            }
        }?.takeIf { it > 0.dp && it < total }
        val hingeWidth = hinge?.let { with(density) { it.bounds.width().toDp() } } ?: 0.dp
        val gap = if (hingeStart != null) max(Gap, hingeWidth) else Gap
        val room = total - gap - DetailMin
        val lower = max(ListFloor, min(ListMin, room))
        val upper = max(lower, min(ListMax, room))
        val listWidth = when (hingeStart) {
            null -> preferred.coerceIn(lower, upper)
            else -> (hingeStart + hingeWidth / 2 - gap / 2).coerceIn(0.dp, total - gap)
        }
        val canDrag = hingeStart == null && upper > lower
        val currentLower by rememberUpdatedState(lower)
        val currentUpper by rememberUpdatedState(upper)

        val keep = searchingWhole || noRows || hingeStart != null
        val strip = folders && PaneWidths.stripFits(total.value)
        // In the list beside a whole list; the column only beside the icons.
        val wantsColumn = wantsColumn || (topicsInList && !keep && (byHand ?: (mode == ListMode.Icons)))
        val railWidth = if (strip) RailWidth + FolderStripWidth else RailWidth
        fun layoutWith(column: Boolean) =
            paneLayout(total.value, (listWidth + gap).value, mode, byHand, column, keep, railWidth.value)
        val panes = if (wide) layoutWith(wantsColumn) else PaneLayout(rail = false, column = false)
        val railed by animateFloatAsState(if (panes.rail) 1f else 0f, tween(PANE_MILLIS), label = "list")
        val stripShare = animateFloatAsState(if (panes.rail && strip) 1f else 0f, tween(PANE_MILLIS), label = "folders")
        val over = wide && panes.rail && opened
        val overShare by animateFloatAsState(if (over) 1f else 0f, tween(PANE_MILLIS), label = "over")
        // No icons any more (pinned, another width): it is whole by itself now, with what is searched in it.
        LaunchedEffect(wide, panes.rail) { if (!wide || !panes.rail) openedFor = null }
        fun shrink() {
            if (mode == ListMode.Full) store.unpinList()
            byHand(icons = true)
        }
        val columnShare = animateFloatAsState(if (panes.column) 1f else 0f, tween(PANE_MILLIS), label = "topics")
        val place = if (!wide) null else TopicColumnPlace(
            fits = layoutWith(true).column,
            on = panes.column,
            width = PaneWidths.column(total.value, if (panes.rail) railWidth.value else (listWidth + gap).value).dp,
            share = columnShare,
        )

        CompositionLocalProvider(LocalTwoPane provides wide, LocalTopicColumn provides place, LocalListIsIcons provides panes.rail) {
            // The list is drawn after the conversation, over the place kept for it here: opened from the icons it covers more.
            val listPlace = lerp(listWidth, railWidth, railed)
            Row(Modifier.fillMaxSize()) {
                if (wide) {
                    Spacer(Modifier.width(listPlace))
                    PaneDivider(
                        width = lerp(gap, 1.dp, railed),
                        canDrag = canDrag && !panes.rail,
                        reverse = rtl,
                        onDrag = { delta ->
                            val to = (dragged ?: preferred.coerceIn(currentLower, currentUpper)) + with(density) { delta.toDp() }
                            dragged = to
                            preferred = to.coerceIn(currentLower, currentUpper)
                        },
                        onStep = { step ->
                            val to = (listWidth + step).coerceIn(currentLower, currentUpper)
                            val moved = to != listWidth
                            if (moved) {
                                preferred = to
                                store.setListPaneWidthDp(to.value)
                            }
                            moved
                        },
                        onDragStopped = {
                            val to = dragged
                            dragged = null
                            if (to != null && to < currentLower - DragToRail && !keep) {
                                // The width from before is what the list comes back to.
                                preferred = store.listPaneWidthDp.dp
                                shrink()
                            } else {
                                store.setListPaneWidthDp(preferred.value)
                            }
                        },
                    )
                }
                // Always called here, at this one place: see the header.
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .then(
                            if (wide) Modifier.consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.Start))
                            else Modifier,
                        ),
                ) { detail() }
            }
            if (wide) {
                // What stands beside it waits: dimmed, so it is plain that a tap there only closes the list.
                if (overShare > 0f) Box(Modifier.fillMaxSize().graphicsLayer { alpha = overShare }.background(Color.Black.copy(alpha = 0.32f)))
                if (over) {
                    Box(
                        Modifier.fillMaxSize().semantics { contentDescription = "Close the list" }
                            .clickable(interactionSource = null, indication = null, role = Role.Button) { close() },
                    )
                    BackHandler { close() }
                }
                val column = place?.width?.takeIf { panes.column } ?: 0.dp
                // Over the topics it covers exactly them, and the line before them.
                val openWidth = min(max(listWidth + (if (strip) FolderStripWidth else 0.dp), railWidth + 1.dp + column), total - BesideOpenList)
                Box(
                    Modifier
                        .width(lerp(listPlace, openWidth, overShare))
                        .fillMaxHeight()
                        .then(if (overShare > 0f) Modifier.shadow(8.dp) else Modifier)
                        .clipToBounds()
                        .background(MaterialTheme.colorScheme.background)
                        // The system bars at the far edge belong to the other pane.
                        .consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.End)),
                ) {
                    list(
                        ListPane(
                            rail = panes.rail && !over,
                            strip = stripShare.takeIf { strip },
                            over = over,
                            onOpen = {
                                openedFor = here
                                openedBeside = screen
                            },
                            onClose = ::close,
                            onPin = {
                                handed = null
                                store.pinList()
                            },
                            onShrink = if (!keep && !panes.rail && (listWidth >= ShrinkButtonMin || mode == ListMode.Full)) ::shrink else null,
                        ),
                    )
                }
            }
        }
    }
}

/** The line between the panes, with a grip to drag it (and two TalkBack actions to move it). */
@Composable
private fun PaneDivider(
    width: Dp,
    canDrag: Boolean,
    reverse: Boolean,
    onDrag: (Float) -> Unit,
    /** Moves the divider by the step; false when it is already at that end. */
    onStep: (Dp) -> Boolean,
    onDragStopped: () -> Unit,
) {
    val colors = TalqTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val dragging by interaction.collectIsDraggedAsState()
    val drag = rememberDraggableState(onDrag)
    Box(
        modifier = Modifier
            .width(width)
            .fillMaxHeight()
            .then(
                if (!canDrag) Modifier else Modifier
                    .draggable(
                        state = drag,
                        orientation = Orientation.Horizontal,
                        interactionSource = interaction,
                        reverseDirection = reverse,
                        onDragStopped = { onDragStopped() },
                    )
                    .semantics {
                        contentDescription = "Divider between the conversation list and the conversation"
                        customActions = listOf(
                            CustomAccessibilityAction("Make the list wider") { onStep(Step) },
                            CustomAccessibilityAction("Make the list narrower") { onStep(-Step) },
                        )
                    },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.width(1.dp).fillMaxHeight().background(colors.divider))
        if (canDrag) {
            Box(
                Modifier
                    .size(width = 4.dp, height = 40.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(if (dragging) colors.textSecondary else colors.textMuted),
            )
        }
    }
}
