package talq.app.whatsnew

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import talq.app.BuildConfig
import talq.app.appName
import talq.app.theme.TalqTheme

/**
 * The changes of this version, on a screen of their own over the app (under its lock): the
 * version, the list, and "Continue". Back is Continue too.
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
        Text("What's new", style = MaterialTheme.typography.headlineSmall, color = colors.textPrimary)
        Text(
            "${appName()} ${BuildConfig.VERSION_NAME}",
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textSecondary,
        )
        Spacer(Modifier.height(16.dp))
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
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
