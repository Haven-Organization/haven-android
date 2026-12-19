/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.api

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import coil3.compose.AsyncImage
import io.element.android.compound.theme.ElementTheme
import io.element.android.libraries.designsystem.utils.rememberImageRetry
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.matrix.api.media.MediaSource
import io.element.android.libraries.matrixmedia.api.MediaRequestData
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.seconds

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

    /** Whether [roomBanner] has read [roomId]'s banner (or that it has none); false until a lookup gets an answer. */
    fun knowsRoomBanner(roomId: RoomId): Boolean

    /** [roomId]'s banner, from the server; null when it has none (or it can't be read). */
    suspend fun roomBanner(roomId: RoomId): String?

    /** What [userBanner] last found for [userId], without looking it up. */
    fun cachedUserBanner(userId: UserId): String?

    /** Whether [userBanner] has read [userId]'s banner (or that they have none); false until a lookup gets an answer. */
    fun knowsUserBanner(userId: UserId): Boolean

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
        if (roomId == null || banners == null) return@produceState
        // Haven: looked up again when it couldn't be read (as while the app is starting up), until it gets an answer
        retryLookup({ banners.knowsRoomBanner(roomId) }) { value = banners.roomBanner(roomId) }
    }
    return banner
}

/** [userId]'s banner (an mxc URL), looked up when [userId] changes; null while there's none. */
@Composable
fun rememberUserBanner(userId: UserId?): String? {
    val banners = LocalSocialBanners.current
    val banner by produceState(userId?.let { banners?.cachedUserBanner(it) }, banners, userId) {
        if (userId == null || banners == null) return@produceState
        retryLookup({ banners.knowsUserBanner(userId) }) { value = banners.userBanner(userId) }
    }
    return banner
}

/** The banner at [url] (an mxc URL), cropped to fill [modifier]'s size. */
@Composable
fun BannerImage(url: String, modifier: Modifier = Modifier) {
    val model = MediaRequestData(MediaSource(url), MediaRequestData.Kind.Content)
    // Tried again when it fails, like avatars
    val retry = rememberImageRetry(model)
    key(retry.attempt) {
        AsyncImage(
            model = model,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier,
            onError = { retry.failed() },
        )
    }
}

/** Runs [lookup], then again a few times further apart each time, until [known]. */
private suspend fun retryLookup(known: () -> Boolean, lookup: suspend () -> Unit) {
    lookup()
    var wait = 3.seconds
    repeat(LOOKUP_RETRIES) {
        if (known()) return
        delay(wait)
        wait *= 2
        lookup()
    }
}

private const val LOOKUP_RETRIES = 5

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
 * when they have none. Follow it with [overlappingBanner] on their avatar, to draw it partly over the banner. Its top
 * [scrimHeight] fades into the background colour, for what's drawn over it there (the status bar, say) to stay readable.
 */
@Composable
fun UserBannerHeader(
    url: String?,
    modifier: Modifier = Modifier,
    height: Dp = 120.dp,
    scrimHeight: Dp = 0.dp,
    onClick: ((String) -> Unit)? = null,
) {
    url ?: return
    val scrim = ElementTheme.colors.bgCanvasDefault.copy(alpha = BANNER_SCRIM_ALPHA)
    BannerImage(
        url = url,
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .background(ElementTheme.colors.bgSubtleSecondary)
            .drawWithContent {
                drawContent()
                if (scrimHeight > 0.dp) {
                    val bottom = scrimHeight.toPx()
                    drawRect(Brush.verticalGradient(listOf(scrim, Color.Transparent), endY = bottom), size = Size(size.width, bottom))
                }
            }
            .then(if (onClick != null) Modifier.clickable { onClick(url) } else Modifier),
    )
}

/** How far a page's banner (see [PageBanner]) goes below the top bar. */
private val PAGE_BANNER_HEIGHT = 120.dp

/**
 * The banner at [url] at the top of a page, going up to the top of the screen, behind the status bar and the top bar:
 * [topBarHeight] is theirs together (the Scaffold's top padding, which the page leaves out). See [pageBannerBarColors].
 */
@Composable
fun PageBanner(url: String, topBarHeight: Dp, onClick: (String) -> Unit) {
    UserBannerHeader(url = url, height = topBarHeight + PAGE_BANNER_HEIGHT, scrimHeight = topBarHeight, onClick = onClick)
}

/** The top bar's colours over a [PageBanner]: see-through, until the banner is scrolled away. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun pageBannerBarColors(scrollState: ScrollState): TopAppBarColors {
    val distance = with(LocalDensity.current) { PAGE_BANNER_HEIGHT.toPx() }
    val alpha by remember(scrollState, distance) { derivedStateOf { (scrollState.value / distance).coerceIn(0f, 1f) } }
    return TopAppBarDefaults.topAppBarColors(containerColor = ElementTheme.colors.bgCanvasDefault.copy(alpha = alpha))
}

/** Draws this [overlap] up into whatever is above it (a banner), taking up that much less room. Nothing when not [enabled]. */
fun Modifier.overlappingBanner(enabled: Boolean, overlap: Dp = 40.dp): Modifier = if (!enabled) this else layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    val px = overlap.roundToPx()
    layout(placeable.width, (placeable.height - px).coerceAtLeast(0)) {
        placeable.place(0, -px)
    }
}
