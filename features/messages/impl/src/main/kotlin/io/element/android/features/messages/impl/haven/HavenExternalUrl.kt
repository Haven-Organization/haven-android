/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.messages.impl.haven

import io.element.android.features.messages.impl.timeline.model.TimelineItem
import io.element.android.libraries.core.extensions.runCatchingExceptions
import io.element.android.libraries.matrix.api.timeline.item.TimelineItemDebugInfo
import org.json.JSONObject

/**
 * Haven: the event's `external_url`, which bridges set to the original on its own site (a Bluesky post, say); null when it
 * has none. The SDK doesn't give it, so it's read from the event's source.
 */
internal val TimelineItem.Event.externalUrl: String?
    // The source can't be read any more when the timeline it's from was closed
    get() = runCatchingExceptions { debugInfo.externalUrl() }.getOrNull()

internal fun TimelineItemDebugInfo.externalUrl(): String? {
    val edited = contentOf(latestEditedJson)?.optJSONObject("m.new_content")
    return webUrl(edited) ?: webUrl(contentOf(originalJson))
}

private fun contentOf(json: String?): JSONObject? =
    json?.let { runCatchingExceptions { JSONObject(it) }.getOrNull() }?.optJSONObject("content")

/** Only a web address, as the spec says to check: anyone can put anything there. */
private fun webUrl(content: JSONObject?): String? = (content?.opt("external_url") as? String)?.trim()?.takeIf {
    it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true)
}
