/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.element.android.compound.theme.ElementTheme
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.features.social.api.BannerBackdrop
import io.element.android.libraries.designsystem.theme.aliasScreenTitle
import io.element.android.features.social.impl.R
import io.element.android.features.social.impl.SocialDeps
import io.element.android.libraries.designsystem.atomic.atoms.UnreadIndicatorAtom
import io.element.android.libraries.designsystem.components.avatar.Avatar
import io.element.android.libraries.designsystem.components.avatar.AvatarData
import io.element.android.libraries.designsystem.components.avatar.AvatarSize
import io.element.android.libraries.designsystem.components.avatar.AvatarType
import io.element.android.libraries.designsystem.theme.components.Icon
import io.element.android.libraries.designsystem.theme.components.IconButton
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.designsystem.theme.components.TopAppBar
import io.element.android.libraries.designsystem.theme.components.toScTopAppBarColors
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.room.RoomNotificationMode
import io.element.android.libraries.matrix.ui.formattedname.DisplayNameText
import io.element.android.libraries.matrix.ui.formattedname.rememberRoomFormattedName
import kotlinx.coroutines.launch

/** What a profile or group page's top bar shows once the page's own header has scrolled away. */
data class SocialPageHeader(
    val roomId: RoomId,
    val name: String,
    val avatarUrl: String?,
    val banner: String?,
    val isProfile: Boolean,
)

/**
 * A profile or group page's scroll, shared by the page ([SocialRoomContent]) and its top bar ([SocialPageTopBar]): once
 * the page's name has scrolled under the bar, the bar shows the page's avatar, name and banner, like a room's bar.
 */
@Stable
class SocialPageState(val listState: LazyListState) {
    /** Set by the page. */
    var header by mutableStateOf<SocialPageHeader?>(null)

    /** Where the page's name ends, from the top of its first item. */
    var nameBottomPx by mutableIntStateOf(Int.MAX_VALUE)

    val collapsed by derivedStateOf {
        header != null && (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset >= nameBottomPx)
    }
}

@Composable
fun rememberSocialPageState(): SocialPageState {
    val listState = rememberLazyListState()
    return remember(listState) { SocialPageState(listState) }
}

/**
 * A profile or group page's top bar: [title] ("Profile" or "Group") at first, then, once [page]'s name has scrolled
 * under it, the page's avatar and name over its banner, like a room's bar. Tapping the bar goes back to the top.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SocialPageTopBar(
    page: SocialPageState?,
    title: String,
    navigationIcon: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    titleModifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val header = page?.header?.takeIf { page.collapsed }
    val defaultColors = TopAppBarDefaults.topAppBarColors().toScTopAppBarColors(false)
    val scope = rememberCoroutineScope()
    // The banner goes up under the status bar too, like a room's
    // Tapping anywhere on the bar (but its buttons) goes back to the top of the page
    val toTop = if (page == null) Modifier else Modifier.clickable(interactionSource = null, indication = null) {
        scope.launch { page.listState.animateScrollToItem(0) }
    }
    BannerBackdrop(url = header?.banner, modifier = modifier.then(toTop).background(defaultColors.containerColor)) {
        TopAppBar(
            modifier = Modifier.windowInsetsPadding(TopAppBarDefaults.windowInsets),
            title = {
                if (header == null) {
                    Text(
                        text = title,
                        modifier = titleModifier.semantics { heading() },
                        style = ElementTheme.typography.aliasScreenTitle,
                    )
                } else {
                    Row(
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .semantics { heading() },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Avatar(
                            avatarData = AvatarData(header.roomId.value, header.name, header.avatarUrl, AvatarSize.TimelineRoom),
                            avatarType = if (header.isProfile) AvatarType.User else AvatarType.Room(),
                        )
                        DisplayNameText(
                            name = header.name,
                            formatted = rememberRoomFormattedName(header.roomId, header.name),
                            style = ElementTheme.typography.fontBodyLgMedium,
                            color = ElementTheme.colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            },
            navigationIcon = navigationIcon,
            actions = actions,
            windowInsets = WindowInsets(0.dp),
            colors = if (header?.banner != null) {
                TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent)
            } else {
                defaultColors
            },
        )
    }
}

/**
 * Opens [roomId]'s chat (the members' messages that aren't posts, see SocialChat), with a dot while the room has
 * unread messages, like the room list's: red when they notify, grey when they don't.
 */
@Composable
fun SocialChatButton(deps: SocialDeps, roomId: RoomId, onClick: () -> Unit) {
    val unread by produceState(ChatUnread.None, roomId) {
        deps.matrixClient.getRoomInfoFlow(roomId).collect { optional ->
            val info = optional.orElse(null)
            value = when {
                info == null -> ChatUnread.None
                info.isMarkedUnread ||
                    info.userDefinedNotificationMode != RoomNotificationMode.MUTE &&
                    (info.numUnreadNotifications > 0 || info.numUnreadMentions > 0) -> ChatUnread.Notifying
                info.numUnreadMessages > 0 || info.unreadCount > 0 -> ChatUnread.Silent
                else -> ChatUnread.None
            }
        }
    }
    IconButton(onClick = onClick) {
        Box {
            Icon(CompoundIcons.Chat(), contentDescription = stringResource(R.string.social_chat))
            if (unread != ChatUnread.None) {
                UnreadIndicatorAtom(
                    count = 0,
                    dotIndicatorSize = 9.dp,
                    color = if (unread == ChatUnread.Notifying) ElementTheme.colors.iconCriticalPrimary else ElementTheme.colors.iconTertiary,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(0.dp),
                )
            }
        }
    }
}

private enum class ChatUnread { None, Silent, Notifying }
