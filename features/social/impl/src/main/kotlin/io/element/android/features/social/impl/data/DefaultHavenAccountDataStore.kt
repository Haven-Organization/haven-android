/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.data

import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.SingleIn
import io.element.android.features.social.api.HavenAccountDataStore
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.matrix.api.MatrixClient
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap

@SingleIn(SessionScope::class)
@ContributesBinding(SessionScope::class)
class DefaultHavenAccountDataStore(
    private val matrixClient: MatrixClient,
    private val httpApi: SocialHttpApi,
) : HavenAccountDataStore {
    private class Written(val storedBefore: String?, val content: JSONObject)

    private val mutexes = ConcurrentHashMap<String, Mutex>()

    /** The last write of each type from here: what it is until the session's store has caught up. */
    private val written = ConcurrentHashMap<String, Written>()

    override suspend fun read(type: String): Result<JSONObject?> {
        val stored = matrixClient.getAccountData(type).getOrNull()
        written[type]?.let { write ->
            if (stored == write.storedBefore) return Result.success(JSONObject(write.content.toString()))
            written.remove(type, write)
        }
        stored?.let { runCatching { JSONObject(it) }.getOrNull() }?.let { return Result.success(unwrap(it)) }
        // After clearing the cache the store doesn't have it, and what it holds mustn't look empty meanwhile
        return httpApi.getAccountData(type).onFailure { Timber.w(it, "Couldn't read the %s account data", type) }
    }

    override suspend fun change(type: String, change: (JSONObject?) -> JSONObject?): Result<JSONObject?> =
        mutexes.getOrPut(type) { Mutex() }.withLock {
            val before = httpApi.getAccountData(type).getOrElse { return@withLock Result.failure(it) }
            runCatching { change(before?.let { JSONObject(it.toString()) }) }.mapCatching { after ->
                if (after == null) return@mapCatching before
                val storedBefore = matrixClient.getAccountData(type).getOrNull()
                matrixClient.setAccountData(type, after.toString()).getOrThrow()
                written[type] = Written(storedBefore, after)
                after
            }
        }

    /** The content, when the store gave a whole event. */
    private fun unwrap(json: JSONObject): JSONObject =
        json.optJSONObject("content")?.takeIf { json.opt("type") is String } ?: json
}
