package talq.app.ui.chat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RectF
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import talq.app.R
import talq.app.appContainer
import talq.app.data.ChatPattern
import talq.app.theme.TalqTheme

/**
 * Seamless picture tiles behind a conversation's messages, shown at 360 dp and repeated across
 * the chat. Picked in Settings > Appearance > Chat background; Plain draws nothing. The tiles
 * stay faint so the bubbles, day rows and system lines remain easy to see.
 *
 * One tile per pattern, ink and density is baked once and repeated by a shader, regardless of
 * viewport size. Its origin is anchored to the window so layout changes do not move the pattern.
 */
@Composable
fun ChatBackground(modifier: Modifier = Modifier) {
    val pattern by LocalContext.current.appContainer.appearance.chatPattern.collectAsStateWithLifecycle()
    ChatBackground(pattern, modifier)
}

/**
 * [pattern] behind whatever comes after this in a Box; [strength] scales the ink and [tileSize] the
 * drawings (the small previews in Settings show more of the pattern at a smaller size).
 */
@Composable
fun ChatBackground(pattern: ChatPattern, modifier: Modifier = Modifier, strength: Float = 1f, tileSize: Dp = TILE) {
    if (pattern == ChatPattern.Plain) return
    val colors = TalqTheme.colors
    val ink = colors.textPrimary
    val alpha = ((if (colors.isLight) LIGHT_INK_ALPHA else DARK_INK_ALPHA) * strength).coerceAtMost(1f)
    val context = LocalContext.current
    val density = LocalDensity.current
    val tile = remember(pattern, ink, density, tileSize) {
        PatternTiles.get(pattern, ink, density, tileSize) { bake(PatternTiles.mask(context, pattern), ink, density, tileSize) }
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

/**
 * Scale the wrapped mask to a 360 dp tile in filtered steps of at most 2x, then paint it in
 * opaque [ink]. Opposite edges surround the source during scaling so filtering at the tile
 * boundary sees the pixels that will follow it in the repeated shader.
 */
private fun bake(mask: Bitmap, ink: Color, density: Density, tileSize: Dp): ImageBitmap {
    val target = with(density) { tileSize.toPx().roundToInt() }
    val width = mask.width
    val height = mask.height
    val pixels = IntArray(width * height)
    mask.getPixels(pixels, 0, width, 0, 0, width, height)
    val paddedWidth = width + 2 * WRAP_MARGIN
    val paddedHeight = height + 2 * WRAP_MARGIN
    val wrappedPixels = IntArray(paddedWidth * paddedHeight)
    for (y in 0 until paddedHeight) {
        val sourceY = (y - WRAP_MARGIN + height) % height
        for (x in 0 until paddedWidth) {
            val sourceX = (x - WRAP_MARGIN + width) % width
            wrappedPixels[y * paddedWidth + x] = pixels[sourceY * width + sourceX]
        }
    }
    val padded = Bitmap.createBitmap(paddedWidth, paddedHeight, Bitmap.Config.ARGB_8888)
    padded.setPixels(wrappedPixels, 0, paddedWidth, 0, 0, paddedWidth, paddedHeight)
    var scaled = padded
    var margin = WRAP_MARGIN
    try {
        while (scaled.width - 2 * margin > target * 2) {
            val next = Bitmap.createScaledBitmap(scaled, scaled.width / 2, scaled.height / 2, true)
            if (scaled !== padded) scaled.recycle()
            scaled = next
            margin /= 2
        }
        val tile = Bitmap.createBitmap(target, target, Bitmap.Config.ARGB_8888)
        val ratio = target.toFloat() / (scaled.width - 2 * margin)
        Canvas(tile).apply {
            drawBitmap(
                scaled,
                null,
                RectF(-margin * ratio, -margin * ratio, target + margin * ratio, target + margin * ratio),
                Paint(Paint.FILTER_BITMAP_FLAG),
            )
            drawColor(ink.copy(alpha = 1f).toArgb(), PorterDuff.Mode.SRC_IN)
        }
        return tile.asImageBitmap()
    } finally {
        scaled.recycle()
        if (scaled !== padded) padded.recycle()
    }
}

/** The last few tiles made (main thread): the chat, the pane beside the list and the previews in Settings share them. */
private object PatternTiles {
    private val tiles = LinkedHashMap<List<Any>, ImageBitmap>(8, 0.75f, true)
    private val masks = mutableMapOf<ChatPattern, Bitmap>()

    fun get(pattern: ChatPattern, ink: Color, density: Density, tileSize: Dp, make: () -> ImageBitmap): ImageBitmap {
        val key = listOf(pattern, ink, density.density, tileSize.value)
        tiles[key]?.let { return it }
        return make().also {
            tiles[key] = it
            while (tiles.size > MAX_TILES) tiles.remove(tiles.keys.first())
        }
    }

    fun mask(context: Context, pattern: ChatPattern): Bitmap = masks.getOrPut(pattern) {
        val resource = when (pattern) {
            ChatPattern.Festive -> R.drawable.chat_pattern_festive
            ChatPattern.Doodles -> R.drawable.chat_pattern_doodles
            ChatPattern.Nature -> R.drawable.chat_pattern_nature
            ChatPattern.Shapes -> R.drawable.chat_pattern_shapes
            ChatPattern.Plain -> error("Plain has no tile")
        }
        BitmapFactory.decodeResource(context.resources, resource, BitmapFactory.Options().apply { inScaled = false })
            ?: error("Could not decode chat pattern tile")
    }
}

/** How strongly the drawings show: a share of the theme's text colour over its ground. */
private const val DARK_INK_ALPHA = 0.055f
private const val LIGHT_INK_ALPHA = 0.07f

private val TILE = 360.dp

/** The tile of the small previews in Settings: smaller drawings, so a swatch shows several. */
val PREVIEW_TILE = 140.dp
private const val WRAP_MARGIN = 8
private const val MAX_TILES = 8   // the chat's tile and the four previews
