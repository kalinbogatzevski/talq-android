package talq.app.ui.chat

import androidx.compose.foundation.layout.Spacer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DirectionsBike
import androidx.compose.material.icons.automirrored.outlined.MenuBook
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
import androidx.compose.material.icons.outlined.EmojiNature
import androidx.compose.material.icons.outlined.Flight
import androidx.compose.material.icons.outlined.Icecream
import androidx.compose.material.icons.outlined.LocalPizza
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Pets
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material.icons.outlined.Terrain
import androidx.compose.material.icons.outlined.Waves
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
import androidx.compose.ui.geometry.Rect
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
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random
import talq.app.appContainer
import talq.app.data.ChatPattern
import talq.app.theme.TalqTheme

/**
 * The pattern behind a conversation's messages: small line drawings packed close over the chat's ground, so it
 * reads as a texture (not as things lying between the messages) and the conversation stands apart from the list
 * beside it. Picked in Settings > Appearance > Chat background; Plain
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
        remember(pattern, ink, density) { PatternTiles.get(pattern, ink, density) { bake(pattern, painters, ink, density) } }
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

/** The icons of a pattern, from the icon set the app already uses; empty = drawn here ([drawn]). */
private fun glyphsOf(pattern: ChatPattern): List<ImageVector> = when (pattern) {
    ChatPattern.Doodles -> listOf(
        Icons.Outlined.ChatBubbleOutline, Icons.Outlined.FavoriteBorder, Icons.Outlined.StarBorder,
        Icons.Outlined.LocalCafe, Icons.Outlined.MusicNote, Icons.Outlined.Call, Icons.Outlined.MailOutline,
        Icons.Outlined.PhotoCamera, Icons.Outlined.EmojiEmotions, Icons.Outlined.Lightbulb,
        Icons.Outlined.Headphones, Icons.Outlined.Cake, Icons.Outlined.Celebration, Icons.Outlined.Brush,
        Icons.Outlined.Mic, Icons.Outlined.AttachFile, Icons.Outlined.Pets, Icons.Outlined.LocalPizza,
        Icons.Outlined.Icecream, Icons.Outlined.SportsEsports, Icons.AutoMirrored.Outlined.MenuBook, Icons.Outlined.Palette,
        Icons.AutoMirrored.Outlined.DirectionsBike, Icons.Outlined.Flight,
    )
    ChatPattern.Nature -> listOf(
        Icons.Outlined.Spa, Icons.Outlined.LocalFlorist, Icons.Outlined.Park, Icons.Outlined.WbSunny,
        Icons.Outlined.Cloud, Icons.Outlined.NightsStay, Icons.Outlined.Grass, Icons.Outlined.WaterDrop,
        Icons.Outlined.Eco, Icons.Outlined.AcUnit, Icons.Outlined.FilterVintage, Icons.Outlined.BeachAccess,
        Icons.Outlined.Waves, Icons.Outlined.Terrain, Icons.Outlined.EmojiNature,
    )
    ChatPattern.Festive, ChatPattern.Shapes, ChatPattern.Plain -> emptyList()
}

/**
 * The tile: [COLUMNS] x [ROWS] cells, every other row shifted by half a cell, one drawing per cell, a little off
 * its centre, tilted and sized at random (the same every time: a fixed seed). Drawn opaque; the faintness is
 * applied when the tile is painted, so crossing strokes of one drawing do not darken where they meet.
 */
private fun bake(pattern: ChatPattern, painters: List<VectorPainter>, ink: Color, density: Density): ImageBitmap {
    val cell = with(density) { CELL.toPx() }
    val width = (cell * COLUMNS).roundToInt()
    val height = (cell * ROWS).roundToInt()
    val bitmap = ImageBitmap(width, height)
    val random = Random(SEED)
    val kinds = if (painters.isEmpty()) drawnKinds(pattern) else painters.size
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
                    if (painters.isEmpty()) drawn(pattern, kind, side, ink, stroke)
                    else with(painters[kind]) { draw(Size(side, side), colorFilter = tint) }
                }
            }
        }
    }
    return bitmap
}

private fun drawnKinds(pattern: ChatPattern): Int = if (pattern == ChatPattern.Festive) FESTIVE_KINDS else SHAPE_KINDS

private fun DrawScope.drawn(pattern: ChatPattern, kind: Int, side: Float, ink: Color, stroke: Float) {
    if (pattern == ChatPattern.Festive) drawFestive(kind, side, ink, stroke) else drawShape(kind, side, ink, stroke)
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

/**
 * The Festive pattern (Christmas), drawn here as line art in a [side] square (coordinates as shares of it): a tree, a bauble,
 * a candy cane, a star, a snowflake, a gift, a bell, a stocking, holly, a snowman, a mitten and a candle.
 */
private fun DrawScope.drawFestive(kind: Int, side: Float, ink: Color, stroke: Float) {
    val line = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
    fun p(x: Float, y: Float) = Offset(x * side, y * side)
    fun path(build: Path.() -> Unit) = drawPath(Path().apply(build), ink, style = line)
    fun Path.to(x: Float, y: Float) = lineTo(x * side, y * side)
    fun Path.from(x: Float, y: Float) = moveTo(x * side, y * side)
    fun Path.curve(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) =
        cubicTo(x1 * side, y1 * side, x2 * side, y2 * side, x3 * side, y3 * side)
    fun ring(x: Float, y: Float, r: Float) = drawCircle(ink, radius = r * side, center = p(x, y), style = line)
    fun dot(x: Float, y: Float, r: Float) = drawCircle(ink, radius = r * side, center = p(x, y))
    fun bar(x1: Float, y1: Float, x2: Float, y2: Float) = drawLine(ink, p(x1, y1), p(x2, y2), stroke, StrokeCap.Round)
    when (kind) {
        // Tree: three tiers and a trunk.
        0 -> {
            path {
                from(0.5f, 0.06f); to(0.29f, 0.36f); to(0.39f, 0.36f); to(0.21f, 0.6f); to(0.33f, 0.6f)
                to(0.15f, 0.84f); to(0.85f, 0.84f); to(0.67f, 0.6f); to(0.79f, 0.6f); to(0.61f, 0.36f)
                to(0.71f, 0.36f); close()
            }
            path { from(0.44f, 0.84f); to(0.44f, 0.95f); to(0.56f, 0.95f); to(0.56f, 0.84f) }
        }
        // Bauble: the ball, its cap and loop, a zigzag band.
        1 -> {
            ring(0.5f, 0.6f, 0.3f)
            path { from(0.42f, 0.31f); to(0.42f, 0.22f); to(0.58f, 0.22f); to(0.58f, 0.31f) }
            ring(0.5f, 0.15f, 0.06f)
            path { from(0.22f, 0.6f); to(0.33f, 0.52f); to(0.44f, 0.6f); to(0.56f, 0.52f); to(0.67f, 0.6f); to(0.78f, 0.52f) }
        }
        // Candy cane: its outline with the hook, and stripes across.
        2 -> {
            path {
                from(0.54f, 0.94f); to(0.54f, 0.32f)
                arcTo(Rect(p(0.3f, 0.2f), p(0.54f, 0.44f)), 0f, -180f, false)
                to(0.3f, 0.42f); to(0.18f, 0.42f); to(0.18f, 0.32f)
                arcTo(Rect(p(0.18f, 0.08f), p(0.66f, 0.56f)), 180f, 180f, false)
                to(0.66f, 0.94f); close()
            }
            for (y in listOf(0.52f, 0.66f, 0.8f)) bar(0.54f, y + 0.05f, 0.66f, y - 0.05f)
            bar(0.27f, 0.14f, 0.34f, 0.24f)
            bar(0.57f, 0.13f, 0.5f, 0.23f)
        }
        // Star: five points.
        3 -> path {
            for (i in 0 until 10) {
                val r = if (i % 2 == 0) 0.44f else 0.19f
                val a = -PI / 2 + i * PI / 5
                val x = 0.5f + r * cos(a).toFloat()
                val y = 0.54f + r * sin(a).toFloat()
                if (i == 0) from(x, y) else to(x, y)
            }
            close()
        }
        // Snowflake: six arms, each with a V near its end.
        4 -> for (i in 0 until 6) {
            val a = i * PI / 3
            val (cx, cy) = cos(a).toFloat() to sin(a).toFloat()
            bar(0.5f, 0.5f, 0.5f + 0.42f * cx, 0.5f + 0.42f * cy)
            for (turn in listOf(-0.7, 0.7)) {
                val b = a + turn
                val bx = 0.5f + 0.26f * cx
                val by = 0.5f + 0.26f * cy
                bar(bx, by, bx + 0.13f * cos(b).toFloat(), by + 0.13f * sin(b).toFloat())
            }
        }
        // Gift: box, lid, ribbon, bow.
        5 -> {
            drawRect(ink, topLeft = p(0.18f, 0.44f), size = Size(0.64f * side, 0.46f * side), style = line)
            drawRect(ink, topLeft = p(0.13f, 0.32f), size = Size(0.74f * side, 0.12f * side), style = line)
            bar(0.5f, 0.32f, 0.5f, 0.9f)
            path { from(0.5f, 0.32f); curve(0.3f, 0.06f, 0.14f, 0.26f, 0.5f, 0.32f) }
            path { from(0.5f, 0.32f); curve(0.7f, 0.06f, 0.86f, 0.26f, 0.5f, 0.32f) }
        }
        // Bell: the body, its clapper and hanger.
        6 -> {
            path {
                from(0.18f, 0.76f); curve(0.3f, 0.68f, 0.27f, 0.5f, 0.3f, 0.4f)
                curve(0.34f, 0.18f, 0.66f, 0.18f, 0.7f, 0.4f)
                curve(0.73f, 0.5f, 0.7f, 0.68f, 0.82f, 0.76f); close()
            }
            dot(0.5f, 0.84f, 0.06f)
            ring(0.5f, 0.15f, 0.05f)
        }
        // Stocking: the sock and its cuff.
        7 -> {
            path {
                from(0.38f, 0.1f); to(0.68f, 0.1f); to(0.68f, 0.56f)
                curve(0.68f, 0.7f, 0.6f, 0.8f, 0.48f, 0.86f)
                curve(0.34f, 0.93f, 0.16f, 0.92f, 0.15f, 0.79f)
                curve(0.14f, 0.68f, 0.28f, 0.63f, 0.38f, 0.56f); close()
            }
            bar(0.38f, 0.24f, 0.68f, 0.24f)
        }
        // Holly: two leaves and three berries.
        8 -> {
            path { from(0.5f, 0.5f); curve(0.36f, 0.22f, 0.14f, 0.2f, 0.06f, 0.34f); curve(0.2f, 0.4f, 0.28f, 0.6f, 0.5f, 0.5f) }
            path { from(0.5f, 0.5f); curve(0.64f, 0.22f, 0.86f, 0.2f, 0.94f, 0.34f); curve(0.8f, 0.4f, 0.72f, 0.6f, 0.5f, 0.5f) }
            dot(0.41f, 0.62f, 0.075f)
            dot(0.59f, 0.62f, 0.075f)
            dot(0.5f, 0.76f, 0.075f)
        }
        // Snowman: two balls, a hat, buttons.
        9 -> {
            ring(0.5f, 0.71f, 0.21f)
            ring(0.5f, 0.37f, 0.13f)
            bar(0.33f, 0.24f, 0.67f, 0.24f)
            path { from(0.4f, 0.24f); to(0.4f, 0.08f); to(0.6f, 0.08f); to(0.6f, 0.24f) }
            dot(0.5f, 0.63f, 0.03f)
            dot(0.5f, 0.75f, 0.03f)
        }
        // Mitten: the hand, the thumb, the cuff.
        10 -> {
            path {
                from(0.32f, 0.9f); to(0.32f, 0.4f); curve(0.32f, 0.12f, 0.74f, 0.12f, 0.74f, 0.4f)
                to(0.74f, 0.9f); close()
            }
            path { from(0.32f, 0.6f); curve(0.12f, 0.58f, 0.1f, 0.38f, 0.24f, 0.32f) }
            bar(0.32f, 0.76f, 0.74f, 0.76f)
        }
        // Candle: the candle and its flame.
        else -> {
            drawRect(ink, topLeft = p(0.38f, 0.42f), size = Size(0.24f * side, 0.5f * side), style = line)
            path { from(0.5f, 0.08f); curve(0.64f, 0.22f, 0.62f, 0.34f, 0.5f, 0.34f); curve(0.38f, 0.34f, 0.36f, 0.22f, 0.5f, 0.08f) }
        }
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

/** Close enough that the drawings read as one texture: about a drawing's width of room between two. */
private val CELL = 40.dp
private const val COLUMNS = 6
/** Even, so the half-cell shift of every other row lines up across the tile's top and bottom edge. */
private const val ROWS = 8
/** How far off its cell's centre a drawing may sit, as a share of the cell. */
private const val JITTER = 0.15f
private const val GLYPH_MIN_DP = 21f
private const val GLYPH_MAX_DP = 27f
/** Degrees either way. */
private const val MAX_TILT = 20f
private val SHAPE_STROKE = 1.8.dp
private const val SHAPE_KINDS = 8
private const val FESTIVE_KINDS = 12
private const val SEED = 20261206
private const val MAX_TILES = 4
