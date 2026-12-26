/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.element.android.compound.theme.ElementTheme
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.features.social.impl.R
import io.element.android.features.social.impl.data.FeedPost
import io.element.android.features.social.impl.SocialDeps
import io.element.android.features.social.impl.msc.PostMedia
import io.element.android.libraries.designsystem.components.avatar.Avatar
import io.element.android.libraries.designsystem.components.avatar.AvatarData
import io.element.android.libraries.designsystem.components.avatar.AvatarSize
import io.element.android.libraries.designsystem.components.avatar.AvatarType
import io.element.android.libraries.designsystem.theme.components.Icon
import io.element.android.libraries.designsystem.theme.components.IconButton
import io.element.android.libraries.designsystem.theme.components.Text

/**
 * Haven: over the media viewer opened from a page's Media tab, the shown picture or video's post: its author and text
 * (both open the post), its buttons (reply, repost, quote, like, react) and its "..." menu, at the bottom. Shown and
 * hidden with the viewer's own controls ([visible]). Drawn in the viewer's dark theme (see SocialMediaViewerNode).
 */
@Composable
fun MediaPostOverlay(
    post: FeedPost?,
    media: PostMedia?,
    visible: Boolean,
    deps: SocialDeps,
    callbacks: PostCallbacks,
    onOpenPost: (FeedPost) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = visible && post != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            post ?: return@AnimatedVisibility
            run {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f))))
                        .navigationBarsPadding()
                        // Above a video's own controls
                        .padding(bottom = if (media?.kind == PostMedia.Kind.Video) VIDEO_CONTROLS_HEIGHT else 0.dp)
                        .padding(start = 16.dp, end = 4.dp, top = 24.dp, bottom = 4.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .weight(1f)
                                .clickable { onOpenPost(post) },
                        ) {
                            Avatar(
                                avatarData = AvatarData(post.authorAvatarId, post.shownName, post.shownAvatarUrl, AvatarSize.TimelineSender),
                                avatarType = AvatarType.User,
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = nameOf(post),
                                    style = ElementTheme.typography.fontBodyMdMedium,
                                    color = ElementTheme.colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = formatRelativeTime(post.timestamp),
                                    style = ElementTheme.typography.fontBodySmRegular,
                                    color = ElementTheme.colors.textSecondary,
                                    maxLines = 1,
                                )
                            }
                        }
                        IconButton(onClick = { onOpenPost(post) }) {
                            Icon(CompoundIcons.Chat(), contentDescription = stringResource(R.string.social_media_open_post))
                        }
                        IconButton(onClick = { if (!callbacks.onShowActions(post)) onOpenPost(post) }) {
                            Icon(CompoundIcons.OverflowHorizontal(), contentDescription = stringResource(R.string.social_more), modifier = Modifier.size(20.dp))
                        }
                    }
                    val text = post.post.content.body.takeIf { it.isNotBlank() && it != media?.filename }
                    if (text != null) {
                        Text(
                            text = text,
                            style = ElementTheme.typography.fontBodyMdRegular,
                            color = ElementTheme.colors.textPrimary,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .padding(top = 8.dp, end = 12.dp)
                                .clickable { onOpenPost(post) },
                        )
                    }
                    ActionBar(post = post, deps = deps, callbacks = callbacks)
                }
            }
        }
    }
}

private val VIDEO_CONTROLS_HEIGHT = 88.dp
