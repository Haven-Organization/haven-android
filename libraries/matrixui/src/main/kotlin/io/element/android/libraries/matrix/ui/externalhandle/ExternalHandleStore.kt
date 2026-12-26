/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.matrix.ui.externalhandle

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import chat.schildi.lib.preferences.ScPrefs
import chat.schildi.lib.preferences.value
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.SessionCoroutineScope
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.matrix.api.room.BaseRoom
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Haven: users' [ExternalHandle]s, from their global profiles, and whether a bridge vouched for them (in their profile
 * room, only when it's one of yours, like Haven Desktop), with a bot their homeserver names as that
 * platform's bridge bot in its client well-known. Looked up on first use and kept for the
 * session; [updates] changes whenever something new has come in.
 */
@SingleIn(SessionScope::class)
@Inject
class ExternalHandleStore(
    private val matrixClient: MatrixClient,
    @SessionCoroutineScope private val sessionScope: CoroutineScope,
    okHttpClient: OkHttpClient,
) {
    // Its own client without the app's logging interceptor, so the access token can't end up in logs
    private val httpClient = okHttpClient.newBuilder()
        .apply { interceptors().clear() }
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    /** Each user's global profile, as fetched. */
    private val profiles = ConcurrentHashMap<UserId, JSONObject>()

    /** The bridge's vouch for a user's handle (null for none), by user and handle, and until when to keep a missing one. */
    private val vouches = ConcurrentHashMap<Pair<UserId, ExternalHandle>, Vouch>()
    private val vouchLookups = ConcurrentHashMap.newKeySet<Pair<UserId, ExternalHandle>>()

    private data class Vouch(val vouch: ExternalHandles.Vouch?, val until: Long)

    /** The bridge bot each server names for each platform (null for none), and until when to keep a missing one. */
    private val bridgeBots = ConcurrentHashMap<Pair<String, String>, BridgeBot>()
    private val bridgeBotLookups = ConcurrentHashMap.newKeySet<Pair<String, String>>()

    private data class BridgeBot(val bot: String?, val until: Long)
    private val requested = ConcurrentHashMap.newKeySet<Any>()
    private val lookups = Semaphore(MAX_LOOKUPS)

    private val _updates = MutableStateFlow(0)

    /** Changes whenever a profile or a profile room's state has come in. */
    val updates: StateFlow<Int> = _updates.asStateFlow()

    /** [userId]'s handle, when they have one; with [msc4503Enabled] (the lab), also from MSC4503. */
    fun handleOf(userId: UserId, msc4503Enabled: Boolean): ExternalHandle? {
        val profile = profiles[userId]
        if (profile == null) {
            lookUpProfile(userId)
            return null
        }
        return ExternalHandles.ofProfile(profile, msc4503Enabled)
    }

    /**
     * [userId]'s handle text, when the bridge vouched for it (see [ExternalHandles.vouchOf]) and their homeserver names
     * the vouching bot as that platform's bridge bot (see [ExternalHandles.bridgeBotOf]).
     */
    fun verifiedHandleOf(userId: UserId, msc4503Enabled: Boolean): String? {
        val handle = handleOf(userId, msc4503Enabled)?.takeIf { it.source == ExternalHandle.Source.MSC4607 } ?: return null
        val key = userId to handle
        val known = vouches[key]
        if (known == null || (known.vouch == null && System.currentTimeMillis() >= known.until)) lookUpVouching(userId, handle)
        val bot = known?.vouch?.bot ?: return null
        return handle.handle.takeIf { bridgeBotOf(ExternalHandles.serverOf(bot), handle.platform) == bot }
    }

    /** The bridge bot [server] names for [platform], looking it up (again, after a while, when it named none). */
    private fun bridgeBotOf(server: String, platform: String): String? {
        val key = server to platform
        val known = bridgeBots[key]
        if (known == null || (known.bot == null && System.currentTimeMillis() >= known.until)) lookUpBridgeBot(server, platform)
        return known?.bot
    }

    private fun lookUpBridgeBot(server: String, platform: String) {
        val key = server to platform
        if (!bridgeBotLookups.add(key)) return
        sessionScope.launch {
            val wellKnown = lookups.withPermit { fetchWellKnown(server) }
                .onFailure { Timber.w(it, "Couldn't read the client well-known of %s for its bridge bots", server) }
                .getOrNull()
            val bot = ExternalHandles.bridgeBotOf(wellKnown, server, platform)
            bridgeBots[key] = BridgeBot(bot, if (bot != null) Long.MAX_VALUE else System.currentTimeMillis() + RETRY_MS)
            bridgeBotLookups.remove(key)
            _updates.update { it + 1 }
        }
    }

    private fun lookUpProfile(userId: UserId) {
        if (!requested.add(userId)) return
        sessionScope.launch {
            val profile = lookups.withPermit { fetchProfile(userId) }
                .onFailure { Timber.w(it, "Couldn't look up the profile of %s for its external handle", userId) }
                .getOrNull() ?: return@launch
            profiles[userId] = profile
            _updates.update { it + 1 }
        }
    }

    private fun lookUpVouching(userId: UserId, handle: ExternalHandle) {
        val key = userId to handle
        if (!vouchLookups.add(key)) return
        sessionScope.launch {
            val roomId = profiles[userId]?.let(ExternalHandles::profileRoomId)?.let { runCatching { RoomId(it) }.getOrNull() }
            val vouch = if (roomId == null) {
                Result.success(null)
            } else {
                lookups.withPermit {
                    matrixClient.getRoom(roomId)?.use { room -> readVouch(room, userId, handle) } ?: Result.success(null)
                }
            }
            vouch
                .onSuccess { vouches[key] = Vouch(it, if (it != null) Long.MAX_VALUE else System.currentTimeMillis() + RETRY_MS) }
                .onFailure { error ->
                    Timber.w(error, "Couldn't read the profile room of %s for its bridge's vouch", userId)
                    vouches[key] = Vouch(null, System.currentTimeMillis() + RETRY_MS)
                }
            vouchLookups.remove(key)
            _updates.update { it + 1 }
        }
    }

    /**
     * The bridge's vouch for [handle] in [room], [userId]'s profile room. Sliding sync doesn't keep these state events on
     * the device, so when they aren't stored they're fetched from the server, those alone.
     */
    private suspend fun readVouch(room: BaseRoom, userId: UserId, handle: ExternalHandle): Result<ExternalHandles.Vouch?> {
        val verifiedType = ExternalHandles.VERIFIED_CONNECTION_EVENT
        val storedEvent = room.getRawState(verifiedType, handle.platform).getOrNull()
        val storedBridges = ExternalHandles.BRIDGE_EVENTS.flatMap { type -> room.getRawState(type).getOrNull().orEmpty() }
        if (storedEvent != null && storedBridges.isNotEmpty()) {
            ExternalHandles.vouchOf(userId.value, handle, storedEvent, storedBridges)?.let { return Result.success(it) }
        }
        val wanted = listOf(verifiedType to handle.platform) + ExternalHandles.BRIDGE_EVENTS.map { it to "*" }
        return room.havenFetchState(wanted).map { events ->
            val typed = events.map { json -> json to runCatching { JSONObject(json) }.getOrNull() }
            val event = typed.firstOrNull { (_, e) -> e?.optString("type") == verifiedType && e.optString("state_key") == handle.platform }?.first
            val bridges = typed.filter { (_, e) -> e?.optString("type") in ExternalHandles.BRIDGE_EVENTS }.map { it.first }
            ExternalHandles.vouchOf(userId.value, handle, event, bridges)
        }
    }

    private suspend fun fetchProfile(userId: UserId): Result<JSONObject> = withContext(Dispatchers.IO) {
        runCatching {
            val credentials = matrixClient.havenRawCredentials().getOrThrow()
            val request = Request.Builder()
                .url(credentials.homeserverUrl.trimEnd('/') + "/_matrix/client/v3/profile/" + Uri.encode(userId.value))
                .header("Authorization", "Bearer ${credentials.accessToken}")
                .build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("HTTP ${response.code}")
                JSONObject(response.body.string())
            }
        }
    }

    /** The server's client well-known, read without the user's credentials (it's public). */
    private suspend fun fetchWellKnown(server: String): Result<JSONObject> = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder().url(ExternalHandles.wellKnownUrl(server)).build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("HTTP ${response.code}")
                JSONObject(response.body.string())
            }
        }
    }

    private companion object {
        const val MAX_LOOKUPS = 4

        /**
         * How long a server that names no bridge bot, or a profile room without a vouch, is believed (or one that couldn't
         * be asked waited for) before asking again.
         */
        const val RETRY_MS = 10 * 60 * 1000L
    }
}

/** The session's [ExternalHandleStore]; null outside a session (and in previews), where no handles are shown. */
val LocalExternalHandleStore = staticCompositionLocalOf<ExternalHandleStore?> { null }

/** Whether MSC4503 external handles are read (the Labs setting). */
@Composable
fun msc4503ExternalHandlesEnabled(): Boolean = ScPrefs.HAVEN_MSC4503_EXTERNAL_HANDLES.value()

/** [userId]'s handle on another network, when they have one. */
@Composable
fun rememberExternalHandle(userId: UserId): ExternalHandle? {
    val store = LocalExternalHandleStore.current ?: return null
    val msc4503 = msc4503ExternalHandlesEnabled()
    val updates by store.updates.collectAsState()
    return remember(userId, msc4503, updates) { store.handleOf(userId, msc4503) }
}

/** [userId]'s handle on another network, when the bridge vouched for it (and so it can stand in for their Matrix ID). */
@Composable
fun rememberVerifiedExternalHandle(userId: UserId): String? {
    val store = LocalExternalHandleStore.current ?: return null
    val msc4503 = msc4503ExternalHandlesEnabled()
    val updates by store.updates.collectAsState()
    return remember(userId, msc4503, updates) { store.verifiedHandleOf(userId, msc4503) }
}
