package talq.app.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

/**
 * The factor "Interface size" (Settings > Appearance) has set, 1 for none. [TalqAppTheme] provides it.
 * It is a local of our own because a window (a dialog, a sheet, a menu) starts its composition with the
 * platform's density again, but still sees the locals of the screen it opened from.
 */
val LocalInterfaceScale = staticCompositionLocalOf { 1f }

/**
 * Draws [content] [scale] times larger or smaller: one factor on the dp AND the sp, so text, icons and
 * spacing change together, and the phone's own font size setting still multiplies on top of it.
 *
 * The density is worked out from the phone's own (the resources' density, which is also what an
 * untouched window starts from), never from the density already in place, so asking again inside a
 * window that did inherit the zoom cannot zoom twice. At 1 the density in place is kept as it is, so a
 * phone's non-linear large-text setting (Android 14 and later) is left alone for everyone who never
 * touched the size. The call is always made, also at 1: switching between "nothing" and "a provider"
 * would drop everything the screen below remembers.
 *
 * A window ([ZoomedAlertDialog], [ZoomedModalBottomSheet], [ZoomedDropdownMenu], [ZoomedDialog]) calls this
 * as the first thing in its content: [scale] is then the screen's.
 */
@Composable
fun InterfaceZoom(scale: Float = LocalInterfaceScale.current, content: @Composable () -> Unit) {
    val inPlace = LocalDensity.current
    val phoneDensity = LocalContext.current.resources.displayMetrics.density
    val zoomed = remember(inPlace, phoneDensity, scale) {
        if (scale == 1f) inPlace else Density(density = phoneDensity * scale, fontScale = inPlace.fontScale)
    }
    CompositionLocalProvider(
        LocalInterfaceScale provides scale,
        LocalDensity provides zoomed,
        content = content,
    )
}
