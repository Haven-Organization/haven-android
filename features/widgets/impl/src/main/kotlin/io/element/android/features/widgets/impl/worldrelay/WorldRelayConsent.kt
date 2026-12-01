/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.worldrelay

import android.content.Context
import androidx.core.content.edit
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.matrix.api.MatrixClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

internal enum class RelayConsent { Allowed, Denied }

/**
 * Haven: what the user has said about apps' world relays, on this device: one device saying yes doesn't speak for the others.
 * It's for a login, so logging out ends it, for an app, and for a site: another is another question.
 */
@SingleIn(SessionScope::class)
@Inject
class WorldRelayConsent(
    @ApplicationContext context: Context,
    private val matrixClient: MatrixClient,
) {
    private val preferences = context.getSharedPreferences("haven_world_relay", Context.MODE_PRIVATE)
    private val login get() = "${matrixClient.sessionId.value}|${matrixClient.deviceId.value}|"
    private val _changes = MutableStateFlow(0)

    /** Says that any of it changed. */
    internal val changes: StateFlow<Int> = _changes

    private fun key(appId: String, what: String) = "$login$what|$appId"

    internal fun get(appId: String, origin: String): RelayConsent? = when (preferences.getString(key(appId, "consent"), null)) {
        "allowed $origin" -> RelayConsent.Allowed
        "denied" -> RelayConsent.Denied
        else -> null
    }

    internal fun set(appId: String, origin: String, consent: RelayConsent?) = write(
        key(appId, "consent"),
        when (consent) {
            RelayConsent.Allowed -> "allowed $origin"
            RelayConsent.Denied -> "denied"
            null -> null
        }
    )

    internal fun skipsPublicJoins(appId: String): Boolean = preferences.getString(key(appId, "publicJoins"), null) == "1"

    internal fun setSkipsPublicJoins(appId: String, skip: Boolean) = write(key(appId, "publicJoins"), if (skip) "1" else null)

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
}
