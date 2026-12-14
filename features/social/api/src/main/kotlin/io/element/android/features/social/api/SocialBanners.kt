/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.api

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import io.element.android.compound.theme.ElementTheme
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.matrix.api.media.MediaSource
import io.element.android.libraries.matrixmedia.api.MediaRequestData

/**
 * Haven: rooms' and users' banners, like Haven Desktop's useRoomBanner and useUserBanner:
 * - a room's: its MSC4221 banner state event (`page.codeberg.everypizza.room.banner`);
 * - a user's: their MSC4427 profile banner (`chat.commet.profile_banner`), else their Social profile room's banner.
 *
 * Both are mxc URLs. Looked up when asked for, and kept for the session, so they show at once the next time.
 */
interface SocialBanners {
    /** What [roomBanner] last found for [roomId], without looking it up; null when it hasn't been looked up. */
    fun cachedRoomBanner(roomId: RoomId): String?

    /** [roomId]'s banner, from the server; null when it has none (or it can't be read). */
    suspend fun roomBanner(roomId: RoomId): String?

    /** What [userBanner] last found for [userId], without looking it up. */
    fun cachedUserBanner(userId: UserId): String?

    /** [userId]'s banner; null when they have none. */
    suspend fun userBanner(userId: UserId): String?
}

/** The session's [SocialBanners]; null outside a session (and in previews), where there are no banners. */
val LocalSocialBanners = staticCompositionLocalOf<SocialBanners?> { null }

/** [roomId]'s banner (an mxc URL), looked up when [roomId] changes; null while there's none. */
@Composable
fun rememberRoomBanner(roomId: RoomId?): String? {
    val banners = LocalSocialBanners.current
    val banner by produceState(roomId?.let { banners?.cachedRoomBanner(it) }, banners, roomId) {
        value = roomId?.let { banners?.roomBanner(it) }
    }
    return banner
}

/** [userId]'s banner (an mxc URL), looked up when [userId] changes; null while there's none. */
@Composable
fun rememberUserBanner(userId: UserId?): String? {
    val banners = LocalSocialBanners.current
    val banner by produceState(userId?.let { banners?.cachedUserBanner(it) }, banners, userId) {
        value = userId?.let { banners?.userBanner(it) }
    }
    return banner
}

/** The banner at [url] (an mxc URL), cropped to fill [modifier]'s size. */
@Composable
fun BannerImage(url: String, modifier: Modifier = Modifier) {
    AsyncImage(
        model = MediaRequestData(MediaSource(url), MediaRequestData.Kind.Content),
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier,
    )
}

/**
 * A bar's background: the banner at [url] under a scrim of the background colour, so the bar's text stays readable
 * (like Haven Desktop's room header banner), then [content] on top. Just [content] when [url] is null.
 */
@Composable
fun BannerBackdrop(url: String?, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    Box(modifier) {
        if (url != null) {
            BannerImage(url, Modifier.matchParentSize())
            Box(Modifier.matchParentSize().background(ElementTheme.colors.bgCanvasDefault.copy(alpha = BANNER_SCRIM_ALPHA)))
        }
        content()
    }
}

private const val BANNER_SCRIM_ALPHA = 0.6f

/**
 * A user's banner across the top of their card or page, at [height]; tapping it calls [onClick] with its URL. Nothing
 * when they have none. Follow it with [overlappingBanner] on their avatar, to draw it partly over the banner.
 */
@Composable
fun UserBannerHeader(url: String?, modifier: Modifier = Modifier, height: Dp = 120.dp, onClick: ((String) -> Unit)? = null) {
    url ?: return
    BannerImage(
        url = url,
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .background(ElementTheme.colors.bgSubtleSecondary)
            .then(if (onClick != null) Modifier.clickable { onClick(url) } else Modifier),
    )
}

/** Draws this [overlap] up into whatever is above it (a banner), taking up that much less room. Nothing when not [enabled]. */
fun Modifier.overlappingBanner(enabled: Boolean, overlap: Dp = 40.dp): Modifier = if (!enabled) this else layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    val px = overlap.roundToPx()
    layout(placeable.width, (placeable.height - px).coerceAtLeast(0)) {
        placeable.place(0, -px)
    }
}
