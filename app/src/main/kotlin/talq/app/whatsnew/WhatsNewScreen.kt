package talq.app.whatsnew

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import talq.app.BuildConfig
import talq.app.R
import talq.app.appName
import talq.app.theme.TalqTheme

/**
 * The changes of this version, on a screen of their own over the app (under its lock): the release's
 * picture with the title and version on it, the list, and "Continue". Back is Continue too.
 *
 * The picture is the one TalQ for desktop shows on its splash screen for the same release line
 * (res/drawable-nodpi/whats_new_picture.jpg, replaced with each new line), so both apps greet an update
 * alike. It scrolls away with the list, so a small screen or a large interface size keeps room for the text.
 */
@Composable
fun WhatsNewScreen(markdown: String, onDone: () -> Unit) {
    val colors = TalqTheme.colors
    val blocks = remember(markdown) { whatsNewBlocks(markdown) }
    BackHandler(onBack = onDone)
    Column(
        Modifier
            .fillMaxSize()
            .background(colors.bgPrimary)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .safeDrawingPadding()
            .padding(horizontal = 24.dp, vertical = 16.dp),
    ) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            ReleasePicture()
            Spacer(Modifier.height(20.dp))
            for (block in blocks) {
                if (block.bullet) {
                    Row(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                        Text("•", style = MaterialTheme.typography.bodyLarge, color = colors.accent)
                        Spacer(Modifier.width(10.dp))
                        Text(block.text, style = MaterialTheme.typography.bodyLarge, color = colors.textPrimary)
                    }
                } else {
                    Text(
                        block.text,
                        style = MaterialTheme.typography.bodyLarge,
                        color = colors.textPrimary,
                        modifier = Modifier.padding(bottom = 12.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text("Continue") }
    }
}

/**
 * The release's picture, drawn whole at its own 1520 x 1120 shape like desktop's 380 x 280 splash (main.cpp), with
 * "What's new" and the version in its dark centre over the splash's soft round wash. The picture keeps its light at
 * the edges and its centre dark for the text, so a band cut out of the middle showed only the dark (seen on a phone,
 * 0.17.2). The wash and the light ink are the splash's (#121210 and #e4e0da; the version a little lighter than the
 * splash's #8a8680, for a busy picture), not the theme's: the picture is the same dark picture on every theme.
 * At most 480 dp wide, centred, so a tablet does not fill its screen with it.
 */
@Composable
private fun ReleasePicture() {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .widthIn(max = 480.dp)
                .fillMaxWidth()
                .aspectRatio(1520f / 1120f)
                .clip(RoundedCornerShape(16.dp)),
        ) {
            Image(
                painter = painterResource(R.drawable.whats_new_picture),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            // Desktop's wash: centred at (190, 165) of 380 x 280, radius 175, alpha 200 -> 150 at 55 % -> 0.
            Box(
                Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val wash = Brush.radialGradient(
                            0.0f to Color(0xC8121210),
                            0.55f to Color(0x96121210),
                            1.0f to Color(0x00121210),
                            center = Offset(size.width / 2f, size.height * (165f / 280f)),
                            radius = size.width * (175f / 380f),
                        )
                        onDrawBehind { drawRect(wash) }
                    },
            )
            Column(
                Modifier.align(BiasAlignment(0f, 165f / 280f * 2f - 1f)),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("What's new", style = MaterialTheme.typography.headlineSmall, color = Color(0xFFE4E0DA))
                Text(
                    "${appName()} ${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFFB4AEA6),
                )
            }
        }
    }
}

private class Block(val bullet: Boolean, val text: AnnotatedString)

/**
 * The CHANGELOG section's Markdown as the screen shows it: "- " items (continued on indented lines)
 * and plain paragraphs; **bold** kept, links as their text, other marks dropped.
 */
private fun whatsNewBlocks(markdown: String): List<Block> {
    val out = ArrayList<Block>()
    var bullet = false
    val current = StringBuilder()
    fun flush() {
        if (current.isNotBlank()) out += Block(bullet, inline(current.toString().trim()))
        current.clear()
    }
    for (raw in markdown.lines()) {
        val line = raw.trimEnd()
        when {
            line.isBlank() -> flush()
            line.trimStart().startsWith("- ") || line.trimStart().startsWith("* ") -> {
                flush()
                bullet = true
                current.append(line.trimStart().drop(2))
            }
            line.startsWith(" ") && current.isNotEmpty() -> current.append(' ').append(line.trim())
            line.startsWith("#") -> {
                flush()
                bullet = false
                current.append(line.trimStart('#').trim())
            }
            else -> {
                if (current.isNotEmpty() && bullet) flush()
                if (current.isEmpty()) bullet = false else current.append(' ')
                current.append(line.trim())
            }
        }
    }
    flush()
    return out
}

private val LINK = Regex("""\[([^\]]+)]\([^)]*\)""")

private fun inline(text: String): AnnotatedString {
    val plain = LINK.replace(text) { it.groupValues[1] }.replace("`", "")
    return buildAnnotatedString {
        var i = 0
        while (i < plain.length) {
            val open = plain.indexOf("**", i)
            if (open < 0) {
                append(plain.substring(i))
                break
            }
            val close = plain.indexOf("**", open + 2)
            if (close < 0) {
                append(plain.substring(i))
                break
            }
            append(plain.substring(i, open))
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(plain.substring(open + 2, close)) }
            i = close + 2
        }
    }
}
