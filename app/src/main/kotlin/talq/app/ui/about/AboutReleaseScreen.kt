package talq.app.ui.about

import androidx.compose.foundation.layout.defaultMinSize
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random
import talq.app.BuildConfig
import talq.app.R
import talq.app.appName
import talq.app.theme.TalqTheme

/**
 * The story behind the release's codename ([BuildConfig.CODENAME]), as TalQ for desktop tells it. Changes with the
 * codename and the picture (res/drawable-nodpi/whats_new_picture.jpg, the picture What's New shows for this release line).
 */
private const val RELEASE_STORY =
    "Surva (\u0421\u0443\u0440\u0432\u0430), the Bulgarian New Year greeting. On 1 January children go from house to house " +
        "with a survachka, a cornel branch decorated with popcorn, dried fruit and coloured wool, and tap everyone on the " +
        "back with it, wishing them health and a good year: \u201cSurva, surva godina!\u201d A name for a release in which " +
        "TalQ too can visit more than one house: several accounts, one app."

private const val FESTIVAL_URL = "https://surva.org"
private const val UNESCO_URL = "https://ich.unesco.org/en/RL/surova-folk-feast-in-pernik-region-00968"

private const val SOURCE_URL = "https://github.com/kalinbogatzevski/talq-android"
private const val RELEASES_URL = "https://github.com/kalinbogatzevski/talq-android/releases"
private const val CREDITS_URL = "https://github.com/kalinbogatzevski/talq-android/blob/main/THIRD-PARTY-NOTICES.md"
private const val LICENCE_URL = "https://github.com/kalinbogatzevski/talq-android/blob/main/LICENSE"
private const val UNIVERSE_URL = "https://universe.ispcq.com"
private const val ISPCQ_URL = "https://ispcq.com"

/** Where the two years stand, in units of a 380 x 280 picture (desktop's SplashArt.h). */
private const val PAIR_TOP = 212f
private const val PAIR_HIGH = 38f
private const val PAIR_SWING = 3f
private const val PAIR_GAP = 5f

/** The picture's own shape (1520 x 1120), as desktop's 380 x 280 splash. */
private const val PICTURE_RATIO = 1520f / 1120f

/** Light ink over the picture, the same on every theme: the picture is dark in its centre whatever the theme. */
private val PictureInk = Color(0xFFF4EFE8)
private val PictureInkSoft = Color(0xFFD9D2C8)
private val PictureShadow = Shadow(Color(0xB3000000), Offset(0f, 2f), 8f)

/**
 * "About this release": the release's picture with the app's mark, name and version in its dark centre and a gentle
 * snowfall over it, then the codename, its story and the links. Opened from the codename chip in the conversation
 * list's header ([ReleaseChip]) and from Settings > About.
 *
 * The whole page scrolls, so a phone held sideways (or a large interface size) reaches every line. The snow and the
 * stars only move while the screen is resumed, and not at all when the phone's "Remove animations" is on (animator
 * duration scale 0): then they are drawn still.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutReleaseScreen(onBack: () -> Unit) {
    val colors = TalqTheme.colors
    val context = LocalContext.current
    val appName = appName()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("About this release", style = MaterialTheme.typography.titleLarge) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // About 65 characters a line on a tablet: the column stops at 560 dp and sits in the middle.
            Column(Modifier.widthIn(max = 560.dp).fillMaxWidth()) {
                ReleasePicture(appName, Modifier.align(Alignment.CenterHorizontally))
                Spacer(Modifier.height(24.dp))
                Text(
                    BuildConfig.CODENAME,
                    style = MaterialTheme.typography.displaySmall.copy(fontSize = 34.sp, lineHeight = 40.sp),
                    color = colors.amber,
                )
                Text("The codename of this release", style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
                Spacer(Modifier.height(16.dp))
                Text(
                    RELEASE_STORY,
                    style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp),
                    color = colors.textPrimary,
                )
                Spacer(Modifier.height(24.dp))
                HorizontalDivider(color = colors.divider)
                Spacer(Modifier.height(8.dp))
                LinkRow("The Surva festival in Pernik") { openLink(context, FESTIVAL_URL) }
                LinkRow("The Surova feast on UNESCO's list") { openLink(context, UNESCO_URL) }
                LinkRow("Open source on GitHub") { openLink(context, SOURCE_URL) }
                LinkRow("What's new") { openLink(context, RELEASES_URL) }
                LinkRow("Credits") { openLink(context, CREDITS_URL) }
                LinkRow("Licence") { openLink(context, LICENCE_URL) }
                Spacer(Modifier.height(20.dp))
                val linkStyle = TextLinkStyles(SpanStyle(fontWeight = FontWeight.SemiBold, textDecoration = TextDecoration.Underline))
                Text(
                    buildAnnotatedString {
                        // The product's own name, never an organisation's: an organisation runs TalQ, it is not a world.
                        append("\u2726 TalQ is one of the worlds of the ")
                        withLink(LinkAnnotation.Clickable("universe", linkStyle) { openLink(context, UNIVERSE_URL) }) {
                            append("ISPCQ Universe")
                        }
                        append(" \u2726")
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.amber,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "ispcq.com",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.accentText,
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClickLabel = "Open in the browser") { openLink(context, ISPCQ_URL) }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                )
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

/** One link of the page: its words and the "opens outside" mark; the whole line is the tap target. */
@Composable
private fun LinkRow(label: String, onClick: () -> Unit) {
    val colors = TalqTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClickLabel = "Open in the browser", onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = colors.accentText, modifier = Modifier.weight(1f))
        Icon(
            Icons.AutoMirrored.Outlined.OpenInNew,
            contentDescription = null,
            tint = colors.textMuted,
            modifier = Modifier.size(18.dp),
        )
    }
}

/**
 * The release's picture, whole at its own shape, with desktop's soft round wash in the dark centre and over it the
 * app's mark, name and version, then the snow. A phone held sideways gets a picture no taller than about the window
 * less the bar, so the picture is seen whole; it never goes under 280 dp wide.
 */
@Composable
internal fun ReleasePicture(appName: String, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val windowHeight = with(density) { LocalWindowInfo.current.containerSize.height.toDp() }
    val widest = ((windowHeight - 140.dp) * PICTURE_RATIO).coerceAtLeast(280.dp)
    val time = rememberSnowClock()
    Box(
        modifier
            .widthIn(max = widest)
            .fillMaxWidth()
            .aspectRatio(PICTURE_RATIO)
            .clip(RoundedCornerShape(16.dp)),
    ) {
        Image(
            painter = painterResource(R.drawable.whats_new_picture),
            contentDescription = "The picture of this release, ${BuildConfig.CODENAME}",
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        // Desktop's splash shade, behind the name only: the picture keeps its light.
        Box(
            Modifier
                .fillMaxSize()
                .drawWithCache {
                    val wash = Brush.radialGradient(
                        0.0f to Color(0x5F081638),
                        1.0f to Color(0x00081638),
                        center = Offset(size.width / 2f, size.height * (165f / 280f)),
                        radius = size.width * (120f / 380f),
                    )
                    onDrawBehind { drawRect(wash) }
                },
        )
        Snowfall(time, Modifier.fillMaxSize())
        YearPair(time, Modifier.fillMaxSize())
        Column(
            Modifier.align(BiasAlignment(0f, 120f / 280f * 2f - 1f)),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            AppMark(Modifier.size(52.dp))
            Spacer(Modifier.height(10.dp))
            Text(
                appName,
                style = TextStyle(fontSize = 24.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold, shadow = PictureShadow),
                color = PictureInk,
            )
            Text(
                BuildConfig.VERSION_NAME,
                style = MaterialTheme.typography.bodyMedium.copy(shadow = PictureShadow),
                color = PictureInkSoft,
            )
        }
    }
}

/** The old year and the new one under the version, going up and down in turn about once a second, as on desktop's splash. */
@Composable
private fun YearPair(time: MutableFloatState, modifier: Modifier = Modifier) {
    val left = ImageBitmap.imageResource(R.drawable.opening_left)
    val right = ImageBitmap.imageResource(R.drawable.opening_right)
    Canvas(modifier) {
        // In desktop's own coordinates, 380 x 280.
        val unit = size.width / 380f
        val high = PAIR_HIGH * unit
        val lift = PAIR_SWING * unit * sin(time.floatValue * 2f * PI.toFloat() / 1.1f)
        val top = (PAIR_TOP + PAIR_SWING) * unit
        val leftWide = high * left.width / left.height
        val rightWide = high * right.width / right.height
        val x = (size.width - leftWide - PAIR_GAP * unit - rightWide) / 2f
        fun draw(picture: ImageBitmap, at: Float, y: Float, wide: Float) = drawImage(
            picture, dstOffset = IntOffset(at.roundToInt(), y.roundToInt()), dstSize = IntSize(wide.roundToInt(), high.roundToInt()),
            filterQuality = FilterQuality.High,
        )
        draw(left, x, top - lift, leftWide)
        draw(right, x + leftWide + PAIR_GAP * unit, top + lift, rightWide)
    }
}

/**
 * The app's launcher mark: its ground colour in a rounded square with the "Q" over it. Drawn from the adaptive icon's
 * two layers, which painterResource can read (the adaptive icon itself it cannot); the "Q" is scaled up a little
 * because the foreground keeps it inside the launcher's safe zone.
 */
@Composable
private fun AppMark(modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier
            .shadow(8.dp, shape)
            .clip(shape)
            .background(colorResource(R.color.icon_background)),
    ) {
        Image(
            painter = painterResource(R.drawable.ic_launcher_foreground),
            contentDescription = null,
            modifier = Modifier.fillMaxSize().graphicsLayer {
                scaleX = 1.4f
                scaleY = 1.4f
            },
        )
    }
}

/**
 * Seconds of snowfall shown so far. Ticks on every frame while the screen is resumed (so it stops when another screen
 * covers it or the app goes to the background) and stands still when the phone's animations are off; the setting is
 * read again on every resume.
 */
@Composable
private fun rememberSnowClock(): MutableFloatState {
    val time = remember { mutableFloatStateOf(0f) }
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (!animationsOn(context)) return@repeatOnLifecycle
            val base = time.floatValue
            val start = withFrameNanos { it }
            while (true) {
                withFrameNanos { now -> time.floatValue = base + (now - start) / 1_000_000_000f }
            }
        }
    }
    return time
}

/** False when the phone's "Remove animations" (animator duration scale 0) is on. */
private fun animationsOn(context: Context): Boolean =
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f

/** One snowflake: where it starts (fractions of the picture), how fast it falls and sways, how big and bright. */
private class Flake(
    val x: Float,
    val y: Float,
    /** Picture heights a second. */
    val fall: Float,
    val radiusDp: Float,
    val swayDp: Float,
    /** Radians a second. */
    val swaySpeed: Float,
    val phase: Float,
    val alpha: Float,
)

/** A warm star near the picture's sides, where the towers are; it twinkles at its own pace. */
private class Star(val x: Float, val y: Float, val radiusDp: Float, val speed: Float, val phase: Float)

/** The same 40 flakes every time (a fixed seed): the snowfall is a picture, not noise. */
private val FLAKES: List<Flake> = Random(1225).let { r ->
    List(40) {
        Flake(
            x = r.nextFloat(),
            y = r.nextFloat(),
            fall = 0.03f + r.nextFloat() * 0.045f,
            radiusDp = 0.9f + r.nextFloat() * 1.8f,
            swayDp = 3f + r.nextFloat() * 8f,
            swaySpeed = 0.5f + r.nextFloat() * 0.7f,
            phase = r.nextFloat() * 2f * PI.toFloat(),
            alpha = 0.5f + r.nextFloat() * 0.45f,
        )
    }
}

private val STARS: List<Star> = listOf(
    Star(0.06f, 0.10f, 1.6f, 1.3f, 0.0f),
    Star(0.13f, 0.25f, 1.2f, 1.9f, 2.1f),
    Star(0.04f, 0.38f, 1.0f, 1.6f, 4.0f),
    Star(0.93f, 0.08f, 1.5f, 1.5f, 1.0f),
    Star(0.86f, 0.22f, 1.1f, 2.1f, 3.2f),
    Star(0.95f, 0.34f, 1.3f, 1.2f, 5.1f),
)

private val StarInk = Color(0xFFFFE2A8)

/**
 * The snow and the stars, from [time] alone: positions are worked out on every draw, so only drawing repeats, never
 * composition. A flake leaves at the bottom and comes back at the top.
 */
@Composable
private fun Snowfall(time: MutableFloatState, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val t = time.floatValue
        val w = size.width
        val h = size.height
        val margin = 6.dp.toPx()
        for (f in FLAKES) {
            val fall = (f.y + t * f.fall) % 1f
            val y = fall * (h + 2 * margin) - margin
            val x = f.x * w + sin(t * f.swaySpeed + f.phase) * f.swayDp.dp.toPx()
            drawCircle(Color.White.copy(alpha = f.alpha), radius = f.radiusDp.dp.toPx(), center = Offset(x, y))
        }
        val rayWidth = 1.dp.toPx()
        for (s in STARS) {
            val glow = 0.5f + 0.5f * sin(t * s.speed + s.phase)
            val alpha = 0.35f + 0.65f * glow
            val c = Offset(s.x * w, s.y * h)
            val r = s.radiusDp.dp.toPx()
            drawCircle(StarInk.copy(alpha = alpha * 0.22f), radius = r * 3f, center = c)
            val ray = r * (2.2f + glow)
            drawLine(StarInk.copy(alpha = alpha * 0.8f), Offset(c.x - ray, c.y), Offset(c.x + ray, c.y), rayWidth, StrokeCap.Round)
            drawLine(StarInk.copy(alpha = alpha * 0.8f), Offset(c.x, c.y - ray), Offset(c.x, c.y + ray), rayWidth, StrokeCap.Round)
            drawCircle(StarInk.copy(alpha = alpha), radius = r, center = c)
        }
    }
}

/**
 * The codename as a small outlined amber pill ("✦ KOLEDA", desktop's pill) for the conversation list's header; a tap
 * opens "About this release". The tap target is 48 dp tall around the smaller pill. In a window under 360 dp wide only
 * the star shows, so the header keeps room for the name.
 */
@Composable
fun ReleaseChip(onClick: () -> Unit, /** Only its star, where the name would leave the search no room. */ small: Boolean = false) {
    val amber = TalqTheme.colors.amber
    val label = if (small) "\u2726" else "\u2726 ${BuildConfig.CODENAME.uppercase()}"
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .defaultMinSize(minWidth = 48.dp)
            .semantics { contentDescription = "About this release, codename ${BuildConfig.CODENAME}" }
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = TextStyle(
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp,
            ),
            color = amber,
            maxLines = 1,
            modifier = Modifier
                .clearAndSetSemantics { }
                .border(1.dp, amber.copy(alpha = 0.75f), RoundedCornerShape(50))
                .padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

/** A web page in a Custom Tab, else in any browser; nothing when the phone has neither. */
private fun openLink(context: Context, url: String) {
    val uri = Uri.parse(url)
    try {
        CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(context, uri)
        return
    } catch (_: ActivityNotFoundException) {
    }
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
    }
}
