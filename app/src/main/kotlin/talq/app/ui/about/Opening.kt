package talq.app.ui.about

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import talq.app.appContainer
import talq.app.appName
import talq.app.theme.TalqTheme

/**
 * The release's picture as the app opens, after the mark: the first time the app is opened on a day, for a moment, while the
 * conversations load behind it. A tap ends it. Never on the way to a conversation (a notification) and never over a call.
 */
class Opening(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("opening", Context.MODE_PRIVATE)
    private val _shown = MutableStateFlow(false)
    val shown: StateFlow<Boolean> = _shown.asStateFlow()

    /** The app was opened from its icon. */
    fun opened() {
        val today = LocalDate.now().toString()
        if (prefs.getString(DAY, null) == today) return
        prefs.edit().putString(DAY, today).apply()
        _shown.value = true
    }

    fun over() {
        _shown.value = false
    }

    private companion object {
        const val DAY = "day"
    }
}

/** [covered]: the lock or "What's new" (which has the same picture) is over the app: then there is no opening. */
@Composable
fun OpeningScreen(opening: Opening, covered: Boolean) {
    val shown by opening.shown.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    AnimatedVisibility(shown && !covered, enter = EnterTransition.None, exit = fadeOut()) {
        Box(
            Modifier
                .fillMaxSize()
                .background(TalqTheme.colors.bgPrimary)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = opening::over)
                .clearAndSetSemantics { }
                .padding(16.dp),
            contentAlignment = Alignment.Center,
        ) {
            ReleasePicture(appName(), Modifier.widthIn(max = 640.dp))
        }
    }
    LaunchedEffect(shown, covered) {
        if (!shown) return@LaunchedEffect
        if (!covered) {
            // From when the mark is off the screen, or it would be over before it was seen.
            context.appContainer.appLock.splashOver.first { it }
            delay(SHOWN_MILLIS)
        }
        opening.over()
    }
}

private const val SHOWN_MILLIS = 2_200L
