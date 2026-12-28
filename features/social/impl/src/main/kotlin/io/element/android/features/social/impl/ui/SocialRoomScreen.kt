/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.ui

import io.element.android.libraries.matrix.ui.formattedname.DisplayNameText
import io.element.android.libraries.matrix.ui.externalhandle.ExternalHandleBadge
import io.element.android.libraries.matrix.ui.externalhandle.rememberExternalHandle
import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.matrix.ui.formattedname.rememberProfileFormattedName
import io.element.android.libraries.matrix.ui.formattedname.FormattedName
import io.element.android.libraries.matrix.ui.formattedname.parseFormattedDisplayName
import io.element.android.libraries.matrix.ui.formattedname.rawFormattedRoomName
import io.element.android.libraries.matrix.ui.formattedname.rememberRoomFormattedName
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.element.android.compound.theme.ElementTheme
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.features.social.impl.R
import io.element.android.features.social.impl.SocialDeps
import io.element.android.features.social.impl.SocialNavigator
import io.element.android.features.social.impl.data.FeedPost
import io.element.android.features.social.impl.data.OwnProfileState
import io.element.android.features.social.impl.data.SocialRoomKind
import io.element.android.libraries.designsystem.components.avatar.Avatar
import io.element.android.libraries.designsystem.components.avatar.AvatarData
import io.element.android.libraries.designsystem.components.avatar.AvatarSize
import io.element.android.libraries.designsystem.components.avatar.AvatarType
import io.element.android.libraries.designsystem.components.button.BackButton
import io.element.android.libraries.designsystem.theme.components.Button
import io.element.android.libraries.designsystem.theme.components.ButtonSize
import io.element.android.libraries.designsystem.theme.components.CircularProgressIndicator
import io.element.android.libraries.designsystem.theme.components.FloatingActionButton
import io.element.android.libraries.designsystem.theme.components.HorizontalDivider
import io.element.android.libraries.designsystem.theme.components.Icon
import io.element.android.libraries.designsystem.theme.components.IconButton
import io.element.android.libraries.designsystem.theme.components.OutlinedButton
import io.element.android.libraries.designsystem.theme.components.Scaffold
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.toRoomIdOrAlias
import io.element.android.libraries.matrix.api.room.CurrentUserMembership
import io.element.android.libraries.matrix.api.room.join.JoinRule
import kotlinx.coroutines.launch
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import io.element.android.features.social.api.BannerImage
import io.element.android.features.social.api.LocalSocialBanners

/** A profile or group page opened from the feed, search, or a link. */
@Composable
fun SocialRoomScreen(
    deps: SocialDeps,
    navigator: SocialNavigator,
    roomId: RoomId,
    modifier: Modifier = Modifier,
    via: List<String> = emptyList(),
) {
    val interactions = rememberPostInteractionState()
    val callbacks = rememberPostCallbacks(deps, navigator, interactions)
    val kind by produceState<SocialRoomKind?>(null, roomId) { value = deps.repository.roomKind(roomId) }
    val page = rememberSocialPageState()
    Scaffold(
        modifier = modifier,
        topBar = {
            SocialPageTopBar(
                page = page,
                title = stringResource(if (kind == SocialRoomKind.Group) R.string.social_group else R.string.social_profile),
                navigationIcon = { BackButton(onClick = navigator::back) },
                actions = {
                    // Haven: Notifications, left of the chat button, like Haven Desktop's page bar
                    io.element.android.libraries.matrix.ui.notifications.NotificationsButton(onClick = navigator::openNotifications)
                    SocialPageChatButton(deps, navigator, roomId)
                },
            )
        },
    ) { padding ->
        // Haven: the page goes up under its bar (see SocialPageTopBar)
        Box(Modifier.padding(padding.withoutTop(page.header != null))) {
            SocialRoomContent(
                deps = deps,
                navigator = navigator,
                roomId = roomId,
                via = via,
                callbacks = callbacks,
                interactions = interactions,
                page = page,
            )
        }
    }
    PostInteractionOverlays(deps, interactions)
}

/** The chat button of [roomId]'s page, while the user is in it (the chat needs the room joined, like Haven Desktop's room bar). */
@Composable
fun SocialPageChatButton(deps: SocialDeps, navigator: SocialNavigator, roomId: RoomId) {
    val kind by produceState<SocialRoomKind?>(null, roomId) { value = deps.repository.roomKind(roomId) }
    val isJoined by produceState(false, roomId) {
        deps.matrixClient.getRoomInfoFlow(roomId).collect { value = it.orElse(null)?.currentUserMembership == CurrentUserMembership.JOINED }
    }
    if (isJoined && kind != null) {
        SocialChatButton(deps = deps, roomId = roomId, onClick = { navigator.openRoomChat(roomId) })
    }
}

/** Header (banner, avatar, name, bio, follow/members/settings) and posts of a profile or group room. */
@Composable
fun SocialRoomContent(
    deps: SocialDeps,
    navigator: SocialNavigator,
    roomId: RoomId,
    via: List<String>,
    callbacks: PostCallbacks,
    interactions: PostInteractionState? = null,
    page: SocialPageState = rememberSocialPageState(),
) {
    val scope = rememberCoroutineScope()
    // Haven: these start from what the page showed before another screen was opened over it (see SocialKept)
    val roomInfo by produceState(keptOr<io.element.android.libraries.matrix.api.room.RoomInfo?>("roomInfo:$roomId", null), roomId) {
        deps.matrixClient.getRoomInfoFlow(roomId).collect { value = it.orElse(null) }
    }
    Keep("roomInfo:$roomId", roomInfo)
    val membership = roomInfo?.currentUserMembership
    val isJoined = membership == CurrentUserMembership.JOINED
    val preview by produceState<io.element.android.libraries.matrix.api.room.preview.RoomPreviewInfo?>(null, roomId, isJoined) {
        if (!isJoined) {
            deps.matrixClient.getRoomPreview(roomId.toRoomIdOrAlias(), via).onSuccess { room ->
                value = room.previewInfo
                runCatching { room.close() }
            }
        }
    }
    // Haven: the room's current name, picture and bio from the server when the user isn't in it. The SDK keeps a room the
    // user has left (or was removed from) as it was then, and the preview may come from that copy too.
    val summary by produceState<RoomSummaryHeader?>(null, roomId, isJoined, roomInfo != null) {
        value = null
        if (!isJoined && roomInfo != null) {
            value = deps.httpApi.roomSummary(roomId.value, via).getOrNull()?.let(::RoomSummaryHeader)
        }
    }
    val kind by produceState(keptOr<SocialRoomKind?>("kind:$roomId", null), roomId, isJoined) { value = deps.repository.roomKind(roomId) }
    val owner by produceState(keptOr<String?>("owner:$roomId", null), roomId, isJoined) { value = deps.repository.profileOwner(roomId) }
    Keep("kind:$roomId", kind)
    Keep("owner:$roomId", owner)
    val banners = LocalSocialBanners.current
    val banner by produceState(banners?.cachedRoomBanner(roomId), roomId, isJoined) { value = banners?.roomBanner(roomId) }
    val ownProfile by deps.repository.ownProfile.collectAsState()
    val isOwnProfile = (ownProfile as? OwnProfileState.Linked)?.link?.roomId == roomId
    val isProfile = kind == SocialRoomKind.Profile || (kind == null && owner != null && preview == null)
    // Peeked pages (not following, world-readable room), like Haven Desktop: read-only until followed.
    val peekedPosts = remember(roomId) { androidx.compose.runtime.mutableStateListOf<FeedPost>() }
    var peekToken by remember(roomId) { mutableStateOf<String?>(null) }
    var peekExhausted by remember(roomId) { mutableStateOf(false) }
    val canPeek = !isJoined && preview?.isHistoryWorldReadable == true
    val joinedPosts by produceState(keptOr("posts:$roomId", emptyList<FeedPost>()), roomId, isJoined) {
        if (isJoined) {
            // Haven: replies too, for the Replies and Media tabs (see RoomTabs)
            deps.timelineStore.posts(roomId).collect { list -> value = list }
        }
    }
    Keep("posts:$roomId", joinedPosts)
    val allPosts = if (isJoined) joinedPosts else peekedPosts
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val name = summary?.name ?: roomInfo?.name ?: preview?.name ?: roomId.value
    val avatarUrl = if (summary != null) summary?.avatarUrl else roomInfo?.avatarUrl ?: preview?.avatarUrl
    val topic = if (summary != null) summary?.topic else roomInfo?.topic ?: preview?.topic
    val joinRule = roomInfo?.joinRule ?: preview?.joinRule
    val memberCount = roomInfo?.joinedMembersCount ?: preview?.numberOfJoinedMembers ?: 0L
    // MSC4501 "Following": a profile's own owner isn't counted as following themself.
    val followerCount = if (isProfile && isJoined) (memberCount - 1).coerceAtLeast(0) else memberCount
    val canPost = isJoined && (isOwnProfile || kind == SocialRoomKind.Group)
    // Whether the user can manage the room (change its name, picture or bio, or remove people): a gear for its settings
    // then, else "..." (the same screen, for its info, notifications and leaving).
    val canManage = roomInfo?.let { info ->
        val me = deps.matrixClient.sessionId
        me in info.creators || info.roomPowerLevels?.let { levels ->
            val mine = levels.powerLevelOf(me)
            with(levels.values) { listOf(roomName, roomAvatar, roomTopic, kick, ban).any { mine >= it } }
        } == true
    } == true
    // The profile's owner, for their user page (tapping the name or ID).
    val ownerUserId = owner?.takeIf { isProfile }?.let { runCatching { UserId(it) }.getOrNull() }
    // Haven: the page's tabs, like Haven Desktop's. Each visit starts on Posts with reposts shown; both stay while the
    // page does (when coming back from a post), and reposts are shown or hidden on Posts and Replies alike.
    var tab by rememberSaveable(roomId) { mutableStateOf(RoomTab.Posts) }
    var showReposts by rememberSaveable(roomId) { mutableStateOf(true) }
    val posts = remember(allPosts, tab, isProfile, ownerUserId, showReposts) {
        RoomTabs.postsOf(tab, allPosts, isProfile, ownerUserId, showReposts)
    }
    val mediaItems = remember(allPosts, tab, isProfile, ownerUserId) {
        if (tab == RoomTab.Media) RoomTabs.mediaOf(allPosts, isProfile, ownerUserId) else emptyList()
    }

    // Haven: like Haven Desktop's tabs, what's unread: a dot on Posts when a post by someone else is, on Replies when one
    // of its replies (cross-posted ones included) is too (or Posts has one); reading Posts leaves the replies unread.
    val readMarks by produceState<io.element.android.features.social.impl.data.SocialReadMarks?>(null, roomId, isJoined) {
        if (isJoined) deps.readState.marks(roomId).collect { value = it }
    }
    val topLevelPosts = remember(allPosts, isProfile, ownerUserId) { RoomTabs.postsOf(RoomTab.Posts, allPosts, isProfile, ownerUserId, true) }
    val withReplies = remember(allPosts, isProfile, ownerUserId) { RoomTabs.postsOf(RoomTab.Replies, allPosts, isProfile, ownerUserId, true) }
    val postsUnread = readMarks?.let { marks -> topLevelPosts.any(marks::isUnread) } == true
    // Cross-posted replies count here too, not on Posts
    val repliesUnread = readMarks?.let { marks -> withReplies.any { with(RoomTabs) { it.isReply } && marks.isUnread(it) } } == true
    val unreadTabs = buildSet {
        if (postsUnread) add(RoomTab.Posts)
        if (postsUnread || repliesUnread) add(RoomTab.Replies)
    }
    // The posts that were unread when the tab opened, for its jump to the first of them: noted before the tab marks
    // them read, and again while it had nothing loaded to note
    val unreadAtOpen = remember(roomId) { UnreadAtOpen() }
    val marks = readMarks
    if (tab != RoomTab.Media && marks != null && (unreadAtOpen.tab != tab || !unreadAtOpen.noted)) {
        val tabPosts = if (tab == RoomTab.Posts) topLevelPosts else withReplies
        unreadAtOpen.tab = tab
        unreadAtOpen.noted = tabPosts.isNotEmpty()
        unreadAtOpen.keys = tabPosts.filter(marks::isUnread).mapTo(HashSet()) { it.key }
    }
    // Set once the jump is used or dismissed, or its post has been seen; for the tab it was on
    var jumpDone by remember(roomId) { mutableStateOf<RoomTab?>(null) }
    val jumpIndex = if (tab == RoomTab.Media || jumpDone == tab || unreadAtOpen.tab != tab) {
        -1
    } else {
        posts.indexOfLast { it.key in unreadAtOpen.keys }
    }
    // Haven: the unread line, like a room's read marker: under the oldest listed post that was unread when the tab
    // opened (posts are newest first, so the unread ones are above it); none when that's the last post listed. It
    // stays for this visit to the tab, whether or not the jump is used or dismissed.
    val unreadLineKey = if (tab == RoomTab.Media || unreadAtOpen.tab != tab) {
        null
    } else {
        posts.indexOfLast { it.key in unreadAtOpen.keys }.takeIf { it in 0 until posts.lastIndex }?.let { posts[it].key }
    }
    var highlightedKey by remember(roomId) { mutableStateOf<String?>(null) }
    LaunchedEffect(highlightedKey) {
        if (highlightedKey != null) {
            kotlinx.coroutines.delay(2_000)
            highlightedKey = null
        }
    }
    // Opening a tab marks what it shows read, as new posts come in too: Posts and Media only the posts, Replies all
    val needsMarking = when (tab) {
        RoomTab.Replies -> postsUnread || repliesUnread || roomInfo?.isMarkedUnread == true
        else -> postsUnread || roomInfo?.isMarkedUnread == true
    }
    LaunchedEffect(roomId, tab, needsMarking, isJoined) {
        if (!isJoined || !needsMarking) return@LaunchedEffect
        kotlinx.coroutines.delay(500)
        if (tab == RoomTab.Replies) deps.readState.markAllRead(roomId) else deps.readState.markPostsRead(roomId)
    }

    fun membershipAction(action: suspend () -> Result<*>) {
        busy = true
        scope.launch {
            action().onFailure { error = it.message }
            deps.repository.refreshSocialRooms()
            busy = false
        }
    }

    val listState = page.listState
    // For the top bar, once the header below has scrolled under it
    val isProfilePage = isProfile
    SideEffect { page.header = SocialPageHeader(roomId, name, avatarUrl, banner, isProfilePage) }
    var headerCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    if (isJoined) PaginateOnScroll(listState, key = roomId) { deps.timelineStore.paginate(roomId) }
    if (canPeek) {
        PaginateOnScroll(listState, key = roomId to "peek") {
            if (peekExhausted) return@PaginateOnScroll false
            val page = deps.peek.roomPage(roomId, peekToken).getOrNull()
            if (page == null) {
                peekExhausted = true
                return@PaginateOnScroll false
            }
            peekedPosts.addAll(page.posts.filter { new -> peekedPosts.none { it.key == new.key } })
            peekToken = page.nextToken
            if (page.nextToken == null) peekExhausted = true
            page.nextToken != null
        }
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            item(key = "header") {
                Column(Modifier.onGloballyPositioned { headerCoordinates = it }) {
                    // Banner (MSC4221)
                    Box(
                        Modifier
                            .fillMaxWidth()
                            // Haven: up under the page's bar and the status bar too
                            .height(120.dp + with(LocalDensity.current) { page.barHeightPx.toDp() })
                            .background(ElementTheme.colors.bgSubtleSecondary)
                            .clickable(enabled = banner != null) { banner?.let { navigator.openImage(name, it, roomId) } },
                    ) {
                        banner?.let { url -> BannerImage(url, Modifier.fillMaxSize()) }
                    }
                    // Like Twitter: the avatar overlaps the banner, and the buttons get their own row right under the banner, so
                    // the name below starts under both and can never run into them. The name only moves down if the
                    // buttons need more room than the avatar.
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(Modifier.overlappingBanner()) {
                            Avatar(
                                avatarData = AvatarData(roomId.value, name, avatarUrl, AvatarSize.RoomDetailsHeader),
                                avatarType = if (isProfile) AvatarType.User else AvatarType.Room(),
                                forcedAvatarSize = 80.dp,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable(enabled = avatarUrl != null) { avatarUrl?.let { navigator.openImage(name, it, roomId) } },
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        Row(
                            modifier = Modifier.padding(top = HEADER_BUTTONS_TOP, bottom = HEADER_NAME_GAP),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                        if (isJoined) {
                            IconButton(onClick = { navigator.openRoomDetails(roomId) }) {
                                if (canManage) {
                                    Icon(CompoundIcons.Settings(), contentDescription = stringResource(R.string.social_settings))
                                } else {
                                    Icon(CompoundIcons.OverflowHorizontal(), contentDescription = stringResource(R.string.social_more))
                                }
                            }
                        }
                        if (!isOwnProfile) {
                            MembershipButton(
                                membership = membership ?: preview?.membership,
                                joinRule = joinRule,
                                isProfile = isProfile,
                                busy = busy,
                                onJoin = { membershipAction { deps.matrixClient.joinRoomByIdOrAlias(roomId.toRoomIdOrAlias(), via) } },
                                // The stock knock screen (follow wording): it waits for the invite and accepts it automatically.
                                onKnock = { navigator.openFollow(roomId, null, via) },
                                onLeave = {
                                    membershipAction {
                                        deps.timelineStore.forget(roomId)
                                        deps.matrixClient.getRoom(roomId)?.use { it.leave() } ?: Result.success(Unit)
                                    }
                                },
                            )
                        }
                        }
                    }
                    Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
                        // Haven: the room's formatted name (MSC4591), when it has one. Only joined rooms' are read from the
                        // room, so for a profile or group being peeked (not followed or joined), its m.room.name from the
                        // server; else, for a profile, its owner's formatted display name, if it's the same name.
                        val roomFormatted = rememberRoomFormattedName(roomId, name)
                        val peekedFormatted by produceState<FormattedName?>(null, roomId, name, canPeek) {
                            if (!canPeek) return@produceState
                            val content = deps.httpApi.getStateEventContent(roomId.value, "m.room.name", "").getOrNull()
                            value = parseFormattedDisplayName(rawFormattedRoomName(content), name)
                                ?.takeIf { content?.optString("name") == name }
                        }
                        val ownerFormatted = ownerUserId?.let { rememberProfileFormattedName(it, name) }
                        // On a profile, the name and ID open its owner's user page (message, block, ...).
                        val openOwner = Modifier.clickable(enabled = ownerUserId != null) { ownerUserId?.let(navigator::openUserDetails) }
                        DisplayNameText(
                            name = name,
                            formatted = summary?.formattedName ?: roomFormatted ?: peekedFormatted ?: ownerFormatted,
                            style = ElementTheme.typography.fontHeadingMdBold,
                            color = ElementTheme.colors.textPrimary,
                            modifier = openOwner.onGloballyPositioned { coordinates ->
                                val header = headerCoordinates?.takeIf { it.isAttached } ?: return@onGloballyPositioned
                                page.nameBottomPx = (header.localPositionOf(coordinates, Offset.Zero).y + coordinates.size.height).toInt()
                            },
                        )
                        val identifier = if (isProfile) owner else roomInfo?.canonicalAlias?.value ?: preview?.canonicalAlias?.value
                        identifier?.let {
                            Text(
                                it,
                                style = ElementTheme.typography.fontBodyMdRegular,
                                color = ElementTheme.colors.textSecondary,
                                modifier = openOwner,
                            )
                        }
                        // Haven: the owner's handle on another network, under their Matrix ID (MSC4607, MSC4503)
                        ownerUserId?.let { rememberExternalHandle(it) }?.let { handle ->
                            ExternalHandleBadge(handle, Modifier.padding(top = 2.dp))
                        }
                        topic?.takeIf { it.isNotBlank() }?.let {
                            CollapsibleSocialTopicText(topic = rememberHtmlTopic(roomId.value, it, deps) ?: it, deps = deps)
                        }
                        Text(
                            text = if (isProfile) {
                                pluralStringResource(R.plurals.social_followers, followerCount.toInt(), followerCount.toInt())
                            } else {
                                pluralStringResource(R.plurals.social_members, followerCount.toInt(), followerCount.toInt())
                            },
                            style = ElementTheme.typography.fontBodyMdMedium,
                            color = ElementTheme.colors.textActionAccent,
                            modifier = Modifier
                                .padding(top = 8.dp)
                                .clickable(enabled = isJoined) { navigator.openRoomMembers(roomId) },
                        )
                        error?.let {
                            Text(it, color = ElementTheme.colors.textCriticalPrimary, style = ElementTheme.typography.fontBodySmRegular)
                        }
                    }
                    HorizontalDivider()
                }
            }
            if (!isJoined && !canPeek) {
                item(key = "not-joined") {
                    EmptyStateInline(
                        stringResource(
                            when {
                                joinRule == JoinRule.Invite -> R.string.social_private_room
                                else -> R.string.social_follow_to_see
                            }
                        )
                    )
                }
            } else {
                item(key = "tabs") {
                    RoomTabRow(
                        selected = tab,
                        showReposts = showReposts,
                        unread = unreadTabs,
                        onSelect = { tab = it },
                        onShowRepostsChange = { showReposts = it },
                    )
                }
                if (tab == RoomTab.Media) {
                    if (mediaItems.isEmpty()) {
                        item(key = "empty") { EmptyStateInline(stringResource(R.string.social_no_media)) }
                    }
                    // Three square tiles a row, like Haven Desktop's
                    items(mediaItems.chunked(MEDIA_COLUMNS), key = { row -> "media:" + row.first().post.listKey }) { row ->
                        MediaTileRow(row, onOpen = { item -> navigator.openMediaGallery(mediaItems, mediaItems.indexOf(item)) })
                    }
                } else {
                    if (posts.isEmpty()) {
                        item(key = "empty") { EmptyStateInline(stringResource(R.string.social_no_posts)) }
                    }
                    items(posts, key = { it.key }) { post ->
                        // Haven: the post jumped to, highlighted for a moment
                        val highlight by androidx.compose.animation.animateColorAsState(
                            if (post.key == highlightedKey) ElementTheme.colors.bgAccentSelected else androidx.compose.ui.graphics.Color.Transparent,
                            label = "jump-highlight",
                        )
                        Box(Modifier.background(highlight)) {
                            // The unread line instead of its divider, so the posts keep their spacing
                            PostTile(post = post, deps = deps, callbacks = callbacks, showDivider = post.key != unreadLineKey)
                        }
                        if (post.key == unreadLineKey) UnreadLine()
                    }
                }
            }
        }
        if (jumpIndex >= 0) {
            val jumpKey = posts[jumpIndex].key
            // Like the room timeline's jump to its read marker, it goes once that post has been seen
            val seen by remember(jumpKey) { derivedStateOf { listState.layoutInfo.visibleItemsInfo.any { it.key == jumpKey } } }
            LaunchedEffect(seen) { if (seen) jumpDone = tab }
            JumpToUnreadBar(
                onJump = {
                    val index = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == jumpKey }?.index
                        // After the header and the tabs
                        ?: (2 + jumpIndex)
                    scope.launch {
                        // Not right at the top, under the page's bar
                        listState.animateScrollToItem(index, scrollOffset = -listState.layoutInfo.viewportSize.height / 4)
                        highlightedKey = jumpKey
                        jumpDone = tab
                    }
                },
                onDismiss = { jumpDone = tab },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp),
            )
        }
        if (canPost && interactions != null) {
            FloatingActionButton(
                onClick = { navigator.openComposer(ComposeMode.NewPost(roomId)) },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(16.dp),
            ) {
                Icon(CompoundIcons.Compose(), contentDescription = stringResource(R.string.social_post))
            }
        }
    }
}

/** Haven: which posts were unread when a tab opened, kept (not as state) as Haven Desktop keeps them in a ref. */
private class UnreadAtOpen {
    var tab: RoomTab? = null
    var noted = false
    var keys: Set<String> = emptySet()
}

private val AVATAR_BANNER_OVERLAP = 36.dp

/** Space between the header's avatar or buttons and the name under them. */
internal val HEADER_NAME_GAP = 12.dp

/** Space between the banner and the header's buttons, on their own row under it. */
internal val HEADER_BUTTONS_TOP = 12.dp

/**
 * A profile header's avatar: drawn [AVATAR_BANNER_OVERLAP] up into the banner above it, taking up only what's left
 * below the banner, plus [HEADER_NAME_GAP] before the name.
 */
internal fun Modifier.overlappingBanner(): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    val overlap = AVATAR_BANNER_OVERLAP.roundToPx()
    layout(placeable.width, placeable.height - overlap + HEADER_NAME_GAP.roundToPx()) {
        placeable.place(0, -overlap)
    }
}

@Composable
private fun MembershipButton(
    membership: CurrentUserMembership?,
    joinRule: JoinRule?,
    isProfile: Boolean,
    busy: Boolean,
    onJoin: () -> Unit,
    onKnock: () -> Unit,
    onLeave: () -> Unit,
) {
    val follow = if (isProfile) R.string.social_follow else R.string.social_join
    when {
        membership == CurrentUserMembership.JOINED -> OutlinedButton(
            text = stringResource(if (isProfile) R.string.social_unfollow else R.string.social_leave),
            onClick = onLeave,
            showProgress = busy,
            size = ButtonSize.Medium,
        )
        membership == CurrentUserMembership.INVITED -> Button(
            text = stringResource(R.string.social_accept_invite),
            onClick = onJoin,
            showProgress = busy,
            size = ButtonSize.Medium,
        )
        membership == CurrentUserMembership.KNOCKED -> OutlinedButton(
            text = stringResource(R.string.social_request_sent),
            onClick = {},
            enabled = false,
            size = ButtonSize.Medium,
        )
        joinRule == JoinRule.Knock || joinRule is JoinRule.KnockRestricted -> Button(
            text = stringResource(if (isProfile) R.string.social_request_follow else R.string.social_request_join),
            onClick = onKnock,
            showProgress = busy,
            size = ButtonSize.Medium,
        )
        joinRule == JoinRule.Invite -> OutlinedButton(
            text = stringResource(R.string.social_private),
            onClick = {},
            enabled = false,
            size = ButtonSize.Medium,
        )
        else -> Button(text = stringResource(follow), onClick = onJoin, showProgress = busy, size = ButtonSize.Medium)
    }
}

@Composable
fun SocialRoomRow(
    roomId: String,
    name: String?,
    avatarUrl: String?,
    topic: String?,
    memberCount: Long,
    isProfile: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(
            avatarData = AvatarData(roomId, name, avatarUrl, AvatarSize.RoomListItem),
            avatarType = if (isProfile) AvatarType.User else AvatarType.Room(),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            // Haven: the room's formatted name (MSC4591), when it has one
            val formattedName = remember(roomId) { runCatching { RoomId(roomId) }.getOrNull() }
                ?.let { rememberRoomFormattedName(it, name) }
            DisplayNameText(
                name = name ?: roomId,
                formatted = formattedName,
                style = ElementTheme.typography.fontBodyLgMedium,
                color = ElementTheme.colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            topic?.takeIf { it.isNotBlank() }?.let {
                Text(topicPlainText(it), style = ElementTheme.typography.fontBodySmRegular, color = ElementTheme.colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(
                text = pluralStringResource(
                    if (isProfile) R.plurals.social_followers else R.plurals.social_members,
                    memberCount.toInt(),
                    memberCount.toInt(),
                ),
                style = ElementTheme.typography.fontBodySmRegular,
                color = ElementTheme.colors.textSecondary,
            )
        }
    }
}

@Composable
fun EmptyStateInline(text: String) {
    Text(
        text = text,
        style = ElementTheme.typography.fontBodyLgRegular,
        color = ElementTheme.colors.textSecondary,
        modifier = Modifier
            .fillMaxWidth()
            .padding(32.dp),
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
    )
}

/** [this] without its top, for a page that goes up under its bar ([SocialPageTopBar]), when [enabled]. */
@Composable
fun PaddingValues.withoutTop(enabled: Boolean): PaddingValues {
    if (!enabled) return this
    val direction = LocalLayoutDirection.current
    return PaddingValues(
        start = calculateStartPadding(direction),
        end = calculateEndPadding(direction),
        bottom = calculateBottomPadding(),
    )
}

/** The header fields of a room summary (`/room_summary`); null when the server doesn't set them. */
private class RoomSummaryHeader(json: org.json.JSONObject) {
    val name: String? = json.optString("name").takeIf { json.has("name") && it.isNotBlank() }
    val avatarUrl: String? = json.optString("avatar_url").takeIf { json.has("avatar_url") && it.isNotBlank() }
    val topic: String? = json.optString("topic").takeIf { json.has("topic") && it.isNotBlank() }

    /** The formatted name (MSC4591), if the server includes it in the summary. */
    val formattedName: FormattedName? = parseFormattedDisplayName(rawFormattedRoomName(json), name)
}

/** Haven: a page tab's unread line, the unread posts being above it: the look of a room timeline's read marker. */
@Composable
private fun UnreadLine() {
    val color = chat.schildi.theme.ScTheme.exposures.unreadIndicatorLine ?: ElementTheme.colors.textActionAccent
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp),
        horizontalAlignment = Alignment.End,
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = stringResource(R.string.social_unread_line).uppercase(),
            style = ElementTheme.typography.fontBodySmMedium,
            color = color,
        )
        io.element.android.libraries.designsystem.theme.components.HorizontalDivider(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp),
            color = color,
            thickness = chat.schildi.theme.ScTheme.exposures.unreadIndicatorThickness,
        )
    }
}
