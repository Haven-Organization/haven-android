/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.apps

import android.content.Context
import androidx.core.content.edit
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.matrix.api.MatrixClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import java.net.URLEncoder

/** What is remembered for a widget app in one place it runs: a room, or (null) no room. */
data class RememberedInPlace(
    val roomId: String?,
    /** What the user allowed it to do, as they were asked. */
    val capabilities: List<String>,
    /** Whether it may confirm who they are to its site, if they answered. */
    val identity: Boolean?,
)

/** What in a place to forget. */
enum class RememberedChoice { Capabilities, Identity }

/**
 * Haven: the answers the user told a widget app to remember on this device, like Haven Desktop's: what it may do and whether it
 * may confirm who they are, kept per place it runs, and its microphone, kept for its site. Shown on the app's page in
 * Settings > Apps, where each can be forgotten so the app asks again. It's for a login: another login asks again.
 */
@SingleIn(SessionScope::class)
@Inject
class AppPermissionMemory(
    @ApplicationContext context: Context,
    private val matrixClient: MatrixClient,
) {
    private val preferences = context.getSharedPreferences("haven_app_permissions", Context.MODE_PRIVATE)
    private val login get() = "${matrixClient.sessionId.value}|${matrixClient.deviceId.value}|"
    private val _changes = MutableStateFlow(0)

    /** Says that any of it changed. */
    val changes: StateFlow<Int> = _changes

    // The app's id is encoded, so one whose id starts another's (or holds the separator) isn't taken for it
    private fun appPrefix(what: String, appId: String) = "$login$what|${URLEncoder.encode(appId, "UTF-8")}|"

    private fun key(what: String, appId: String, roomId: String?) = appPrefix(what, appId) + (roomId ?: NO_ROOM)

    fun capabilities(appId: String, roomId: String?): Set<String> = readList(key(CAPABILITIES, appId, roomId)).toSet()

    /** Adds [descriptions] to what the app may do in the place without asking. */
    fun rememberCapabilities(appId: String, roomId: String?, descriptions: List<String>) {
        val key = key(CAPABILITIES, appId, roomId)
        val all = (readList(key) + descriptions).distinct()
        write(key, JSONArray(all).toString())
    }

    fun identity(appId: String, roomId: String?): Boolean? = when (preferences.getString(key(IDENTITY, appId, roomId), null)) {
        ALLOWED -> true
        REFUSED -> false
        else -> null
    }

    /** Remembers whether the app may confirm who the user is to its site, or (null) forgets it. */
    fun setIdentity(appId: String, roomId: String?, allowed: Boolean?) =
        write(key(IDENTITY, appId, roomId), allowed?.let { if (it) ALLOWED else REFUSED })

    /** The remembered microphone answer for the app's site; one for another site isn't its. */
    fun microphone(appId: String, origin: String): Boolean? {
        val value = preferences.getString(appPrefix(MICROPHONE, appId), null) ?: return null
        return when (value) {
            "$ALLOWED $origin" -> true
            "$REFUSED $origin" -> false
            else -> null
        }
    }

    fun setMicrophone(appId: String, origin: String, allowed: Boolean?) =
        write(appPrefix(MICROPHONE, appId), allowed?.let { "${if (it) ALLOWED else REFUSED} $origin" })

    /** Everything remembered for the app's places, one per place with anything in it: no room first. */
    fun rememberedFor(appId: String): List<RememberedInPlace> {
        val keys = preferences.all.keys
        fun placesOf(what: String): List<String?> {
            val prefix = appPrefix(what, appId)
            return keys.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix).takeIf { place -> place != NO_ROOM } }
        }
        return (placesOf(CAPABILITIES) + placesOf(IDENTITY))
            .distinct()
            .sortedWith(compareBy(nullsFirst()) { it })
            .map { roomId -> RememberedInPlace(roomId, readList(key(CAPABILITIES, appId, roomId)), identity(appId, roomId)) }
            .filter { it.capabilities.isNotEmpty() || it.identity != null }
    }

    /** Forgets a choice, so the app asks again the next time it needs it there. */
    fun forget(appId: String, roomId: String?, choice: RememberedChoice) = when (choice) {
        RememberedChoice.Capabilities -> write(key(CAPABILITIES, appId, roomId), null)
        RememberedChoice.Identity -> setIdentity(appId, roomId, null)
    }

    /** Forgets everything remembered for the app. */
    fun forgetAll(appId: String) {
        val prefixes = listOf(CAPABILITIES, IDENTITY).map { appPrefix(it, appId) }
        preferences.edit {
            preferences.all.keys.filter { key -> prefixes.any(key::startsWith) }.forEach { remove(it) }
            remove(appPrefix(MICROPHONE, appId))
        }
        _changes.value++
    }

    private fun readList(key: String): List<String> {
        val array = preferences.getString(key, null)?.let { runCatching { JSONArray(it) }.getOrNull() } ?: return emptyList()
        return (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotEmpty) }
    }

    private fun write(key: String, value: String?) {
        preferences.edit {
            // What earlier logins of the user's said is over
            preferences.all.keys
                .filter { it.startsWith("${matrixClient.sessionId.value}|") && !it.startsWith(login) }
                .forEach { remove(it) }
            if (value == null) remove(key) else putString(key, value)
        }
        _changes.value++
    }

    private companion object {
        const val CAPABILITIES = "capabilities"
        const val IDENTITY = "identity"
        const val MICROPHONE = "microphone"
        const val NO_ROOM = "-"
        const val ALLOWED = "allowed"
        const val REFUSED = "refused"
    }
}
