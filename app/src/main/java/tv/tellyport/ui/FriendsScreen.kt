package tv.tellyport.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.mikelward.androidlog.safe
import kotlinx.serialization.json.Json
import tv.tellyport.R
import tv.tellyport.data.Friend
import tv.tellyport.data.FriendCheck
import tv.tellyport.data.InviteState
import tv.tellyport.log.TellyportLog
import tv.tellyport.ui.components.TellyportClickableSurface
import tv.tellyport.ui.components.TellyportConfirmButton
import tv.tellyport.ui.components.TellyportSecondaryButton
import tv.tellyport.ui.components.TellyportSelectableChip
import tv.tellyport.ui.components.TellyportTvTextField
import tv.tellyport.ui.theme.TellyportColors
import tv.tellyport.ui.theme.TellyportTextSize

/** What came of a friend's Test button, until another is pressed. */
sealed interface FriendTest {
    data object Idle : FriendTest
    data class Running(val friendId: String) : FriendTest
    data class Done(val friendId: String, val message: String) : FriendTest
}

/**
 * Settings' Friends page: who shares their connection, who's been asked, and how each is going.
 * Selecting one opens them, over the list.
 */
@Composable
fun FriendsScreen(
    state: TellyportUiState,
    test: FriendTest,
    onSave: (Friend) -> Unit,
    onDelete: (Friend) -> Unit,
    onTest: (Friend) -> Unit,
    onBack: () -> Unit,
    onDismissBanner: () -> Unit,
    nowMillis: Long = System.currentTimeMillis(),
    initiallyOpen: Friend? = null
) {
    // Kept as text, so what's typed survives the app being recreated.
    var openJson by rememberSaveable { mutableStateOf(initiallyOpen?.let(::friendToJson)) }
    var lastOpenId by rememberSaveable { mutableStateOf<String?>(null) }
    val open = remember(openJson) { openJson?.let(::friendFromJson) }
    val close = { openJson = null }
    BackHandler(enabled = open != null) { close() }

    key(open?.id) {
        if (open == null) {
            SettingsPageFrame(
                title = stringResource(R.string.friends),
                bannerMessage = state.bannerMessage,
                onBack = onBack,
                onDismissBanner = onDismissBanner,
                onRefresh = null
            ) {
                FriendList(state, nowMillis, lastOpenId) {
                    lastOpenId = it.id
                    openJson = friendToJson(it)
                }
            }
        } else {
            val saved = state.friends.firstOrNull { it.id == open.id }
            SettingsPageFrame(
                title = saved?.name ?: stringResource(R.string.add_friend),
                bannerMessage = state.bannerMessage,
                onBack = close,
                onDismissBanner = onDismissBanner,
                onRefresh = null
            ) {
                FriendEditor(
                    draft = open,
                    saved = saved,
                    state = state,
                    test = test,
                    nowMillis = nowMillis,
                    onChange = { openJson = friendToJson(it) },
                    onSave = {
                        onSave(open)
                        close()
                    },
                    onDelete = {
                        onDelete(open)
                        close()
                    },
                    onTest = { saved?.let(onTest) }
                )
            }
        }
    }
}

private fun friendToJson(friend: Friend): String = Json.encodeToString(Friend.serializer(), friend)
private fun friendFromJson(json: String): Friend = Json.decodeFromString(Friend.serializer(), json)

/** Puts focus where the remote should start, once it's laid out. */
@Composable
private fun FocusOnce(target: FocusRequester) {
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { target.requestFocus() }
            .onFailure { TellyportLog.event("friends: Couldn't focus the page: %s", safe(it.javaClass.simpleName)) }
    }
}

@Composable
private fun FriendList(state: TellyportUiState, nowMillis: Long, lastOpenId: String?, onOpen: (Friend) -> Unit) {
    val focus = remember { FocusRequester() }
    val byName = state.friends.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    val (sharing, others) = byName.partition { it.connection != null }
    val ordered = sharing + others
    val focused = ordered.firstOrNull { it.id == lastOpenId } ?: ordered.firstOrNull()
    FocusOnce(focus)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (ordered.isEmpty()) {
            Text(
                text = stringResource(R.string.friends_empty),
                color = TellyportColors.TextSecondary,
                fontSize = TellyportTextSize.Body
            )
        }
        ordered.forEach { friend ->
            key(friend.id) {
                FriendRow(
                    friend = friend,
                    state = state,
                    nowMillis = nowMillis,
                    modifier = if (friend == focused) Modifier.focusRequester(focus) else Modifier,
                    onClick = { onOpen(friend) }
                )
            }
        }
        TellyportSecondaryButton(
            text = stringResource(R.string.add_friend),
            icon = Icons.Rounded.Add,
            onClick = { onOpen(Friend(name = "", state = InviteState.INVITED, invitedAtMillis = nowMillis)) },
            modifier = Modifier
                .padding(top = 8.dp)
                .then(if (focused == null) Modifier.focusRequester(focus) else Modifier)
        )
    }
}

@Composable
private fun FriendRow(friend: Friend, state: TellyportUiState, nowMillis: Long, modifier: Modifier, onClick: () -> Unit) {
    val status = friendStatus(friend, state)
    val check = state.friendChecks[friend.id]
    TellyportClickableSurface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        containerColor = TellyportColors.Surface,
        contentColor = TellyportColors.TextPrimary,
        focusedContainerColor = TellyportColors.SurfaceFocused,
        focusedContentColor = Color.White,
        border = BorderStroke(1.dp, TellyportColors.BorderSubtle),
        focusedBorder = BorderStroke(2.5.dp, TellyportColors.FocusRing),
        focusedScale = 1f
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = friend.name,
                    color = TellyportColors.TextPrimary,
                    fontSize = TellyportTextSize.Body,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val about = listOf(friend.place.ifBlank { check.comesOutIn().orEmpty() }, friend.note)
                    .filter { it.isNotBlank() }
                if (about.isNotEmpty()) Detail(about.joinToString(" · "), maxLines = 2)
            }
            Column(
                Modifier.weight(1f),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                StatusText(status)
                friendDetail(friend, status, check, nowMillis)?.let { Detail(it, maxLines = 2, align = TextAlign.End) }
            }
        }
    }
}

@Composable
private fun StatusText(status: FriendStatus) {
    Text(
        text = stringResource(friendStatusLabel(status)),
        color = when (status) {
            FriendStatus.WORKING, FriendStatus.ONLINE -> TellyportColors.Success
            FriendStatus.OFFLINE, FriendStatus.NOT_CONNECTING, FriendStatus.CONNECTION_GONE -> TellyportColors.Warning
            else -> TellyportColors.TextPrimary
        },
        fontSize = TellyportTextSize.Body,
        fontWeight = FontWeight.Medium
    )
}

@Composable
private fun Detail(text: String, maxLines: Int = Int.MAX_VALUE, align: TextAlign = TextAlign.Start) {
    Text(
        text = text,
        color = TellyportColors.TextSecondary,
        fontSize = TellyportTextSize.Secondary,
        textAlign = align,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis
    )
}

internal fun friendStatus(friend: Friend, state: TellyportUiState): FriendStatus =
    friendStatus(friend, state.friendChecks[friend.id], state.profiles, state.embeddedTailscaleStatus.exitNodes)

@StringRes
internal fun friendStatusLabel(status: FriendStatus): Int = when (status) {
    FriendStatus.WORKING -> R.string.friend_working
    FriendStatus.ONLINE -> R.string.friend_online
    FriendStatus.OFFLINE -> R.string.friend_offline
    FriendStatus.NOT_CONNECTING -> R.string.friend_not_connecting
    FriendStatus.NOT_USED -> R.string.friend_not_used
    FriendStatus.CONNECTION_GONE -> R.string.friend_connection_gone
    FriendStatus.NOT_INVITED -> R.string.friend_not_invited
    FriendStatus.INVITED -> R.string.friend_invited
    FriendStatus.SETTING_UP -> R.string.friend_setting_up
    FriendStatus.CANT_SHARE -> R.string.friend_cant_share
}

/** Where a check saw it come out: the city, or else the country. */
private fun FriendCheck?.comesOutIn(): String? =
    this?.city?.takeIf { it.isNotBlank() } ?: this?.countryCode?.let { countryName(it) ?: it }

/** When whatever [status] says happened, or null when that isn't known. */
@Composable
private fun friendDetail(friend: Friend, status: FriendStatus, check: FriendCheck?, nowMillis: Long): String? {
    val used = check?.lastWorkedAtMillis?.takeIf { it > 0L }?.let {
        daysAgo(it, nowMillis, R.string.last_used_today, R.string.last_used_yesterday, R.plurals.last_used_days_ago)
    }
    return when (status) {
        FriendStatus.WORKING, FriendStatus.ONLINE, FriendStatus.OFFLINE -> used
        FriendStatus.NOT_CONNECTING -> listOfNotNull(
            check?.failingSinceMillis?.takeIf { it > 0L }?.let {
                daysAgo(it, nowMillis, R.string.since_today, R.string.since_yesterday, R.plurals.since_days_ago)
            },
            used
        ).joinToString(" · ").ifEmpty { null }
        FriendStatus.INVITED -> friend.invitedAtMillis.takeIf { it > 0L }?.let {
            daysAgo(it, nowMillis, R.string.today, R.string.yesterday, R.plurals.days_ago)
        }
        FriendStatus.SETTING_UP -> invitedLine(friend, nowMillis)
        else -> null
    }
}

@Composable
private fun invitedLine(friend: Friend, nowMillis: Long): String? = friend.invitedAtMillis.takeIf { it > 0L }?.let {
    daysAgo(it, nowMillis, R.string.invited_today, R.string.invited_yesterday, R.plurals.invited_days_ago)
}

@Composable
private fun daysAgo(thenMillis: Long, nowMillis: Long, @StringRes today: Int, @StringRes yesterday: Int, daysAgo: Int): String =
    when (val days = daysBetween(thenMillis, nowMillis)) {
        0 -> stringResource(today)
        1 -> stringResource(yesterday)
        else -> pluralStringResource(daysAgo, days, days)
    }

private const val DAY_MILLIS = 24 * 60 * 60 * 1000L

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FriendEditor(
    draft: Friend,
    saved: Friend?,
    state: TellyportUiState,
    test: FriendTest,
    nowMillis: Long,
    onChange: (Friend) -> Unit,
    onSave: () -> Unit,
    onDelete: () -> Unit,
    onTest: () -> Unit
) {
    val start = remember { FocusRequester() }
    FocusOnce(start)
    val testable = saved?.connection?.let { testProfile(it, state.profiles) } != null

    if (saved?.connection != null) {
        val status = friendStatus(saved, state)
        val check = state.friendChecks[saved.id]
        SetupCard {
            StatusText(status)
            friendDetail(saved, status, check, nowMillis)?.let { Detail(it) }
            check.comesOutIn()?.let { Detail(stringResource(R.string.comes_out_in, it)) }
            if (testable) {
                val running = (test as? FriendTest.Running)?.friendId == saved.id
                TellyportSecondaryButton(
                    text = stringResource(if (running) R.string.testing else R.string.test_connection),
                    icon = Icons.Rounded.NetworkCheck,
                    onClick = { if (test !is FriendTest.Running) onTest() },
                    modifier = Modifier.focusRequester(start)
                )
                Detail(
                    (test as? FriendTest.Done)?.takeIf { it.friendId == saved.id }?.message
                        ?: stringResource(R.string.test_connection_detail)
                )
            } else if (status != FriendStatus.CONNECTION_GONE) {
                Detail(stringResource(R.string.connection_not_here))
            }
        }
    }

    SetupCard {
        FriendField(
            value = draft.name,
            label = stringResource(R.string.friend_name),
            focusRequester = start.takeUnless { testable },
            onChange = { onChange(draft.copy(name = it.take(Friend.MAX_NAME))) }
        )
        FriendField(
            value = draft.place,
            label = stringResource(R.string.friend_place),
            onChange = { onChange(draft.copy(place = it.take(Friend.MAX_NAME))) }
        )
        FriendField(
            value = draft.note,
            label = stringResource(R.string.friend_note),
            onChange = { onChange(draft.copy(note = it.take(Friend.MAX_NOTE))) }
        )
    }

    SetupCard(title = stringResource(R.string.invitation)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            InviteState.entries.forEach { choice ->
                TellyportSelectableChip(
                    label = stringResource(
                        when (choice) {
                            InviteState.NOT_INVITED -> R.string.friend_not_invited
                            InviteState.INVITED -> R.string.friend_invited
                            InviteState.SETTING_UP -> R.string.friend_setting_up
                            InviteState.CANT_SHARE -> R.string.friend_cant_share
                        }
                    ),
                    selected = draft.state == choice,
                    onClick = { onChange(draft.withState(choice, nowMillis)) }
                )
            }
        }
        invitedLine(draft, nowMillis)?.let { line ->
            Text(line, color = TellyportColors.TextPrimary, fontSize = TellyportTextSize.Body)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TellyportSecondaryButton(
                    text = stringResource(R.string.a_day_earlier),
                    onClick = { onChange(draft.copy(invitedAtMillis = draft.invitedAtMillis - DAY_MILLIS)) }
                )
                TellyportSecondaryButton(
                    text = stringResource(R.string.a_day_later),
                    onClick = { onChange(draft.copy(invitedAtMillis = minOf(draft.invitedAtMillis + DAY_MILLIS, nowMillis))) }
                )
            }
        }
    }

    SetupCard(title = stringResource(R.string.their_connection)) {
        val choices = remember(draft.connection, state.friends, state.profiles) {
            connectionChoices(draft, state.friends, state.profiles)
        }
        if (choices.isEmpty()) {
            Detail(stringResource(R.string.no_connections_yet))
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TellyportSelectableChip(
                    label = stringResource(R.string.none_yet),
                    selected = draft.connection == null,
                    onClick = { onChange(draft.copy(connection = null)) }
                )
                choices.forEach { choice ->
                    TellyportSelectableChip(
                        label = listOf(choice.profileName, choice.connection.name).filter { it.isNotBlank() }.distinct().joinToString(" · "),
                        selected = draft.connection == choice.connection,
                        onClick = { onChange(draft.copy(connection = choice.connection)) }
                    )
                }
            }
        }
    }

    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TellyportSecondaryButton(
            text = stringResource(R.string.save_profile),
            icon = Icons.Rounded.Check,
            enabled = draft.name.isNotBlank(),
            onClick = onSave
        )
        if (saved != null) {
            TellyportConfirmButton(
                text = stringResource(R.string.delete),
                confirmText = stringResource(R.string.delete_2, saved.name),
                icon = Icons.Rounded.Delete,
                onConfirm = onDelete
            )
        }
    }
}

/** With the invitation at [state]: dated today when it's the first time they're asked. */
internal fun Friend.withState(state: InviteState, nowMillis: Long): Friend = copy(
    state = state,
    invitedAtMillis = when {
        state == InviteState.NOT_INVITED -> 0L
        invitedAtMillis > 0L -> invitedAtMillis
        else -> nowMillis
    }
)

@Composable
private fun FriendField(value: String, label: String, onChange: (String) -> Unit, focusRequester: FocusRequester? = null) {
    TellyportTvTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label, color = TellyportColors.TextSecondary, fontSize = TellyportTextSize.Secondary) },
        focusRequester = focusRequester,
        focusTag = label,
        modifier = Modifier.fillMaxWidth()
    )
}
