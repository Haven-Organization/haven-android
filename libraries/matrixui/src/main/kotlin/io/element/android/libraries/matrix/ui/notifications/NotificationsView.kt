/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.matrix.ui.notifications

import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.element.android.compound.theme.ElementTheme
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.libraries.designsystem.components.avatar.Avatar
import io.element.android.libraries.designsystem.components.avatar.AvatarData
import io.element.android.libraries.designsystem.components.avatar.AvatarSize
import io.element.android.libraries.designsystem.components.avatar.AvatarType
import io.element.android.libraries.designsystem.components.button.BackButton
import io.element.android.libraries.designsystem.theme.components.CircularProgressIndicator
import io.element.android.libraries.designsystem.theme.components.Icon
import io.element.android.libraries.designsystem.theme.components.IconButton
import io.element.android.libraries.designsystem.theme.components.Scaffold
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.designsystem.theme.components.TextButton
import io.element.android.libraries.designsystem.theme.components.TopAppBar
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.ui.R
import kotlinx.coroutines.launch

/**
 * Haven: the bell that opens [NotificationsView]: on the room list's bar between Search and the menu, and left of
 * Social's feed filter or a page's chat button.
 */
@Composable
fun NotificationsButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    IconButton(onClick = onClick, modifier = modifier) {
        Icon(CompoundIcons.Notifications(), contentDescription = stringResource(R.string.haven_notifications))
    }
}

/**
 * Haven: the user's notifications (see [HavenNotificationsStore]), newest first, as Haven Desktop's notifications panel
 * lists them, in a page for a phone. [onOpen] opens one's event; [bottomPadding] leaves room below for a bar that stays
 * shown under the page (the room list's space bar), else the list goes down behind the navigation bar.
 */
@Composable
fun NotificationsView(
    onBack: () -> Unit,
    onOpen: (RoomId, EventId) -> Unit,
    modifier: Modifier = Modifier,
    bottomPadding: PaddingValues? = null,
) {
    BackHandler(onBack = onBack)
    val store = LocalHavenNotificationsStore.current
    // Haven: back from what was opened from here: the same list as before (see HavenNotifications.keptViews), so Back
    // returns to the same spot. Opened afresh, a new key, so from the top.
    val viewKey = androidx.compose.runtime.saveable.rememberSaveable { java.util.UUID.randomUUID().toString() }
    val kept = remember(viewKey) { store?.keptViews?.get(viewKey) }
    var items by remember { mutableStateOf(kept?.items ?: store?.latest?.notifications.orEmpty()) }
    var nextToken by remember { mutableStateOf(if (kept != null) kept.nextToken else store?.latest?.nextToken) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    // Whether the newest page has come in this time: until then, no older pages are loaded after the cached one
    var refreshed by remember { mutableStateOf(false) }
    // Haven: only the unread ones (not kept between visits), and how many pages in a row brought none of those: past a
    // few, older pages wait for Load more rather than reading the whole history
    var unreadOnly by remember { mutableStateOf(kept?.unreadOnly ?: false) }
    var pagesWithoutUnread by remember { mutableIntStateOf(kept?.pagesWithoutUnread ?: 0) }
    androidx.compose.runtime.SideEffect {
        store?.keptViews?.put(viewKey, HavenNotificationsStore.KeptView(items, nextToken, unreadOnly, pagesWithoutUnread))
    }
    val scope = rememberCoroutineScope()

    suspend fun loadNewest() {
        store ?: return
        loading = true
        failed = false
        // Shown as soon as the server's list is in, then again once its events are read
        // Haven: back here with older pages loaded: the newest page on top of them, rather than only it
        val older = if (kept != null) items else emptyList()
        fun newest(page: HavenNotificationsPage) {
            if (older.isEmpty()) {
                items = page.notifications
                nextToken = page.nextToken
            } else {
                val known = page.notifications.mapTo(HashSet()) { it.eventId }
                items = page.notifications + older.filter { it.eventId !in known }
            }
        }
        store.load(from = null, onQuick = { page ->
            newest(page)
            loading = false
        })
            .onSuccess { page ->
                newest(page)
                refreshed = true
            }
            .onFailure { failed = true }
        loading = false
    }

    suspend fun loadOlder() {
        val token = nextToken ?: return
        store ?: return
        loading = true
        failed = false
        fun append(page: HavenNotificationsPage, base: List<HavenNotification>) {
            val known = base.mapTo(HashSet()) { it.eventId }
            items = base + page.notifications.filter { it.eventId !in known }
        }
        val base = items
        // Still loading until its events are read: the next page waits for this one
        store.load(from = token, onQuick = { page -> append(page, base) })
            .onSuccess { page ->
                append(page, base)
                nextToken = page.nextToken
                pagesWithoutUnread = if (page.notifications.any { !it.read }) 0 else pagesWithoutUnread + 1
            }
            .onFailure { failed = true }
        loading = false
    }

    LaunchedEffect(Unit) { loadNewest() }

    // Haven: saved, for Back (see viewKey)
    val listState = rememberLazyListState()
    val nearEnd by remember {
        derivedStateOf {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            last >= listState.layoutInfo.totalItemsCount - 5
        }
    }
    val waitsForLoadMore = unreadOnly && pagesWithoutUnread >= MAX_PAGES_WITHOUT_UNREAD
    LaunchedEffect(nearEnd, refreshed, loading, failed, nextToken, waitsForLoadMore) {
        if (nearEnd && refreshed && !loading && !failed && nextToken != null && !waitsForLoadMore) loadOlder()
    }
    val shown = if (unreadOnly) items.filter { !it.read } else items

    fun open(notification: HavenNotification) {
        // Read once opened, like the room it opens in: it and the room's ones before it
        if (!notification.read) {
            items = items.map { markedRead(it, notification) }
            scope.launch { store?.markRead(notification) }
        }
        onOpen(notification.roomId, notification.eventId)
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                titleStr = stringResource(R.string.haven_notifications),
                navigationIcon = { BackButton(onClick = onBack) },
                actions = {
                    IconButton(
                        onClick = {
                            unreadOnly = !unreadOnly
                            pagesWithoutUnread = 0
                        },
                    ) {
                        Icon(
                            imageVector = CompoundIcons.Filter(),
                            contentDescription = stringResource(R.string.haven_notifications_unread_only),
                            tint = if (unreadOnly) ElementTheme.colors.iconAccentPrimary else ElementTheme.colors.iconPrimary,
                        )
                    }
                    IconButton(
                        enabled = items.any { !it.read },
                        onClick = {
                            val before = items
                            items = items.map { it.copy(read = true) }
                            scope.launch { store?.markAllRead(before) }
                        },
                    ) {
                        Icon(CompoundIcons.MarkAsRead(), contentDescription = stringResource(R.string.haven_notifications_mark_all_read))
                    }
                },
            )
        },
    ) { padding ->
        val listPadding = PaddingValues(
            top = padding.calculateTopPadding(),
            bottom = bottomPadding?.calculateBottomPadding() ?: padding.calculateBottomPadding(),
        )
        Box(Modifier.fillMaxSize()) {
            when {
                items.isEmpty() && loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                items.isEmpty() && failed -> Retry(Modifier.align(Alignment.Center).padding(listPadding)) { scope.launch { loadNewest() } }
                shown.isEmpty() && (nextToken == null || waitsForLoadMore || !refreshed) && !loading -> Text(
                    text = stringResource(if (unreadOnly) R.string.haven_notifications_empty_unread else R.string.haven_notifications_empty),
                    style = ElementTheme.typography.fontBodyLgRegular,
                    color = ElementTheme.colors.textSecondary,
                    modifier = Modifier.align(Alignment.Center).padding(listPadding).padding(24.dp),
                )
                else -> LazyColumn(
                    state = listState,
                    contentPadding = listPadding,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(shown, key = { it.eventId.value }) { notification ->
                        NotificationRow(notification, onClick = { open(notification) })
                    }
                    if (nextToken != null || failed) {
                        item(key = "footer") {
                            Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                                if (failed) {
                                    Retry { scope.launch { if (refreshed) loadOlder() else loadNewest() } }
                                } else if (waitsForLoadMore && !loading) {
                                    TextButton(
                                        text = stringResource(R.string.haven_notifications_load_more),
                                        onClick = {
                                            pagesWithoutUnread = 0
                                            scope.launch { loadOlder() }
                                        },
                                    )
                                } else {
                                    CircularProgressIndicator(Modifier.size(24.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Haven: how many older pages in a row without an unread one are loaded for "Unread only" before Load more. */
private const val MAX_PAGES_WITHOUT_UNREAD = 3

@Composable
private fun Retry(modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = stringResource(R.string.haven_notifications_failed),
            style = ElementTheme.typography.fontBodyMdRegular,
            color = ElementTheme.colors.textSecondary,
        )
        TextButton(text = stringResource(R.string.haven_notifications_retry), onClick = onClick)
    }
}

@Composable
private fun NotificationRow(notification: HavenNotification, onClick: () -> Unit) {
    val roomName = notification.roomName ?: notification.roomId.value
    val sender = notification.senderName ?: notification.senderId?.value
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Avatar(
            avatarData = AvatarData(notification.roomId.value, roomName, notification.roomAvatarUrl, AvatarSize.RoomListItem),
            avatarType = AvatarType.Room(),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = roomName,
                    style = ElementTheme.typography.fontBodyLgMedium.let { if (notification.read) it else it.copy(fontWeight = FontWeight.Bold) },
                    color = ElementTheme.colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = DateUtils.getRelativeTimeSpanString(notification.timestamp, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString(),
                    style = ElementTheme.typography.fontBodySmRegular,
                    color = if (notification.read) ElementTheme.colors.textSecondary else ElementTheme.colors.textActionAccent,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                val body = bodyOf(notification, sender)
                Text(
                    text = body,
                    style = ElementTheme.typography.fontBodyMdRegular.let {
                        if (notification.text == null && notification.kind == HavenNotification.Kind.Encrypted) it.copy(fontStyle = FontStyle.Italic) else it
                    },
                    color = ElementTheme.colors.textSecondary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (!notification.read) {
                    Spacer(Modifier.width(8.dp))
                    Box(
                        Modifier
                            .size(10.dp)
                            .background(
                                if (notification.highlight) ElementTheme.colors.iconCriticalPrimary else ElementTheme.colors.iconAccentPrimary,
                                CircleShape,
                            )
                    )
                }
            }
        }
    }
}

/** What [notification] says, after its sender's name outside a DM, or what it is when its text can't be shown. */
@Composable
private fun bodyOf(notification: HavenNotification, sender: String?): String {
    val text = when (notification.kind) {
        HavenNotification.Kind.Invite -> return stringResource(R.string.haven_notifications_invite, sender ?: "")
        HavenNotification.Kind.Encrypted -> notification.text ?: stringResource(R.string.haven_notifications_encrypted)
        HavenNotification.Kind.Emote -> return "* ${sender.orEmpty()} ${notification.text.orEmpty()}"
        HavenNotification.Kind.Message,
        HavenNotification.Kind.Other -> notification.text ?: stringResource(R.string.haven_notifications_other)
    }
    return if (sender != null && !notification.isDm) "$sender: $text" else text
}
