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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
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

    /** The bar's height, status bar included: the page's banner reaches up under it. Set by the bar. */
    var barHeightPx by mutableIntStateOf(0)

    val collapsed by derivedStateOf {
        header != null && (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset + barHeightPx >= nameBottomPx)
    }

    /** The page's own header is under the bar: the bar is see-through, over the page's banner, without a title. */
    val overHeader by derivedStateOf { header != null && !collapsed }
}

@Composable
fun rememberSocialPageState(key: String = "page"): SocialPageState {
    // Haven: kept while other screens are open over it (see SocialKept)
    val listState = rememberKeptListState(key)
    return remember(listState) { SocialPageState(listState) }
}

/**
 * A profile or group page's top bar: see-through over the top of [page] (its banner reaches up under it and the status
 * bar), with only its buttons, then, once the page's name has scrolled under it, the page's avatar and name over its
 * banner, like a room's bar. Tapping the bar goes back to the top. [title] is for a bar without a page (another section).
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
    val overHeader = page?.overHeader == true
    val barModifier = modifier
        .then(if (page != null) Modifier.onSizeChanged { page.barHeightPx = it.height } else Modifier)
        .then(toTop)
        .then(
            if (overHeader) {
                // Over the banner: only a shade at the top, so the status bar and the buttons stay readable
                Modifier.background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.45f), Color.Transparent)))
            } else {
                Modifier.background(defaultColors.containerColor)
            }
        )
    BannerBackdrop(url = header?.banner, modifier = barModifier) {
        TopAppBar(
            modifier = Modifier.windowInsetsPadding(TopAppBarDefaults.windowInsets),
            title = {
                if (page != null && header == null) {
                    // A page's bar has no title: the page shows its own name
                } else if (header == null) {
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
            navigationIcon = { Box(Modifier.bannerBacking(overHeader)) { navigationIcon() } },
            actions = {
                Row(Modifier.bannerBacking(overHeader), verticalAlignment = Alignment.CenterVertically) { actions() }
            },
            windowInsets = WindowInsets(0.dp),
            colors = if (header?.banner != null || overHeader) {
                TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent)
            } else {
                defaultColors
            },
        )
    }
}

/**
 * Over a page's banner, a backing for the bar's buttons, so they stay readable on any banner, like Haven Desktop's
 * Back button: the page's background, partly see-through, with a thin ring; a circle for one button, a pill for several.
 */
@Composable
private fun Modifier.bannerBacking(enabled: Boolean): Modifier {
    if (!enabled) return this
    val fill = ElementTheme.colors.bgCanvasDefault.copy(alpha = 0.6f)
    val ring = ElementTheme.colors.iconTertiary
    return drawBehind {
        // Nothing to back when the slot is empty
        if (size.width <= 0f || size.height <= 0f) return@drawBehind
        val inset = 4.dp.toPx()
        val ringWidth = 1.dp.toPx()
        val topLeft = Offset(inset, inset)
        val backing = Size(size.width - 2 * inset, size.height - 2 * inset)
        if (backing.width <= 0f || backing.height <= 0f) return@drawBehind
        val corner = CornerRadius(backing.height / 2)
        drawRoundRect(fill, topLeft, backing, corner)
        drawRoundRect(
            ring,
            topLeft + Offset(ringWidth / 2, ringWidth / 2),
            Size(backing.width - ringWidth, backing.height - ringWidth),
            CornerRadius((backing.height - ringWidth) / 2),
            style = Stroke(ringWidth),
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
            Icon(CompoundIcons.ChatSolid(), contentDescription = stringResource(R.string.social_chat))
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
