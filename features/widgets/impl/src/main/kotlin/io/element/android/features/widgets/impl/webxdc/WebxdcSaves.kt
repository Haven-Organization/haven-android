/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.webxdc

import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.media.MediaSource
import org.json.JSONObject
import timber.log.Timber

/*
 * Saves, like Haven Desktop's: a game saves the way any web page does, in localStorage. In the sandbox that's filled
 * from the player's save when the game starts and sent back a moment after it changes (see webxdc_page_guard.js). The
 * save is kept in the player's account data, so it follows them to other devices and to Haven Desktop; one too big for
 * that goes up as a file.
 */

/** Account data type of a game's save, followed by its save key. */
const val WEBXDC_SAVE_TYPE_PREFIX = "software.haven.webxdc.save."

/** What a browser gives a page's localStorage. */
private const val MAX_SAVE_SIZE = 5 * 1024 * 1024

/** Saves up to this size go in the account data itself. */
private const val INLINE_SAVE_SIZE = 32 * 1024

/** A game's save: its localStorage, and when it was kept (ms). */
class WebxdcSave(val data: JSONObject, val updated: Long)

/** Only string keys and values, as localStorage holds. Null if it's not a save, or too big. */
internal fun cleanWebxdcSave(data: JSONObject?): JSONObject? {
    data ?: return null
    val out = JSONObject()
    for (key in data.keys()) {
        val value = data.opt(key)
        if (value is String) out.put(key, value)
    }
    return out.takeIf { it.toString().toByteArray().size <= MAX_SAVE_SIZE }
}

class WebxdcSaves(private val matrixClient: MatrixClient) {
    /** The player's save for a game, or null when there's none (or it can't be read). */
    suspend fun load(saveKey: String): WebxdcSave? {
        val raw = matrixClient.getAccountData(WEBXDC_SAVE_TYPE_PREFIX + saveKey).getOrNull() ?: return null
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        // The content, or a whole event holding it
        val content = json.optJSONObject("content")?.takeIf { !json.has("updated") } ?: json
        val updated = content.optLong("updated", 0)
        val url = content.optString("url").takeIf { it.startsWith("mxc://") }
        val data = if (url != null) {
            val bytes = matrixClient.matrixMediaLoader.loadMediaContent(MediaSource(url)).getOrNull() ?: return null
            cleanWebxdcSave(runCatching { JSONObject(bytes.decodeToString()) }.getOrNull())
        } else {
            cleanWebxdcSave(content.optJSONObject("data"))
        }
        return data?.let { WebxdcSave(it, updated) }
    }

    /** Keeps the player's save for a game. False when it's too big, not a save, or couldn't be kept. */
    suspend fun store(saveKey: String, data: JSONObject?): Boolean {
        val save = cleanWebxdcSave(data) ?: return false
        val json = save.toString()
        val content = JSONObject().put("updated", System.currentTimeMillis())
        if (json.toByteArray().size <= INLINE_SAVE_SIZE) {
            content.put("data", save)
        } else {
            val url = matrixClient.uploadMedia("application/json", json.toByteArray()).getOrElse {
                Timber.w(it, "webxdc: couldn't upload a save")
                return false
            }
            content.put("url", url)
        }
        return matrixClient.setAccountData(WEBXDC_SAVE_TYPE_PREFIX + saveKey, content.toString())
            .onFailure { Timber.w(it, "webxdc: couldn't keep a save") }
            .isSuccess
    }
}
