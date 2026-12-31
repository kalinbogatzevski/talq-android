package talq.app.ui.chatlist

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import talq.app.OtherAccounts
import talq.app.data.Account
import talq.app.data.Accounts
import talq.app.theme.TalqTheme
import talq.core.folders.roomFolderMember
import talq.core.model.Room
import talq.core.model.RoomFilter
import talq.core.model.RoomSort
import talq.core.model.showsRoom
import talq.core.model.sortRooms
import talq.core.repo.listedRoom

// The chats of all accounts in one list (TalQ for desktop's third view of several accounts): the ones of the account on the
// screen as ever, those of the others among them in the same order, each with a tag of its account. A tap on another account's
// chat brings that account on the screen and opens it there. Folders are one account's, so "All" has none. Where there are two
// accounts or more, tabs above the list pick "All" or one of them.

/** A row of the one list. [from]: the account it is of when that is not the one on the screen. [muted]: its grey part. */
internal class AnyRoom(val key: String, val room: Room, val muted: Int, val from: OtherAccounts.Listed?)

/** As many as there can be accounts, none of them a presence or shift colour; 3:1 or better on every theme's grounds. */
private val AccountHues = listOf(Color(0xFF4D93E6), Color(0xFFD9679F), Color(0xFFA77BE8), Color(0xFFC2803D), Color(0xFF7D8FA3))

/** The colour that stands for [account] on its tag and its tab: by its place among the [accounts], so no two are alike. */
internal fun accountHue(accounts: List<Account>, account: Account): Color =
    AccountHues[accounts.indexOfFirst { it.slot == account.slot }.coerceAtLeast(0) % AccountHues.size]

/**
 * [own], the rows of the account on the screen as its list has them, and what [filter] and the search ([matches]) show of the
 * [others], in the order [sort]. [mutedOwn]: the grey numbers of [own] by token. Two that are alike in that order stand as their
 * [accounts] do, whichever of them is on the screen ([here]).
 */
internal fun allRooms(
    accounts: List<Account>, here: String,
    own: List<Room>, mutedOwn: Map<String, Int>, others: Map<String, OtherAccounts.Listed>,
    sort: RoomSort, filter: RoomFilter, matches: (Room) -> Boolean,
): List<AnyRoom> {
    val rows = LinkedHashMap<String, AnyRoom>()
    for (account in accounts) if (account.slot == here) {
        for (room in own) rows[room.token] = AnyRoom(room.token, room, mutedOwn[room.token] ?: 0, null)
    } else others[account.slot]?.let { list -> for (room in list.rooms) {
        val counted = listedRoom(room, null, null)
        if (!showsRoom(filter, counted.room) || !matches(room)) continue
        // ":" cannot be in a room token: two accounts on one server have conversations in common.
        val key = "o:" + list.account.slot + ":" + room.token
        rows[key] = AnyRoom(key, counted.room, counted.muted, list)
    } }
    // Sorted under their keys, which are the only thing about them that is not the server's.
    val order = sortRooms(rows.values.map { it.room.copy(token = it.key) }, sort, unread = { it.loud(rows.getValue(it.token).muted) })
    return order.map { rows.getValue(it.token) }
}

private fun Room.loud(muted: Int): Int = roomFolderMember(this, countMuted = false, mutedPart = muted).unread

/** What wants attention in an account that is not on the screen, for its tab. */
internal fun loudIn(list: OtherAccounts.Listed?): Int =
    list?.rooms.orEmpty().sumOf { room -> if (room.isArchived) 0 else listedRoom(room, null, null).let { it.room.loud(it.muted) } }

/** "All" and the accounts. [together]: "All" is lit, else [here]. [loud]: the unread number of each, by slot. */
@Composable
internal fun AccountTabs(accounts: Accounts, all: List<Account>, here: String, together: Boolean, loud: (String) -> Int, onPick: (slot: String?) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AccountTab("All", null, together, 0) { onPick(null) }
        for (account in all) {
            AccountTab(accounts.shortName(account), accountHue(all, account), !together && account.slot == here, loud(account.slot)) { onPick(account.slot) }
        }
    }
}

@Composable
private fun AccountTab(name: String, hue: Color?, selected: Boolean, loud: Int, onClick: () -> Unit) {
    val colors = TalqTheme.colors
    Row(
        Modifier
            .height(36.dp)
            .clip(CircleShape)
            .background(if (selected) colors.accentSoft else Color.Transparent)
            .then(if (selected) Modifier else Modifier.border(1.dp, colors.divider, CircleShape))
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = if (loud > 0) "$name, $loud unread" else name }
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (hue != null) {
            Box(Modifier.size(9.dp).clip(RoundedCornerShape(3.dp)).background(hue))
            Spacer(Modifier.width(7.dp))
        }
        Text(
            name,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) colors.accentSoftInk else colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 180.dp),
        )
        if (loud > 0) {
            Spacer(Modifier.width(7.dp))
            Badge(countText(loud), muted = false)
        }
    }
}

/** Whose chat a row is, in the one list. */
@Composable
internal fun AccountTag(name: String, hue: Color, modifier: Modifier = Modifier) {
    Row(modifier.semantics(mergeDescendants = true) { contentDescription = "In the account $name" }, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(RoundedCornerShape(2.dp)).background(hue))
        Spacer(Modifier.width(4.dp))
        Text(
            name, style = MaterialTheme.typography.labelSmall, color = TalqTheme.colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 96.dp),
        )
    }
}
