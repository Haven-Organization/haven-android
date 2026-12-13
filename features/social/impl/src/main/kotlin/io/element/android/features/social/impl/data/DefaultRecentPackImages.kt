/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.data

import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.SingleIn
import io.element.android.features.social.api.HavenAccountDataStore
import io.element.android.features.social.impl.msc.HavenAccountData
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.SessionCoroutineScope
import io.element.android.libraries.emoji.api.imagepacks.ImageUsage
import io.element.android.libraries.emoji.api.imagepacks.RecentPackImage
import io.element.android.libraries.emoji.api.imagepacks.RecentPackImages
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber

/**
 * Haven Desktop's `Haven.recentPackImages`: in Element Web's `im.vector.web.settings` account data,
 * `{"emoticon": [{"mxc", "total"}], "sticker": [...]}`, each most recently used first, at most [STORAGE_LIMIT] of each.
 * Always the shared copy, even when this device uses its own settings, like the recent emoji.
 */
@SingleIn(SessionScope::class)
@ContributesBinding(SessionScope::class)
class DefaultRecentPackImages(
    private val accountData: HavenAccountDataStore,
    @SessionCoroutineScope private val sessionScope: CoroutineScope,
) : RecentPackImages {
    override suspend fun get(usage: ImageUsage): List<RecentPackImage> {
        val settings = accountData.readShared(HavenAccountData.ELEMENT_WEB_SETTINGS).getOrNull()
        // Sorted by total, keeping the stored order (most recent first) for equal totals
        return entries(settings, usage).sortedByDescending { it.total }
    }

    override fun add(usage: ImageUsage, mxc: String) {
        sessionScope.launch { record(usage, mxc) }
    }

    internal suspend fun record(usage: ImageUsage, mxc: String) {
        accountData.changeShared(HavenAccountData.ELEMENT_WEB_SETTINGS) { settings ->
            val content = settings ?: JSONObject()
            val all = content.optJSONObject(SETTING) ?: JSONObject()
            val recents = entries(content, usage)
            val previous = recents.firstOrNull { it.mxc == mxc }
            val updated = listOf(RecentPackImage(mxc, (previous?.total ?: 0) + 1)) + recents.filter { it.mxc != mxc }
            val list = JSONArray()
            updated.take(STORAGE_LIMIT).forEach { list.put(JSONObject().put("mxc", it.mxc).put("total", it.total)) }
            // The other kind stays as it is
            if (!all.has(EMOTICON)) all.put(EMOTICON, JSONArray())
            if (!all.has(STICKER)) all.put(STICKER, JSONArray())
            content.put(SETTING, all.put(usage.key, list))
        }.onFailure { Timber.w(it, "Couldn't record a picked custom emoji or sticker") }
    }

    private fun entries(settings: JSONObject?, usage: ImageUsage): List<RecentPackImage> {
        val list = settings?.optJSONObject(SETTING)?.optJSONArray(usage.key) ?: return emptyList()
        return (0 until list.length()).mapNotNull { i ->
            val entry = list.optJSONObject(i) ?: return@mapNotNull null
            val mxc = entry.optString("mxc").takeIf { it.startsWith("mxc://") } ?: return@mapNotNull null
            RecentPackImage(mxc, entry.optInt("total", 1))
        }
    }

    private val ImageUsage.key get() = if (this == ImageUsage.Sticker) STICKER else EMOTICON

    private companion object {
        const val SETTING = "Haven.recentPackImages"
        const val EMOTICON = "emoticon"
        const val STICKER = "sticker"

        /** As on Haven Desktop: more than are shown, so a favorite that hasn't been used for a while stays. */
        const val STORAGE_LIMIT = 100
    }
}
