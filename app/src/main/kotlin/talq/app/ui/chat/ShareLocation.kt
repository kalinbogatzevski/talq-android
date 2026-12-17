package talq.app.ui.chat

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import talq.app.appContainer
import talq.app.call.CallActivity
import talq.app.theme.TalqTheme
import talq.app.theme.ZoomedModalBottomSheet
import talq.core.TalkError
import talq.core.model.GeoPoint
import talq.core.model.locationRefusalText
import talq.core.model.statusAndCode
import talq.core.repo.TalkSession

/** How long the phone may look for the place before the sheet offers to try again. */
private const val FIND_MILLIS = 30_000L

/** A place no better than this is called approximate (Android's "Approximate" is about 2 km). */
private const val APPROXIMATE_METRES = 1_000

private val PERMISSIONS = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

private fun mayLocate(context: Context) = PERMISSIONS.any { CallActivity.granted(context, it) }

/**
 * Asks the phone where it is, once, with Android's own location service (no Google Play services, so the same in every
 * build). [found] gets each place that is better than the one before. Returns what stops each of them (a signal holds one
 * listener, so every provider has its own); empty when nothing can look.
 */
@SuppressLint("MissingPermission")
private fun findPlace(context: Context, found: (Location) -> Unit): List<CancellationSignal> {
    val manager = context.getSystemService(LocationManager::class.java) ?: return emptyList()
    var best: Location? = null
    val fused = Build.VERSION.SDK_INT >= 31 && LocationManagerCompat.hasProvider(manager, LocationManager.FUSED_PROVIDER)
    val providers = if (fused) listOf(LocationManager.FUSED_PROVIDER) else listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
    return providers.mapNotNull { provider ->
        val stop = CancellationSignal()
        try {
            if (!LocationManagerCompat.hasProvider(manager, provider)) return@mapNotNull null
            LocationManagerCompat.getCurrentLocation(manager, provider, stop, ContextCompat.getMainExecutor(context)) { at: Location? ->
                val before = best
                if (at != null && !stop.isCanceled && (before == null || at.accuracy < before.accuracy)) {
                    best = at
                    found(at)
                }
            }
            stop
        } catch (_: SecurityException) {
            // The satellites need the precise permission on older phones.
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

/**
 * "Location" from the paperclip: finds where the phone is, shows how exact that is, and sends it only on "Send location",
 * into the topic [topicId] when above 0. The place lives in this sheet's memory alone: not saved, not logged, never sent
 * later (an old place would be a wrong one).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareLocationSheet(session: TalkSession, token: String, topicId: Long, onDismiss: () -> Unit) {
    val colors = TalqTheme.colors
    val context = LocalContext.current
    val appContext = context.applicationContext
    var allowed by remember { mutableStateOf(mayLocate(context)) }
    var refused by remember { mutableStateOf(false) }
    var turnedOn by remember { mutableStateOf(true) }
    var place by remember { mutableStateOf<Location?>(null) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    // Looked for only while this sheet is in front.
    var inFront by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        allowed = mayLocate(context)
        refused = !allowed
    }
    LaunchedEffect(Unit) { if (!allowed) ask.launch(PERMISSIONS) }
    // Also back from the phone's settings.
    LifecycleResumeEffect(Unit) {
        allowed = mayLocate(context)
        turnedOn = context.getSystemService(LocationManager::class.java)?.let { LocationManagerCompat.isLocationEnabled(it) } == true
        inFront = true
        onPauseOrDispose {
            // Where the phone was before it went into the pocket is not where it is: looked for again on the return.
            inFront = false
            place = null
        }
    }
    DisposableEffect(allowed, turnedOn, inFront, attempt) {
        val looks = allowed && turnedOn && inFront
        val stops = if (looks) findPlace(context) { place = it } else emptyList()
        failed = looks && stops.isEmpty()
        onDispose { stops.forEach { it.cancel() } }
    }
    LaunchedEffect(allowed, turnedOn, inFront, attempt) {
        if (!allowed || !turnedOn || !inFront) return@LaunchedEffect
        delay(FIND_MILLIS)
        if (place == null) failed = true
    }

    fun send(at: Location) {
        // Closed at once: nothing is left to tap a second time. The message shows in the chat; only a refusal is said.
        onDismiss()
        val point = GeoPoint(String.format(Locale.ROOT, "%.6f", at.latitude), String.format(Locale.ROOT, "%.6f", at.longitude))
        session.roomActions.wroteIn(token)
        session.launch {
            // The server moves the read marker to it: what was unread in another topic must stay unread.
            session.unread(token).postingFromElsewhere {
                try {
                    session.client.shareLocation(token, point, "Shared location", topicId)
                } catch (e: TalkError) {
                    withContext(Dispatchers.Main) {
                        if (e is TalkError.Unauthorized) appContext.appContainer.onUnauthorized()
                        sayAnywhere(appContext, locationRefusalText(e.statusAndCode().first))
                    }
                }
            }
        }
    }

    ZoomedModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Share your location", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
            val at = place
            val line = MaterialTheme.typography.bodyMedium
            when {
                !allowed -> Text(
                    if (refused) "Sharing your location needs the location permission." else "Allow TalQ to see where you are.",
                    style = line, color = colors.textSecondary,
                )
                !turnedOn -> Text("Location is turned off on this phone.", style = line, color = colors.textSecondary)
                at != null -> {
                    val metres = at.accuracy.roundToInt().coerceAtLeast(1)
                    Text(
                        if (metres >= APPROXIMATE_METRES) "Found, approximately: within about ${(metres / 1000f).roundToInt()} km."
                        else "Found, accurate to about $metres m.",
                        style = MaterialTheme.typography.bodyLarge, color = colors.textPrimary,
                    )
                    Text("It goes to this conversation once. It is not followed afterwards.", style = line, color = colors.textSecondary)
                }
                failed -> Text("Your place couldn't be found. It is easier outdoors or near a window.", style = line, color = colors.textSecondary)
                else -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                    Text("Finding where you are…", style = line, color = colors.textSecondary)
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss) { Text("Cancel") }
                Spacer(Modifier.width(8.dp))
                when {
                    !allowed && refused -> Button(onClick = {
                        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                    }) { Text("Settings") }
                    allowed && !turnedOn -> Button(onClick = {
                        runCatching { context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
                    }) { Text("Turn on") }
                    allowed && failed && at == null -> Button(onClick = { attempt++ }) { Text("Try again") }
                    else -> Button(onClick = { at?.let(::send) }, enabled = allowed && turnedOn && at != null) { Text("Send location") }
                }
            }
        }
    }
}
