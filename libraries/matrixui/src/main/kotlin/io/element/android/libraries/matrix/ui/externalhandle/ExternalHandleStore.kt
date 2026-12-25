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
 * Haven: users' [ExternalHandle]s, from their global profiles, and whether a bridge vouched for them (from the local copy
 * of their profile room, like Haven Desktop: nothing is fetched for that). Looked up on first use and kept for the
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

    /** Whether the bridge vouched for a user's handle, by user and handle. */
    private val vouched = ConcurrentHashMap<Pair<UserId, ExternalHandle>, Boolean>()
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

    /** [userId]'s handle text, when the bridge vouched for it (see [ExternalHandles.verifiedHandle]). */
    fun verifiedHandleOf(userId: UserId, msc4503Enabled: Boolean): String? {
        val handle = handleOf(userId, msc4503Enabled)?.takeIf { it.source == ExternalHandle.Source.MSC4607 } ?: return null
        val key = userId to handle
        val isVouched = vouched[key]
        if (isVouched == null) {
            lookUpVouching(userId, handle)
            return null
        }
        return handle.handle.takeIf { isVouched }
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
        if (!requested.add(key)) return
        sessionScope.launch {
            val roomId = profiles[userId]?.let(ExternalHandles::profileRoomId)?.let { runCatching { RoomId(it) }.getOrNull() }
            val result = roomId?.let { id ->
                lookups.withPermit {
                    matrixClient.getRoom(id)?.use { room ->
                        val event = room.getRawState(ExternalHandles.VERIFIED_CONNECTION_EVENT, handle.platform).getOrNull()
                        val bridges = ExternalHandles.BRIDGE_EVENTS.flatMap { type -> room.getRawState(type).getOrNull().orEmpty() }
                        ExternalHandles.verifiedHandle(userId.value, handle, event, bridges) != null
                    }
                }
            } ?: false
            vouched[key] = result
            _updates.update { it + 1 }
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

    private companion object {
        const val MAX_LOOKUPS = 4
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
