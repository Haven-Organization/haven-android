/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.emoji.impl.recentemojis

import io.element.android.libraries.matrix.api.MatrixClient
import org.json.JSONArray
import org.json.JSONObject

/**
 * Haven: the recent emoji with how many times each was used, most first (most recent first on a tie), as Haven Desktop reads
 * them for Frequently Used: `m.recent_emoji` (`[{"emoji", "total"}]`), with the older `io.element.recent_emoji`
 * (`[[emoji, total]]`) merged in, the larger total winning.
 */
internal suspend fun MatrixClient.recentEmojiTotals(): List<Pair<String, Int>> {
    val totals = LinkedHashMap<String, Int>()
    fun add(emoji: String, total: Int) {
        if (emoji.isNotEmpty() && total > (totals[emoji] ?: -1)) totals[emoji] = total
    }
    recentEmojiList(RECENT_EMOJI)?.let { list ->
        for (i in 0 until list.length()) list.optJSONObject(i)?.let { add(it.optString("emoji"), it.optInt("total", 1)) }
    }
    recentEmojiList(LEGACY_RECENT_EMOJI)?.let { list ->
        for (i in 0 until list.length()) list.optJSONArray(i)?.let { add(it.optString(0), it.optInt(1, 1)) }
    }
    return totals.entries.map { it.key to it.value }.sortedByDescending { it.second }
}

private suspend fun MatrixClient.recentEmojiList(type: String): JSONArray? {
    val json = getAccountData(type).getOrNull()?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
    // The content, or a whole event
    return json.optJSONArray("recent_emoji") ?: json.optJSONObject("content")?.optJSONArray("recent_emoji")
}

private const val RECENT_EMOJI = "m.recent_emoji"
private const val LEGACY_RECENT_EMOJI = "io.element.recent_emoji"
