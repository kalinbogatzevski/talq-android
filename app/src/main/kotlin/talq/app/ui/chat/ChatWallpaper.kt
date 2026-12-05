package talq.app.ui.chat

import androidx.compose.foundation.layout.Spacer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AcUnit
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.BeachAccess
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.Cake
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Celebration
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Eco
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.FilterVintage
import androidx.compose.material.icons.outlined.Grass
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.LocalCafe
import androidx.compose.material.icons.outlined.LocalFlorist
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.NightsStay
import androidx.compose.material.icons.outlined.Park
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Spa
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.WaterDrop
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorPainter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import kotlin.random.Random
import talq.app.appContainer
import talq.app.data.ChatPattern
import talq.app.theme.TalqTheme

/**
 * The pattern behind a conversation's messages: small line drawings scattered over the chat's ground, so the
 * conversation stands apart from the list beside it. Picked in Settings > Appearance > Chat background; Plain
 * draws nothing. Faint on purpose: the bubbles, the day rows and the system lines stay what the eye finds first.
 *
 * Decided difference from TalQ for desktop, whose thread is flat (with a soft accent glow).
 *
 * One tile per pattern, ink and density, baked once and repeated by a shader: never per size (the keyboard
 * resizes the list on every frame of its animation). Each drawing goes into the tile at its place and one tile
 * over on every side, so a drawing that crosses an edge comes out whole on the other side. The tile is anchored
 * to the window, so the pattern stays put when a line opens above the list or the pane beside it is resized.
 */
@Composable
fun ChatBackground(modifier: Modifier = Modifier) {
    val pattern by LocalContext.current.appContainer.appearance.chatPattern.collectAsStateWithLifecycle()
    ChatBackground(pattern, modifier)
}

/** [pattern] behind whatever comes after this in a Box; [strength] scales the ink (the small previews in Settings). */
@Composable
fun ChatBackground(pattern: ChatPattern, modifier: Modifier = Modifier, strength: Float = 1f) {
    if (pattern == ChatPattern.Plain) return
    val colors = TalqTheme.colors
    val ink = colors.textPrimary
    val alpha = ((if (colors.isLight) LIGHT_INK_ALPHA else DARK_INK_ALPHA) * strength).coerceAtMost(1f)
    val density = LocalDensity.current
    val tile = key(pattern) {
        val painters = glyphsOf(pattern).map { rememberVectorPainter(it) }
        remember(pattern, ink, density) { PatternTiles.get(pattern, ink, density) { bake(painters, ink, density) } }
    }
    val brush = remember(tile) { ShaderBrush(ImageShader(tile, TileMode.Repeated, TileMode.Repeated)) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    Spacer(
        modifier
            .onPlaced { origin = it.positionInWindow() }
            .graphicsLayer()
            .drawBehind {
                val ox = origin.x.mod(tile.width.toFloat())
                val oy = origin.y.mod(tile.height.toFloat())
                translate(-ox, -oy) { drawRect(brush, topLeft = Offset(ox, oy), size = size, alpha = alpha) }
            },
    )
}

/** The drawings of a pattern; empty = [drawShape]'s own shapes. All from the icon set the app already uses. */
private fun glyphsOf(pattern: ChatPattern): List<ImageVector> = when (pattern) {
    ChatPattern.Doodles -> listOf(
        Icons.Outlined.ChatBubbleOutline, Icons.Outlined.FavoriteBorder, Icons.Outlined.StarBorder,
        Icons.Outlined.LocalCafe, Icons.Outlined.MusicNote, Icons.Outlined.Call, Icons.Outlined.MailOutline,
        Icons.Outlined.PhotoCamera, Icons.Outlined.EmojiEmotions, Icons.Outlined.Lightbulb,
        Icons.Outlined.Headphones, Icons.Outlined.Cake, Icons.Outlined.Celebration, Icons.Outlined.Brush,
        Icons.Outlined.Mic, Icons.Outlined.AttachFile,
    )
    ChatPattern.Nature -> listOf(
        Icons.Outlined.Spa, Icons.Outlined.LocalFlorist, Icons.Outlined.Park, Icons.Outlined.WbSunny,
        Icons.Outlined.Cloud, Icons.Outlined.NightsStay, Icons.Outlined.Grass, Icons.Outlined.WaterDrop,
        Icons.Outlined.Eco, Icons.Outlined.AcUnit, Icons.Outlined.FilterVintage, Icons.Outlined.BeachAccess,
    )
    ChatPattern.Shapes, ChatPattern.Plain -> emptyList()
}

/**
 * The tile: [COLUMNS] x [ROWS] cells, every other row shifted by half a cell, one drawing per cell, a little off
 * its centre, tilted and sized at random (the same every time: a fixed seed). Drawn opaque; the faintness is
 * applied when the tile is painted, so crossing strokes of one drawing do not darken where they meet.
 */
private fun bake(painters: List<VectorPainter>, ink: Color, density: Density): ImageBitmap {
    val cell = with(density) { CELL.toPx() }
    val width = (cell * COLUMNS).roundToInt()
    val height = (cell * ROWS).roundToInt()
    val bitmap = ImageBitmap(width, height)
    val random = Random(SEED)
    val kinds = if (painters.isEmpty()) SHAPE_KINDS else painters.size
    val order = List(COLUMNS * ROWS) { it % kinds }.shuffled(random)
    val tint = ColorFilter.tint(ink)
    val stroke = with(density) { SHAPE_STROKE.toPx() }
    CanvasDrawScope().draw(density, LayoutDirection.Ltr, Canvas(bitmap), Size(width.toFloat(), height.toFloat())) {
        for (row in 0 until ROWS) for (column in 0 until COLUMNS) {
            val shift = if (row % 2 == 1) 0.5f else 0f
            val cx = (column + 0.5f + shift + (random.nextFloat() - 0.5f) * JITTER) * cell
            val cy = (row + 0.5f + (random.nextFloat() - 0.5f) * JITTER) * cell
            val side = with(density) { (GLYPH_MIN_DP + random.nextFloat() * (GLYPH_MAX_DP - GLYPH_MIN_DP)).dp.toPx() }
            val tilt = (random.nextFloat() - 0.5f) * 2f * MAX_TILT
            val kind = order[row * COLUMNS + column]
            for (dx in -1..1) for (dy in -1..1) {
                withTransform({
                    translate(cx + dx * width - side / 2f, cy + dy * height - side / 2f)
                    rotate(tilt, pivot = Offset(side / 2f, side / 2f))
                }) {
                    if (painters.isEmpty()) drawShape(kind, side, ink, stroke)
                    else with(painters[kind]) { draw(Size(side, side), colorFilter = tint) }
                }
            }
        }
    }
    return bitmap
}

/** The Shapes pattern: plain geometric line drawings, in a [side] square. */
private fun DrawScope.drawShape(kind: Int, side: Float, ink: Color, stroke: Float) {
    val line = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val mid = side / 2f
    when (kind) {
        0 -> drawCircle(ink, radius = side * 0.32f, center = Offset(mid, mid), style = line)
        1 -> {
            drawLine(ink, Offset(side * 0.22f, mid), Offset(side * 0.78f, mid), stroke, StrokeCap.Round)
            drawLine(ink, Offset(mid, side * 0.22f), Offset(mid, side * 0.78f), stroke, StrokeCap.Round)
        }
        2 -> drawPath(
            Path().apply { moveTo(mid, side * 0.18f); lineTo(side * 0.84f, side * 0.78f); lineTo(side * 0.16f, side * 0.78f); close() },
            ink, style = line,
        )
        3 -> drawPath(
            Path().apply {
                moveTo(side * 0.06f, mid)
                quadraticTo(side * 0.21f, side * 0.24f, side * 0.36f, mid)
                quadraticTo(side * 0.51f, side * 0.76f, side * 0.66f, mid)
                quadraticTo(side * 0.81f, side * 0.24f, side * 0.94f, mid)
            },
            ink, style = line,
        )
        4 -> for (k in 0..2) drawCircle(ink, radius = stroke * 1.4f, center = Offset(side * (0.25f + 0.25f * k), mid))
        5 -> drawRoundRect(
            ink, topLeft = Offset(side * 0.22f, side * 0.22f), size = Size(side * 0.56f, side * 0.56f),
            cornerRadius = CornerRadius(side * 0.12f), style = line,
        )
        6 -> drawArc(
            ink, startAngle = 180f, sweepAngle = 180f, useCenter = false,
            topLeft = Offset(side * 0.16f, side * 0.3f), size = Size(side * 0.68f, side * 0.68f), style = line,
        )
        else -> drawPath(
            Path().apply {
                moveTo(side * 0.1f, side * 0.62f)
                lineTo(side * 0.3f, side * 0.38f); lineTo(side * 0.5f, side * 0.62f)
                lineTo(side * 0.7f, side * 0.38f); lineTo(side * 0.9f, side * 0.62f)
            },
            ink, style = line,
        )
    }
}

/** The last few tiles made (main thread): the chat, the pane beside the list and the previews in Settings share them. */
private object PatternTiles {
    private val tiles = LinkedHashMap<Triple<ChatPattern, Color, Float>, ImageBitmap>(8, 0.75f, true)

    fun get(pattern: ChatPattern, ink: Color, density: Density, make: () -> ImageBitmap): ImageBitmap {
        val key = Triple(pattern, ink, density.density)
        tiles[key]?.let { return it }
        return make().also {
            tiles[key] = it
            while (tiles.size > MAX_TILES) tiles.remove(tiles.keys.first())
        }
    }
}

/** How strongly the drawings show: a share of the theme's text colour over its ground. */
private const val DARK_INK_ALPHA = 0.055f
private const val LIGHT_INK_ALPHA = 0.07f

private val CELL = 64.dp
private const val COLUMNS = 4
/** Even, so the half-cell shift of every other row lines up across the tile's top and bottom edge. */
private const val ROWS = 6
/** How far off its cell's centre a drawing may sit, as a share of the cell. */
private const val JITTER = 0.3f
private const val GLYPH_MIN_DP = 22f
private const val GLYPH_MAX_DP = 30f
/** Degrees either way. */
private const val MAX_TILT = 24f
private val SHAPE_STROKE = 1.8.dp
private const val SHAPE_KINDS = 8
private const val SEED = 20261206
private const val MAX_TILES = 4
