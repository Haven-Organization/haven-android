/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import io.element.android.libraries.designsystem.components.blurhash.BlurHashAsyncImage
import io.element.android.libraries.matrix.api.media.MediaSource
import io.element.android.libraries.matrixmedia.api.MAX_VIDEO_FRAME_SOURCE_SIZE
import io.element.android.libraries.matrixmedia.api.MediaRequestData
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.element.android.compound.theme.ElementTheme
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.features.social.impl.R
import io.element.android.features.social.impl.data.FeedPost
import io.element.android.features.social.impl.msc.PostMedia
import io.element.android.libraries.designsystem.atomic.atoms.UnreadIndicatorAtom
import io.element.android.libraries.designsystem.theme.components.Checkbox
import io.element.android.libraries.designsystem.theme.components.HorizontalDivider
import io.element.android.libraries.designsystem.theme.components.Icon
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.matrix.api.core.UserId

/**
 * Haven: a profile or group page's tabs, like Haven Desktop's: its posts, its posts and replies ("Posts & Replies" there,
 * shortened to fit), and its pictures and videos.
 */
enum class RoomTab { Posts, Replies, Media }

/** A picture or video on a page's [RoomTab.Media] tab, and the post it's from. */
data class RoomMediaItem(val post: FeedPost, val media: PostMedia)

/** Which of a page's [posts] (newest first) [tab] lists, as Haven Desktop's room tabs do (see [RoomTabs]). */
object RoomTabs {
    /**
     * [RoomTab.Posts]: the top-level posts, by anyone (reposts and quote posts included), but not cross-posted replies.
     * [RoomTab.Replies]: those and the replies, in their threads or cross-posted, on a profile only its [owner]'s (no
     * one's while not known), in a group everyone's.
     * Without [showReposts], plain reposts are left out (quote posts stay). [RoomTab.Media] lists nothing here, see
     * [mediaOf].
     */
    fun postsOf(tab: RoomTab, posts: List<FeedPost>, isProfile: Boolean, owner: UserId?, showReposts: Boolean): List<FeedPost> {
        val listed = when (tab) {
            RoomTab.Posts -> posts.filter { !it.isReply }
            RoomTab.Replies -> posts.filter { !it.isReply || isRepliesAuthor(it, isProfile, owner) }
            RoomTab.Media -> return emptyList()
        }
        return if (showReposts) listed else listed.filter { !it.post.isPlainRepost }
    }

    /**
     * [RoomTab.Media]: the pictures and videos of the posts and replies (as [RoomTab.Replies] lists them), on a profile only
     * its [owner]'s own, in a group everyone's; not reposts' or quote posts', whose media is someone else's.
     */
    fun mediaOf(posts: List<FeedPost>, isProfile: Boolean, owner: UserId?): List<RoomMediaItem> =
        postsOf(RoomTab.Replies, posts, isProfile, owner, showReposts = true)
            .filter { !isProfile || it.sender == owner }
            .filter { !it.post.isRepost }
            .mapNotNull { post ->
                val media = post.post.content.media ?: return@mapNotNull null
                media.takeIf { it.kind == PostMedia.Kind.Image || it.kind == PostMedia.Kind.Video }?.let { RoomMediaItem(post, it) }
            }

    /** A reply in a thread, or a cross-posted one: on [RoomTab.Replies] only. */
    val FeedPost.isReply get() = isThreadReply || isCrossPostedReply

    private fun isRepliesAuthor(post: FeedPost, isProfile: Boolean, owner: UserId?): Boolean = !isProfile || post.sender == owner
}

/**
 * The tabs, with a caret on the selected Posts or Replies tab: tapping it again, or holding any of the two, brings up a
 * menu to show or hide reposts ([showReposts], one setting for both tabs).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RoomTabRow(
    selected: RoomTab,
    showReposts: Boolean,
    // Haven: the tabs with something unread, each shown with a dot
    unread: Set<RoomTab>,
    onSelect: (RoomTab) -> Unit,
    onShowRepostsChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth()) {
            RoomTab.entries.forEach { tab ->
                val isSelected = tab == selected
                val hasMenu = tab != RoomTab.Media
                var showMenu by remember { mutableStateOf(false) }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .combinedClickable(
                            role = Role.Tab,
                            onClick = { if (isSelected && hasMenu) showMenu = true else onSelect(tab) },
                            onLongClick = if (hasMenu) {
                                {
                                    onSelect(tab)
                                    showMenu = true
                                }
                            } else {
                                null
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp)) {
                        Text(
                            text = stringResource(
                                when (tab) {
                                    RoomTab.Posts -> R.string.social_tab_posts
                                    RoomTab.Replies -> R.string.social_tab_replies
                                    RoomTab.Media -> R.string.social_tab_media
                                }
                            ),
                            style = ElementTheme.typography.fontBodyLgMedium,
                            color = if (isSelected) ElementTheme.colors.textPrimary else ElementTheme.colors.textSecondary,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                        )
                        if (tab in unread) {
                            UnreadIndicatorAtom(count = 0, modifier = Modifier.padding(start = 6.dp), dotIndicatorSize = 8.dp)
                        }
                        if (isSelected && hasMenu) {
                            Icon(
                                imageVector = CompoundIcons.ChevronDown(),
                                contentDescription = stringResource(R.string.social_tab_options),
                                tint = ElementTheme.colors.iconSecondary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    if (isSelected) {
                        Box(
                            Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .height(2.dp)
                                .background(ElementTheme.colors.textPrimary)
                        )
                    }
                    DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.social_show_reposts)) },
                            leadingIcon = { Icon(CompoundIcons.Restart(), contentDescription = null) },
                            trailingIcon = { Checkbox(checked = showReposts, onCheckedChange = null) },
                            onClick = {
                                onShowRepostsChange(!showReposts)
                                showMenu = false
                            },
                        )
                    }
                }
            }
        }
        HorizontalDivider()
    }
}

/**
 * Haven: like Haven Desktop's, at the bottom of a Posts or Replies tab that had unread posts when it opened: a jump to
 * the first of them, or dismissing it.
 */
@Composable
fun JumpToUnreadBar(onJump: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .clip(CircleShape)
            .background(ElementTheme.colors.bgCanvasDefault)
            .border(1.dp, ElementTheme.colors.borderInteractiveSecondary, CircleShape),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clickable(onClick = onJump)
                .padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
        ) {
            Icon(CompoundIcons.ArrowDown(), contentDescription = null, tint = ElementTheme.colors.iconAccentPrimary, modifier = Modifier.size(18.dp))
            Text(
                text = stringResource(R.string.social_jump_to_unread),
                style = ElementTheme.typography.fontBodyMdMedium,
                color = ElementTheme.colors.textPrimary,
                modifier = Modifier.padding(start = 6.dp),
            )
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .clickable(onClick = onDismiss)
                .padding(start = 4.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
        ) {
            Icon(
                CompoundIcons.Close(),
                contentDescription = stringResource(R.string.social_jump_to_unread_dismiss),
                tint = ElementTheme.colors.iconSecondary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/** How many tiles a row of the [RoomTab.Media] tab has. */
const val MEDIA_COLUMNS = 3

/** A row of the [RoomTab.Media] tab: square tiles, cropped to fill, the row's empty places left blank. */
@Composable
fun MediaTileRow(row: List<RoomMediaItem>, onOpen: (RoomMediaItem) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 2.dp, vertical = 1.dp),
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(2.dp),
    ) {
        repeat(MEDIA_COLUMNS) { index ->
            val item = row.getOrNull(index)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .aspectRatio(1f)
                    .then(
                        if (item != null) {
                            Modifier
                                .background(ElementTheme.colors.bgSubtleSecondary)
                                .clickable { onOpen(item) }
                        } else {
                            Modifier
                        }
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (item != null) MediaTile(item.media)
            }
        }
    }
}

@Composable
private fun MediaTile(media: PostMedia) {
    val isVideo = media.kind == PostMedia.Kind.Video
    // Videos show their poster frame, else a frame of the video itself when it's small enough; pictures a thumbnail
    val model = if (isVideo) {
        media.thumbnailUrl?.let { MediaRequestData(MediaSource(it, media.thumbnailFileJson), MediaRequestData.Kind.Thumbnail(400L, 400L)) }
            ?: media.url?.takeIf { (media.size ?: 0L) <= MAX_VIDEO_FRAME_SOURCE_SIZE }
                ?.let { MediaRequestData(MediaSource(it, media.encryptedFileJson), MediaRequestData.Kind.VideoFrame(media.mimetype)) }
    } else {
        media.url?.let { MediaRequestData(MediaSource(it, media.encryptedFileJson), MediaRequestData.Kind.Thumbnail(400L, 400L)) }
    }
    BlurHashAsyncImage(
        model = model,
        blurHash = media.blurhash,
        contentScale = ContentScale.Crop,
        contentDescription = media.filename,
        modifier = Modifier.fillMaxSize(),
    )
    if (isVideo) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.6f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(CompoundIcons.PlaySolid(), contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
        }
    }
}
