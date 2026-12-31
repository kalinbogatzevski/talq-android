package talq.app.ui.settings

import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.offset
import android.content.res.Configuration
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Badge
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.foundation.Image
import androidx.compose.ui.layout.ContentScale
import talq.app.ui.login.hostLine
import talq.app.ui.login.rememberOrgLogo
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import talq.app.theme.ZoomedAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import talq.app.BuildConfig
import talq.app.appContainer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import talq.app.data.ChatPattern
import talq.app.data.InterfaceScale
import talq.app.data.ThemeChoice
import talq.app.ui.chat.ChatBackground
import talq.app.ui.chat.PREVIEW_TILE
import talq.app.theme.colorsFor
import talq.app.appName
import talq.app.push.AlertState
import talq.app.push.NotificationKind
import talq.app.push.PushRegistrar
import talq.app.push.TalqNotifications
import talq.app.ui.status.AccountRows
import talq.app.ui.update.updateHowTo
import talq.app.update.UpdateState
import talq.app.push.PushStatus
import talq.app.shift.ErpLink
import talq.app.shift.ShiftStatusService
import talq.app.theme.TalqTheme
import talq.app.ui.adaptive.TWO_PANE_MIN_HEIGHT_DP
import talq.app.ui.adaptive.TwoPaneMinWidth
import talq.core.model.ListMode
import talq.core.model.TopicView
import talq.app.ui.status.OwnPictureOutcome
import talq.app.ui.status.OwnPictureAvatar
import talq.app.ui.common.StatusDisc
import talq.app.ui.common.WAITING_FOR_SERVER
import talq.core.org.sameServer
import talq.core.repo.TalkSession
import talq.core.shift.ApproveTarget

/** [session] may be one that is not checked yet (TalqNavHost): the phone's own settings, and Log out, are there then. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    session: TalkSession,
    push: PushRegistrar,
    onBack: () -> Unit,
    /** Revokes the app password and clears storage. May take a moment. */
    onLogout: () -> Unit,
    onOpenDiagnostics: () -> Unit = {},
    /** "About this release": the release's picture, codename and story. */
    onOpenAboutRelease: () -> Unit = {},
    /** Opened by the list's "Notifications aren't working" Fix: scroll to the Notifications section once. */
    showNotifications: Boolean = false,
) {
    val colors = TalqTheme.colors
    val appName = appName()
    val pushStatus by push.status.collectAsStateWithLifecycle()
    var confirmLogout by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val loggingOut by context.appContainer.loggingOut.collectAsStateWithLifecycle()
    var notificationsAllowed by remember { mutableStateOf(true) }
    var directAlert by remember { mutableStateOf(AlertState.On) }
    var otherAlert by remember { mutableStateOf(AlertState.On) }
    // Picked below, a message sound makes its message alert(s) anew.
    val messageSound by context.appContainer.sounds.message.collectAsStateWithLifecycle()
    val groupSound by context.appContainer.sounds.group.collectAsStateWithLifecycle()
    var fullScreenCalls by remember { mutableStateOf(true) }
    val callsAvailable by produceState(false, session) { value = context.appContainer.calls.available(session) }
    // Re-read on every return to the screen: the user may just have been in system settings.
    LifecycleResumeEffect(messageSound, groupSound) {
        notificationsAllowed = NotificationManagerCompat.from(context).areNotificationsEnabled()
        directAlert = TalqNotifications.alertState(context, NotificationKind.Direct)
        otherAlert = TalqNotifications.alertState(context, NotificationKind.Other)
        fullScreenCalls = canShowCallsFullScreen(context)
        // An app such as ntfy may have been installed or removed meanwhile.
        push.refreshRoutes()
        onPauseOrDispose { }
    }

    val firstAccount = context.appContainer.slot.collectAsStateWithLifecycle().value.isEmpty()
    // Each section on its own page, the start page lists them with a search; on a wide screen the two side by side.
    val pages = listOfNotNull(
        SettingsPage(
            "account", "Account", Icons.Outlined.AccountCircle,
            session.user.displayName.ifEmpty { session.user.userId } + "\u00A0\u00B7 " + serverHost(session.client.serverUrl),
            "account accounts add another change switch server talk version picture log out logout sign out signout profile",
        ) {
                // Your own status is set from the conversation list's header, not here. The own picture is changed both
                // there (in the status sheet) and here: without the server's user status app there is no sheet.
                val ownPicture = context.appContainer.ownPicture
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OwnPictureAvatar(session, ownPicture, 52.dp, editable = session.checked)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(
                            session.user.displayName.ifEmpty { session.user.userId },
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(session.user.userId, style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary)
                    }
                }
                // Nothing is sent for an account the server has not answered for yet (the picture is no control then).
                if (session.checked) {
                    // In line with the name above; only while there is something to say.
                    OwnPictureOutcome(ownPicture, Modifier.padding(start = 80.dp, end = 16.dp, bottom = 6.dp))
                }
                // The account's address stays the one shown. Only while its requests go through another way in (an
                // organisation's door, spec 5.12), a second muted line names it; nothing on home, nothing without doors.
                val entry = session.client.route?.state?.collectAsStateWithLifecycle()?.value
                val through = entry?.let { s -> s.active.takeIf { it > 0 }?.let { "via " + s.points.logHost(it) } }
                SettingRow("Server", serverHost(session.client.serverUrl), detail = through)
                // Ways in the organisation's file lists that this account does not use yet (spec 5.15, rule 2): one quiet
                // line each, with Use; nothing anywhere else. Only on the organisation's own server, where a door is used.
                val offering by context.appContainer.organisation.state.collectAsStateWithLifecycle()
                offering?.takeIf { sameServer(it.server, session.client.serverUrl) }?.entriesToAccept?.forEach { door ->
                    EntryOfferRow(door) { context.appContainer.organisation.acceptEntry(door) }
                }
                SettingRow("Talk version", session.capabilities.talkVersion.ifEmpty { "unknown" })
                SubLabel("Accounts")
                AccountRows()

            Spacer(Modifier.height(16.dp))
                OutlinedButton(
                    onClick = { confirmLogout = true },
                    enabled = !loggingOut,
                    modifier = Modifier.padding(horizontal = 16.dp),
                ) {
                    Text(if (loggingOut) "Logging out…" else "Log out", color = colors.danger)
                }
            Spacer(Modifier.height(24.dp))
        },
        SettingsPage(
            "appearance", "Appearance", Icons.Outlined.Palette, "Theme, chat background, topics, interface size",
            "theme dark mode light colours colors background pattern wallpaper topics tabs column list icons interface size zoom text font scale",
        ) { AppearanceSection() },
        SettingsPage(
            "notifications", "Notifications and sounds", Icons.Outlined.Notifications,
            if (pushStatus == PushStatus.Active && !notificationsAllowed) "Blocked on this phone" else describe(pushStatus, appName).first,
            "notifications push ntfy google alerts mentions sound tone ringtone vibrate mute silent calls full screen",
            attention = (pushStatus == PushStatus.Active && !notificationsAllowed) || pushStatus is PushStatus.Error,
        ) {
                // Push can be registered and still silent: Android itself may be blocking TalQ.
                val blocked = pushStatus == PushStatus.Active && !notificationsAllowed
                val (headline, detail, tone) =
                    if (blocked) {
                        Triple("Blocked on this phone", "Android is not letting $appName show notifications. Allow them in the system settings.", Tone.Bad)
                    } else if (!session.checked) {
                        Triple(WAITING_FOR_SERVER, null, Tone.Neutral)
                    } else {
                        describe(pushStatus, appName)
                    }
                SettingRow(
                    title = "Push notifications",
                    value = headline,
                    detail = detail,
                    valueColor = when (tone) {
                        Tone.Good -> colors.online
                        Tone.Bad -> colors.danger
                        Tone.Neutral -> colors.textSecondary
                    },
                    disc = true,
                )
                // Right under the line it acts on, its words in line with the text above.
                if (session.checked) Row(Modifier.padding(start = 4.dp).offset(y = (-6).dp)) {
                    when (pushStatus) {
                        PushStatus.Active ->
                            TextButton(onClick = { openNotificationSettings(context) }) { Text("Notification settings") }
                        PushStatus.NoDistributor -> {
                            TextButton(onClick = { openDistributorStorePage(context) }) { Text("Get ntfy") }
                            TextButton(onClick = { push.retry() }) { Text("Check again") }
                        }
                        PushStatus.ServerDisabled, PushStatus.Unknown, is PushStatus.Error -> {
                            TextButton(onClick = { push.retry() }) { Text("Try again") }
                            TextButton(onClick = onOpenDiagnostics) { Text("Run diagnostics") }
                        }
                        PushStatus.Registering -> Unit
                    }
                }
                // The two message alerts; their sound and importance are Android's settings.
                fun openAlert(kind: NotificationKind) {
                    if (notificationsAllowed) openChannelSettings(context, TalqNotifications.channelId(context, kind)) else openNotificationSettings(context)
                }
                SubLabel("Alerts")
                AlertRow("Direct messages and mentions", directAlert) { openAlert(NotificationKind.Direct) }
                AlertRow("Group and other messages", otherAlert) { openAlert(NotificationKind.Other) }
                // Which route delivers push: Google Play services (built in) or an app such as ntfy.
                val pushRoutes by push.routes.collectAsStateWithLifecycle()
                val routes = pushRoutes.all
                val currentRoute = pushRoutes.current
                val inUse = routes.firstOrNull { it.packageName == currentRoute }
                if (inUse != null && (routes.size < 2 || !session.checked)) {
                    SettingRow(title = "Delivered by", value = inUse.label)
                } else if (inUse != null) {
                    SettingTitle("Delivered by")
                    Column(Modifier.selectableGroup()) {
                        routes.forEach { route ->
                            OptionRow(
                                route.label, if (route.builtIn) "Built in: nothing else to install" else "A separate push app",
                                selected = route.packageName == currentRoute,
                            ) { push.useRoute(route.packageName) }
                        }
                    }
                }
                if (isHonorOrHuawei()) {
                    Text(
                        "Also needed here: Settings \u203a Apps \u203a App launch \u203a $appName \u203a Manage manually.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }



            SubLabel("Sounds")
            SoundsSection()
            if (callsAvailable) {
                SubLabel("Calls")
                CallerNamesRow()
            }
            if (callsAvailable && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    SettingRow(
                        title = "Incoming calls",
                        value = if (fullScreenCalls) "Full screen" else "Notification only",
                        detail = if (fullScreenCalls) null else
                            "Calls ring as a notification only.",
                        valueColor = if (fullScreenCalls) colors.online else colors.danger,
                        disc = true,
                    )
                    if (!fullScreenCalls) {
                        Row(Modifier.padding(start = 4.dp).offset(y = (-6).dp)) {
                            TextButton(onClick = { openFullScreenCallSettings(context) }) { Text("Allow full screen") }
                        }
                    }
            
            }
        },
        SettingsPage(
            "folders", "Folders and sync", Icons.Outlined.Folder, "Folders, and sync with your devices",
            "folders groups sync devices desktop settings sync",
        ) {
            SubLabel("Folders")
            FoldersSection()
            // The settings are the phone's, so they go with one account: the first.
            if (firstAccount) {
                SubLabel("Sync")
                SettingsSyncSection()
            }
        },
        SettingsPage("lock", "App lock", Icons.Outlined.Lock, "Ask for your fingerprint or screen lock", "lock fingerprint pin screen lock privacy") {
            AppLockSection()
        },
        SettingsPage("shift", "ERP pairing", Icons.Outlined.Badge, "See who is on shift, from the organisation's ERP", "shift status erp pair organisation") {
            ShiftSection(context.appContainer.shift)
        }.takeIf { session.checked && firstAccount },
        SettingsPage(
            "about", "About and help", Icons.Outlined.Info, "Diagnostics, what's new, privacy",
            "about version update codename what's new changelog diagnostics connection report help support privacy organisation",
        ) {
            SubLabel("Diagnostics")
                LinkRow(
                    "Connection diagnostics", "Checks the connection to the server, push and calls, and makes a report for support.",
                    onClickLabel = "Run the checks", onClick = onOpenDiagnostics,
                )

            SubLabel("About")
                SettingRow("$appName for Android", BuildConfig.VERSION_NAME)
                // The release's codename opens its own screen (picture and story), as desktop's About does.
                Row(
                    Modifier.fillMaxWidth()
                        .clickable(role = Role.Button, onClickLabel = "Open About this release", onClick = onOpenAboutRelease)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Codename ${BuildConfig.CODENAME}", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "About this release: its picture and its story.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textMuted,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Text("\u2726", style = MaterialTheme.typography.bodyLarge, color = colors.amber)
                }
                // The store shows only the newest version's notes: the whole list, for an update that skipped some.
                LinkRow(
                    "What's new", "Every version's changes, also the ones an update skipped.", outside = true,
                    onClickLabel = "Open the list of changes",
                ) { openApprovalPage(context, CHANGES_URL) }
                // Google Play asks for the privacy policy inside the app too, not only on the store page.
                LinkRow(
                    "Privacy", "What the app keeps, what it sends where, and what signing out deletes.", outside = true,
                    onClickLabel = "Open the privacy policy",
                ) { openApprovalPage(context, PRIVACY_URL) }
                // Organisation mode: which organisation this phone is set up for, with its logo.
                val aboutOrg by context.appContainer.organisation.state.collectAsStateWithLifecycle()
                aboutOrg?.let { org ->
                    val logo = rememberOrgLogo(org.logo, org.issued)
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        logo?.let {
                            Image(it, contentDescription = null, modifier = Modifier.size(32.dp), contentScale = ContentScale.Fit)
                            Spacer(Modifier.width(12.dp))
                        }
                        Column {
                            Text("Organisation", style = MaterialTheme.typography.bodyLarge)
                            Text(org.name, style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary)
                        }
                    }
                    // A refreshed brand file with another server waits for the next sign-in.
                    val moved by context.appContainer.organisation.addressChange.collectAsStateWithLifecycle()
                    moved?.let { change ->
                        Text(
                            if (change.oldServer == change.newServer) {
                                "The organisation's ERP address changed. Sign out and tap \"Use the new address\" to take it."
                            } else {
                                "The organisation moved to " + change.newServer.removePrefix("https://") +
                                    ". Sign out and tap \"Use the new address\" to take it."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.amber,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                    }
                }
                val updates = context.appContainer.updates
                if (updates.enabled) {
                    val update by updates.state.collectAsStateWithLifecycle()
                    SettingRow(
                        title = "Updates",
                        value = when (val s = update) {
                            UpdateState.Idle -> "Not checked yet"
                            UpdateState.Checking -> "Checking\u2026"
                            UpdateState.UpToDate -> "Up to date"
                            is UpdateState.Available -> "${s.version} available"
                            is UpdateState.Failed -> "Could not check"
                        },
                        detail = when (val s = update) {
                            is UpdateState.Failed -> s.message
                            is UpdateState.Available -> updateHowTo()
                            else -> null
                        },
                        valueColor = when (update) {
                            is UpdateState.Available -> colors.accentText
                            is UpdateState.Failed -> colors.danger
                            else -> colors.textSecondary
                        },
                    )
                    Row(Modifier.padding(horizontal = 8.dp)) {
                        val downloading by updates.downloading.collectAsStateWithLifecycle()
                        if (update is UpdateState.Available) {
                            TextButton(onClick = { updates.download() }, enabled = !downloading) {
                                Text(if (downloading) "Downloading\u2026" else "Update")
                            }
                        }
                        if (update !is UpdateState.Checking) TextButton(onClick = updates::checkNow) { Text("Check now") }
                    }
                }

        },
    )
    SettingsPages(
        pages = pages,
        subtitle = "$appName for Android ${BuildConfig.VERSION_NAME}",
        startAt = if (showNotifications) "notifications" else null,
        onBack = onBack,
    )

    if (confirmLogout) {
        ZoomedAlertDialog(
            onDismissRequest = { confirmLogout = false },
            title = { Text("Log out?") },
            text = { Text("$appName's access to your account is revoked on the server and removed from this phone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmLogout = false
                    onLogout()
                }) { Text("Log out", color = colors.danger) }
            },
            dismissButton = { TextButton(onClick = { confirmLogout = false }) { Text("Cancel") } },
        )
    }
}

/**
 * "ERP pairing": the pairing with the organisation's ERP. This composable only shows the
 * service's state and hands the approval page to the browser; every request is the
 * app-level [ShiftStatusService]'s, so leaving this screen (or the app) stops nothing.
 */
@Composable
private fun ShiftSection(shift: ShiftStatusService) {
    val colors = TalqTheme.colors
    val context = LocalContext.current
    val link by shift.link.collectAsStateWithLifecycle()
    val notice by shift.notice.collectAsStateWithLifecycle()
    val address by shift.address.collectAsStateWithLifecycle()
    // An ERP the app was given (organisation mode) has no field to type it in.
    val organisation by context.appContainer.organisation.state.collectAsStateWithLifecycle()
    val erpGiven = organisation?.erp != null
    fun open(target: ApproveTarget) {
        if (openApprovalPage(context, target.url)) shift.approveOpened()
        else shift.cancelPairing("No browser could be opened for the approval page.")
    }

    val pairing = link as? ErpLink.Pairing
    LaunchedEffect(pairing?.approve, pairing?.opened) {
        // The target is https on the ERP's own host and port, or the service made none.
        val target = pairing?.approve
        if (target != null && !pairing.opened) open(target)
    }

    val current = link
    when (current) {
        ErpLink.NotPaired, ErpLink.Rejected -> {
            if (current == ErpLink.Rejected) {
                SettingRow("ERP", "Not accepted", detail = "The ERP no longer accepts this device. Pair again.", valueColor = colors.danger)
            } else {
                SettingRow(
                    "ERP", "Not paired",
                    detail = "Shows colleagues' shift status. You approve this phone once, in your browser.",
                )
                if (!erpGiven) {
                    OutlinedTextField(
                        value = address,
                        onValueChange = shift::setAddress,
                        label = { Text("ERP address") },
                        placeholder = { Text("https://") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.None,
                            autoCorrectEnabled = false,
                            keyboardType = KeyboardType.Uri,
                        ),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
            }
            notice?.let { NoticeText(it) }
            Row(Modifier.padding(horizontal = 8.dp)) {
                TextButton(onClick = { shift.startPairing() }) {
                    Text(if (current == ErpLink.Rejected) "Pair again" else "Pair with ERP")
                }
                if (current == ErpLink.Rejected) TextButton(onClick = { shift.unpair() }) { Text("Unpair") }
            }
        }

        is ErpLink.Pairing -> {
            SettingRow(
                "ERP", "Pairing…",
                detail = if (current.approve == null) "Asking the ERP…" else "Approve this device in your browser…",
            )
            Row(Modifier.padding(horizontal = 8.dp)) {
                val target = current.approve
                if (target != null && current.opened) {
                    TextButton(onClick = { open(target) }) { Text("Open the page again") }
                }
                TextButton(onClick = { shift.cancelPairing() }) { Text("Cancel") }
            }
        }

        is ErpLink.Paired -> {
            SettingRow(
                "ERP",
                if (current.displayName.isBlank()) "Paired" else "Paired as ${current.displayName}",
                valueColor = colors.online,
            )
            notice?.let { NoticeText(it) }
            Row(Modifier.padding(horizontal = 8.dp)) {
                TextButton(onClick = { shift.unpair() }) { Text("Unpair") }
            }
        }
    }
}

/** The theme: the four of desktop TalQ, or following the phone's light/dark setting. */
@Composable
private fun AppearanceSection() {
    val container = LocalContext.current.appContainer
    val appearance = container.appearance
    // What is on screen: the person's pick, else the organisation's default theme, else following the phone.
    val picked by appearance.picked.collectAsStateWithLifecycle()
    val organisation by container.organisation.state.collectAsStateWithLifecycle()
    val theme = picked ?: ThemeChoice.fromId(organisation?.theme)
    SettingTitle("Theme")
    SampleRow(ThemeChoice.entries, picked = theme, label = { it.label }, onPick = appearance::setTheme) { ThemeSwatch(it, large = true) }
    ChatPatternSetting()
    // Only where the list and a conversation can stand side by side (TwoPane), in either direction of the screen.
    val screen = LocalConfiguration.current
    val across = maxOf(screen.screenWidthDp, screen.screenHeightDp)
    val twoPanes = across >= TwoPaneMinWidth.value && minOf(screen.screenWidthDp, screen.screenHeightDp) >= TWO_PANE_MIN_HEIGHT_DP
    val topicView by appearance.topicView.collectAsStateWithLifecycle()
    ChoiceSetting(
        // Without room beside the messages a column is the tabs: say so, not a choice that cannot be.
        title = "Topics", picked = if (!twoPanes && topicView == TopicView.Column) TopicView.Bar else topicView,
        choices = listOfNotNull(
            Choice(TopicView.Bar, "Tabs above the messages", "A row of tabs, and a button for the whole list"),
            Choice(TopicView.Column, "Beside the messages", "A column with the last message and the unread number of each (tablets)").takeIf { twoPanes },
            Choice(TopicView.List, "Under the conversation in the list", "An arrow beside a conversation unfolds its topics, with their unread numbers"),
        ),
        onPick = appearance::setTopicView,
    )
    if (twoPanes) {
        val listMode by appearance.listMode.collectAsStateWithLifecycle()
        ChoiceSetting(
            title = "Conversation list", picked = listMode,
            choices = listOf(
                Choice(ListMode.WithTopics, "Icons beside topics", "Whole, and only icons and counters while a conversation's topics are open"),
                Choice(ListMode.Full, "Always whole", "Names and last messages"),
                Choice(ListMode.Icons, "Always icons", "Pictures and unread numbers; \"Chats\" on top opens the whole list"),
            ),
            onPick = appearance::setListMode,
        )
    }
    InterfaceSizeSetting()
}

private class Choice<T>(val value: T, val label: String, val detail: String)

/** One setting with a few values, all of them on the page: the one in use marked, a tap picks another. */
@Composable
private fun <T> ChoiceSetting(title: String, picked: T, choices: List<Choice<T>>, onPick: (T) -> Unit) {
    SettingTitle(title)
    Column(Modifier.selectableGroup().padding(bottom = 6.dp)) {
        choices.forEach { c -> OptionRow(c.label, c.detail, selected = c.value == picked) { onPick(c.value) } }
    }
}

/** One option of a choice: a radio button, its name and one line on it. */
@Composable
internal fun OptionRow(label: String, detail: String?, selected: Boolean, leading: (@Composable () -> Unit)? = null, onPick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected = selected, role = Role.RadioButton, onClick = onPick).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(12.dp))
        if (leading != null) {
            leading()
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = TalqTheme.colors.textMuted)
        }
    }
}

/** The name of a setting over its choices. */
@Composable
internal fun SettingTitle(title: String, detail: String? = null) {
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 4.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = TalqTheme.colors.textPrimary, modifier = Modifier.semantics { heading() })
        if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = TalqTheme.colors.textMuted)
    }
}

/**
 * "Interface size": the whole app larger or smaller in steps, as on TalQ for desktop. It applies as soon as a step is
 * picked (talq.app.theme.TalqAppTheme) and stays on this phone: settings sync does not carry it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InterfaceSizeSetting() {
    val appearance = LocalContext.current.appContainer.appearance
    val scale by appearance.interfaceScale.collectAsStateWithLifecycle()
    val colors = TalqTheme.colors
    // The keys are only worth a word where there is a keyboard.
    val keys = LocalConfiguration.current.keyboard != Configuration.KEYBOARD_NOKEYS
    SettingTitle(
        "Interface size",
        "Text, icons and cards in the whole app." + if (keys) " With a keyboard: Ctrl+= and Ctrl+-, and Ctrl+0 for 100 %." else "",
    )
    FlowRow(Modifier.selectableGroup().padding(horizontal = 12.dp).padding(bottom = 10.dp)) {
        InterfaceScale.steps.forEach { step ->
            val on = step == scale
            FilterChip(
                selected = on, onClick = { appearance.setInterfaceScale(step) },
                label = { Text(InterfaceScale.label(step)) },
                leadingIcon = if (on) { { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp)) } } else null,
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = colors.accentSoft, selectedLabelColor = colors.accentSoftInk, selectedLeadingIconColor = colors.accentSoftInk),
                modifier = Modifier.padding(4.dp).semantics { role = Role.RadioButton },
            )
        }
    }
}

/** The pattern behind the messages of a conversation (ui/chat/ChatWallpaper.kt), or none: samples to tap. */
@Composable
private fun ChatPatternSetting() {
    val appearance = LocalContext.current.appContainer.appearance
    val pattern by appearance.chatPattern.collectAsStateWithLifecycle()
    SettingTitle("Chat background", pattern.description)
    SampleRow(ChatPattern.entries, picked = pattern, label = { it.label }, onPick = appearance::setChatPattern) { PatternSwatch(it) }
}

/** Choices that are best seen: samples with their names, the one in use on the accent's soft ground. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> SampleRow(choices: List<T>, picked: T, label: (T) -> String, onPick: (T) -> Unit, sample: @Composable (T) -> Unit) {
    val colors = TalqTheme.colors
    // Wrapped, not scrolled: every choice, the picked one too, is on screen at once.
    FlowRow(Modifier.fillMaxWidth().selectableGroup().padding(horizontal = 12.dp).padding(bottom = 8.dp)) {
        choices.forEach { c ->
            val on = c == picked
            Column(
                Modifier.padding(4.dp).width(68.dp).clip(RoundedCornerShape(12.dp))
                    .border(1.dp, if (on) colors.accentSoft else colors.divider, RoundedCornerShape(12.dp))
                    .background(if (on) colors.accentSoft else Color.Transparent)
                    .selectable(selected = on, role = Role.RadioButton) { onPick(c) }
                    .padding(vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                sample(c)
                Text(
                    label(c), style = MaterialTheme.typography.labelMedium, maxLines = 2, textAlign = TextAlign.Center,
                    color = if (on) colors.accentSoftInk else colors.textSecondary, modifier = Modifier.padding(top = 6.dp, start = 4.dp, end = 4.dp),
                )
            }
        }
    }
}

/** A small piece of the chat's ground with the pattern on it, drawn stronger than in a chat so that it shows at this size. */
@Composable
private fun PatternSwatch(choice: ChatPattern) {
    val shape = RoundedCornerShape(8.dp)
    Box(
        Modifier.size(width = 56.dp, height = 40.dp).clip(shape).background(TalqTheme.colors.bgPrimary)
            .border(1.dp, TalqTheme.colors.divider, shape),
    ) {
        ChatBackground(choice, Modifier.matchParentSize(), strength = SWATCH_STRENGTH, tileSize = PREVIEW_TILE)
    }
}

private const val SWATCH_STRENGTH = 2.5f

/**
 * The theme as a tiny chat: its ground, a message of someone else's on the surface colour and an own one in the accent's
 * soft fill, with the accent as a dot. For "Follow the phone", half light and half dark.
 */
@Composable
private fun ThemeSwatch(choice: ThemeChoice, large: Boolean = false) {
    val w = if (large) 56.dp else 40.dp
    val h = if (large) 40.dp else 28.dp
    val shape = RoundedCornerShape(8.dp)
    Box(Modifier.size(width = w, height = h).clip(shape).border(1.dp, TalqTheme.colors.divider, shape)) {
        val follows = choice == ThemeChoice.System
        val sides = if (follows) listOf(colorsFor(ThemeChoice.Paper), colorsFor(ThemeChoice.Vivid)) else listOf(colorsFor(choice))
        Row(Modifier.matchParentSize()) {
            sides.forEach { c ->
                Box(Modifier.weight(1f).fillMaxHeight().background(c.bgPrimary)) {
                    Box(Modifier.align(Alignment.TopStart).padding(start = 5.dp, top = 6.dp).size(width = 18.dp, height = 8.dp).clip(RoundedCornerShape(4.dp)).background(c.bgSurface))
                    Box(Modifier.align(Alignment.BottomEnd).padding(end = 5.dp, bottom = 6.dp).size(width = 18.dp, height = 8.dp).clip(RoundedCornerShape(4.dp)).background(c.accentSoft))
                    Box(Modifier.align(Alignment.BottomStart).padding(start = 6.dp, bottom = 7.dp).size(6.dp).clip(CircleShape).background(c.accent))
                }
            }
        }
    }
}

@Composable
private fun NoticeText(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = TalqTheme.colors.danger,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

/** The ERP's approval page (https, checked when the [ApproveTarget] was made) in a Custom Tab, else any browser. */
private fun openApprovalPage(context: Context, url: String): Boolean {
    val uri = Uri.parse(url)
    try {
        CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(context, uri)
        return true
    } catch (_: ActivityNotFoundException) {
    }
    return try {
        context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}

/** The privacy policy: the public PRIVACY.md of this app. */
private const val PRIVACY_URL = "https://github.com/kalinbogatzevski/talq-android/blob/main/PRIVACY.md"

/** Every version's changes: the public CHANGELOG.md of this app (published with each release). */
private const val CHANGES_URL = "https://github.com/kalinbogatzevski/talq-android/blob/main/CHANGELOG.md"

private enum class Tone { Good, Bad, Neutral }

private fun describe(status: PushStatus, appName: String): Triple<String, String?, Tone> = when (status) {
    PushStatus.Unknown -> Triple("Not set up", "Messages arrive while $appName is open.", Tone.Neutral)
    PushStatus.NoDistributor -> Triple(
        "No push app",
        "Install a push app (for example ntfy), open it once, then check again.",
        Tone.Neutral,
    )
    PushStatus.ServerDisabled -> Triple(
        "Off on the server",
        "Web push is off on the server: ask its admin to turn it on. Diagnostics has the command.",
        Tone.Neutral,
    )
    PushStatus.Registering -> Triple("Setting up…", null, Tone.Neutral)
    PushStatus.Active -> Triple("On", "You are notified while $appName is closed.", Tone.Good)
    is PushStatus.Error -> Triple("Not working", status.message, Tone.Bad)
}

/** Honor and Huawei stop apps in the background unless the user allows it per app. */
private fun isHonorOrHuawei(): Boolean =
    Build.MANUFACTURER.equals("HONOR", ignoreCase = true) || Build.MANUFACTURER.equals("HUAWEI", ignoreCase = true)

/** The app's page in the system notification settings (permission and channels). Also the list's Fix. */
internal fun openNotificationSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
    }
}

/** One channel's page in the system notification settings (its sound, importance, off). Also the list's Fix. */
internal fun openChannelSettings(context: Context, channelId: String) {
    val intent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        .putExtra(Settings.EXTRA_CHANNEL_ID, channelId)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        openNotificationSettings(context)
    }
}

/** Whether an incoming call may take the whole screen (always before Android 14). */
private fun canShowCallsFullScreen(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
        context.getSystemService(NotificationManager::class.java)?.canUseFullScreenIntent() != false

/** The system page that allows full-screen notifications for this app, else its notification settings. */
private fun openFullScreenCallSettings(context: Context) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        val intent = Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
            return
        } catch (_: ActivityNotFoundException) {
        }
    }
    openNotificationSettings(context)
}

/** Where to get a distributor: the installed app store if it knows ntfy, else its F-Droid page. */
private fun openDistributorStorePage(context: Context) {
    val candidates = listOf("market://details?id=$DISTRIBUTOR_PACKAGE", "https://f-droid.org/packages/$DISTRIBUTOR_PACKAGE/")
    for (uri in candidates) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        } catch (_: ActivityNotFoundException) {
        }
    }
}

private const val DISTRIBUTOR_PACKAGE = "io.heckel.ntfy"

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = TalqTheme.colors.textMuted,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 4.dp).semantics { heading() },
    )
}

@Composable
private fun Divider() {
    Spacer(Modifier.height(8.dp))
    HorizontalDivider(color = TalqTheme.colors.divider)
}

/**
 * A way in to the server that the organisation added and this account does not use yet (spec 5.15, rule 2): its host
 * with the registrable part in bold, as the organisation's card shows the server, and Use. A door never needs a
 * sign-out: Use takes it at once.
 */
@Composable
private fun EntryOfferRow(door: String, onUse: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            buildAnnotatedString {
                append("Another way in: ")
                append(hostLine(door))
            },
            style = MaterialTheme.typography.bodySmall,
            color = TalqTheme.colors.textSecondary,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        TextButton(onClick = onUse) { Text("Use") }
    }
}

/** [disc]: [value] is a state, so a disc in its colour is painted beside it. */
@Composable
private fun SettingRow(
    title: String,
    value: String,
    detail: String? = null,
    valueColor: Color = TalqTheme.colors.textSecondary,
    disc: Boolean = false,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(12.dp))
            if (disc) {
                StatusDisc(valueColor)
                Spacer(Modifier.width(8.dp))
            }
            // The disc carries the state; the words stay quiet unless they say something is wrong. A long value wraps
            // at its own end and never takes the title's room.
            Text(
                value, style = MaterialTheme.typography.bodyMedium,
                color = if (!disc || valueColor == TalqTheme.colors.danger) valueColor else TalqTheme.colors.textSecondary,
                maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End,
                modifier = Modifier.widthIn(max = 220.dp),
            )
        }
        if (detail != null) {
            Spacer(Modifier.height(2.dp))
            Text(detail, style = MaterialTheme.typography.bodySmall, color = TalqTheme.colors.textMuted)
        }
    }
}

/** A message alert and how it stands on this phone; a tap opens Android's own page for it. */
@Composable
private fun AlertRow(title: String, state: AlertState, onClick: () -> Unit) {
    val colors = TalqTheme.colors
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(12.dp))
        StatusDisc(
            when (state) {
                AlertState.On -> colors.online
                AlertState.Silent -> colors.amber
                AlertState.Off -> colors.danger
            },
        )
        Spacer(Modifier.width(8.dp))
        Text(
            when (state) {
                AlertState.On -> "On"
                AlertState.Silent -> "Silent"
                AlertState.Off -> "Off"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textSecondary,
        )
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = colors.textMuted, modifier = Modifier.padding(start = 4.dp))
    }
}

/** A row that opens something: another screen (a chevron) or a page in the browser ([outside], its own mark). */
@Composable
private fun LinkRow(title: String, detail: String, outside: Boolean = false, onClickLabel: String, onClick: () -> Unit) {
    val colors = TalqTheme.colors
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = onClickLabel, onClick = onClick)
            .padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
        }
        Icon(
            if (outside) Icons.AutoMirrored.Outlined.OpenInNew else Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null, tint = colors.textMuted, modifier = Modifier.padding(start = 8.dp).size(if (outside) 18.dp else 24.dp),
        )
    }
}

/** The server as a person reads it: its host (and port), no scheme or path. */
private fun serverHost(url: String): String = runCatching {
    val u = java.net.URI(url)
    (u.host ?: return url.removePrefix("https://")) + (if (u.port > 0) ":${u.port}" else "")
}.getOrDefault(url.removePrefix("https://"))
