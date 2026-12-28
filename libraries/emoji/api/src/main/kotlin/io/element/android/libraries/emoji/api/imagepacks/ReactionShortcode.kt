/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.emoji.api.imagepacks

import org.json.JSONObject

/**
 * Haven: a custom emoji reaction's shortcode (keyed by its image's mxc URL, MSC4027), sent like Element does: in
 * `shortcode` and Beeper's `com.beeper.reaction.shortcode`, with colons. Bridges need it (the Nostr one drops an image
 * reaction without it) and other clients show it as the image's alt text.
 */
object ReactionShortcode {
    const val KEY = "shortcode"
    const val BEEPER_KEY = "com.beeper.reaction.shortcode"

    /** [shortcode] as `:name:`, whether it came with colons or not; null when there's no name. */
    fun withColons(shortcode: String?): String? = shortcode?.trim()?.trim(':')?.takeIf { it.isNotEmpty() }?.let { ":$it:" }

    /** The shortcode a reaction event's [content] carries, if any. */
    fun fromContent(content: JSONObject?): String? =
        content?.let { it.optString(KEY).ifEmpty { it.optString(BEEPER_KEY) } }?.takeIf { it.isNotEmpty() }

    /** Adds [shortcode] (when there's one) to a reaction's [content]. */
    fun addTo(content: JSONObject, shortcode: String?): JSONObject {
        val value = withColons(shortcode) ?: return content
        return content.put(KEY, value).put(BEEPER_KEY, value)
    }
}
