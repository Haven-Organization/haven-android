/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import io.element.android.features.social.impl.R
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import io.element.android.compound.theme.ElementTheme
import io.element.android.features.social.impl.SocialDeps
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.htmlrenderer.api.ui.HtmlMessageContent
import io.element.android.libraries.matrix.api.timeline.item.event.FormattedBody
import io.element.android.libraries.matrix.api.timeline.item.event.MessageFormat
import io.element.android.libraries.matrix.ui.messages.toHtmlDocument
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.json.JSONObject

/*
 * Haven: bridged profiles and groups carry the remote account's bio as their topic, and on the fediverse that's HTML
 * (Mastodon's `summary`), so the topic is shown formatted rather than as raw tags.
 */

private val HTML_TAG = Regex("</?[a-zA-Z][a-zA-Z0-9]*(\\s[^>]*)?/?>")

internal fun looksLikeHtml(text: String): Boolean = HTML_TAG.containsMatchIn(text)

/**
 * Mastodon shortens links in HTML it sends with spans its own CSS hides (`invisible`) or ends with "…" (`ellipsis`).
 */
private fun Document.applyMastodonLinkClasses(): Document = apply {
    select("span.invisible").remove()
    select("span.ellipsis").append("…")
}

/**
 * The topic's HTML from its `m.topic` (Matrix 1.15), which bridges use for bios with custom emoji, while [topic] (the
 * plain `topic`) is still the current one. Null when there's none, or until it's fetched.
 */
@Composable
internal fun rememberHtmlTopic(roomId: String, topic: String, deps: SocialDeps): String? {
    val html by produceState<String?>(null, roomId, topic) {
        value = deps.httpApi.getStateEventContent(roomId, "m.room.topic", "").getOrNull()
            ?.takeIf { it.optString("topic") == topic }
            ?.let(::htmlTopic)
    }
    return html
}

/** The `text/html` body of an `m.room.topic` content's `m.topic`, if it has one. */
internal fun htmlTopic(content: JSONObject): String? {
    val texts = content.optJSONObject("m.topic")?.optJSONArray("m.text") ?: return null
    return (0 until texts.length())
        .mapNotNull { texts.optJSONObject(it) }
        .firstOrNull { it.optString("mimetype") == "text/html" }
        ?.optString("body")
        ?.takeIf { it.isNotBlank() }
}

/** The topic as one line of plain text, for lists. */
internal fun topicPlainText(topic: String): String {
    if (!looksLikeHtml(topic)) return topic
    return runCatching { Jsoup.parse(topic).applyMastodonLinkClasses().text() }.getOrDefault(topic)
}

/** The topic in a profile or group header, formatted when it's HTML. */
@Composable
internal fun SocialTopicText(topic: String, deps: SocialDeps, modifier: Modifier = Modifier) {
    val documentNode = remember(topic) {
        if (!looksLikeHtml(topic)) return@remember null
        runCatching {
            FormattedBody(format = MessageFormat.HTML, body = topic).toHtmlDocument(deps.permalinkParser)
                ?.applyMastodonLinkClasses()
                ?.let(deps.htmlMessageParser::parse)
        }.getOrNull()
    }
    if (documentNode != null) {
        val uriHandler = LocalUriHandler.current
        HtmlMessageContent(
            node = documentNode,
            currentUserId = deps.matrixClient.sessionId,
            onLinkClick = { url, _ -> runCatching { uriHandler.openUri(url) } },
            onMentionClick = { mention -> openMention(mention, uriHandler) },
            modifier = modifier.padding(top = 8.dp),
        )
    } else {
        Text(
            text = topic,
            style = ElementTheme.typography.fontBodyMdRegular,
            color = ElementTheme.colors.textPrimary,
            modifier = modifier.padding(top = 8.dp),
        )
    }
}

/**
 * A profile's or group's bio, collapsed to its first [COLLAPSED_LINES] lines (fading out) so the posts below show
 * without scrolling. Tapping it, or "Show more", expands it; tapping again collapses it. A short bio shows in full,
 * with nothing to tap.
 */
@Composable
internal fun CollapsibleSocialTopicText(topic: String, deps: SocialDeps, modifier: Modifier = Modifier) {
    var expanded by rememberSaveable(topic) { mutableStateOf(false) }
    var overflows by remember(topic) { mutableStateOf(false) }
    val style = ElementTheme.typography.fontBodyMdRegular
    Column(modifier.clickable(enabled = overflows) { expanded = !expanded }) {
        SocialTopicText(
            topic = topic,
            deps = deps,
            modifier = if (expanded) {
                Modifier
            } else {
                Modifier
                    .clipToBounds()
                    .layout { measurable, constraints ->
                        // The bio's full height, cut to the collapsed height when it's taller.
                        val placeable = measurable.measure(constraints.copy(maxHeight = Int.MAX_VALUE))
                        // The 8dp gap above the text, then the lines.
                        val maxHeight = 8.dp.roundToPx() + (style.lineHeight.toPx() * COLLAPSED_LINES).toInt()
                        overflows = placeable.height > maxHeight
                        val height = minOf(placeable.height, maxHeight)
                        layout(placeable.width, height) { placeable.place(0, 0) }
                    }
                    .then(if (overflows) Modifier.fadeOutBottom() else Modifier)
            },
        )
        if (overflows) {
            Text(
                text = stringResource(if (expanded) R.string.social_bio_show_less else R.string.social_bio_show_more),
                style = ElementTheme.typography.fontBodyMdMedium,
                color = ElementTheme.colors.textActionAccent,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

/** Fades the bottom line out, so a cut-off bio reads as continuing. */
private fun Modifier.fadeOutBottom(): Modifier = graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val fade = size.height / COLLAPSED_LINES
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color.Black, Color.Transparent),
                startY = size.height - fade,
                endY = size.height,
            ),
            topLeft = Offset(0f, size.height - fade),
            blendMode = BlendMode.DstIn,
        )
    }

private const val COLLAPSED_LINES = 3
