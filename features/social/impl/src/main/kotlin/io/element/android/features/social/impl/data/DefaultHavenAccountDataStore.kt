/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.data

import android.content.Context
import androidx.core.content.edit
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.SingleIn
import io.element.android.features.social.api.HavenAccountDataStore
import io.element.android.features.social.impl.msc.HavenAccountData
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.matrix.api.MatrixClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    @ApplicationContext context: Context,
) : HavenAccountDataStore {
    private class Written(val storedBefore: String?, val content: JSONObject)

    private val mutexes = ConcurrentHashMap<String, Mutex>()
    private fun mutexOf(type: String) = mutexes.getOrPut(type) { Mutex() }

    /** This device's own settings, when it uses them: whether it does, and its copy of each. */
    private val devicePrefs = context.getSharedPreferences(
        "haven_device_settings_" + matrixClient.sessionId.value.hashCode().toUInt().toString(16),
        Context.MODE_PRIVATE,
    )
    private val deviceOnlyMutex = Mutex()
    private val _deviceOnly = MutableStateFlow(devicePrefs.getBoolean(KEY_DEVICE_ONLY, false))
    override val deviceOnly: StateFlow<Boolean> = _deviceOnly.asStateFlow()

    private fun isDeviceOnly(type: String) = _deviceOnly.value && type in HavenAccountData.DEVICE_ONLY_TYPES

    private fun deviceCopy(type: String): JSONObject? =
        devicePrefs.getString(KEY_COPY_PREFIX + type, null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    /** The last write of each type from here: what it is until the session's store has caught up. */
    private val written = ConcurrentHashMap<String, Written>()

    override suspend fun read(type: String): Result<JSONObject?> {
        if (isDeviceOnly(type)) return Result.success(deviceCopy(type))
        return readShared(type)
    }

    override suspend fun readShared(type: String): Result<JSONObject?> {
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
        mutexOf(type).withLock {
            if (isDeviceOnly(type)) {
                val before = deviceCopy(type)
                return@withLock runCatching { change(before?.let { JSONObject(it.toString()) }) }.map { after ->
                    if (after == null) return@map before
                    devicePrefs.edit { putString(KEY_COPY_PREFIX + type, after.toString()) }
                    after
                }
            }
            changeSharedLocked(type, change)
        }

    override suspend fun changeShared(type: String, change: (JSONObject?) -> JSONObject?): Result<JSONObject?> =
        mutexOf(type).withLock { changeSharedLocked(type, change) }

    private suspend fun changeSharedLocked(type: String, change: (JSONObject?) -> JSONObject?): Result<JSONObject?> {
        val before = httpApi.getAccountData(type).getOrElse { return Result.failure(it) }
        return runCatching { change(before?.let { JSONObject(it.toString()) }) }.mapCatching { after ->
            if (after == null) return@mapCatching before
            val storedBefore = matrixClient.getAccountData(type).getOrNull()
            matrixClient.setAccountData(type, after.toString()).getOrThrow()
            written[type] = Written(storedBefore, after)
            after
        }
    }

    override suspend fun setDeviceOnly(enabled: Boolean): Result<Unit> = deviceOnlyMutex.withLock {
        if (enabled == _deviceOnly.value) return@withLock Result.success(Unit)
        if (enabled) {
            // Starting from the shared settings, as they are now
            val copies = HavenAccountData.DEVICE_ONLY_TYPES.associateWith { type ->
                readShared(type).getOrElse { return@withLock Result.failure(it) }
            }
            devicePrefs.edit {
                copies.forEach { (type, content) ->
                    if (content == null) remove(KEY_COPY_PREFIX + type) else putString(KEY_COPY_PREFIX + type, content.toString())
                }
                putBoolean(KEY_DEVICE_ONLY, true)
            }
        } else {
            devicePrefs.edit { clear() }
        }
        _deviceOnly.value = enabled
        Result.success(Unit)
    }

    /** The content, when the store gave a whole event. */
    private fun unwrap(json: JSONObject): JSONObject =
        json.optJSONObject("content")?.takeIf { json.opt("type") is String } ?: json

    private companion object {
        const val KEY_DEVICE_ONLY = "device_only"
        const val KEY_COPY_PREFIX = "copy."
    }
}
