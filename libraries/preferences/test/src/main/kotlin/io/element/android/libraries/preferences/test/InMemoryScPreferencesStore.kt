/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.preferences.test

import chat.schildi.lib.preferences.AbstractScPref
import chat.schildi.lib.preferences.ScPref
import chat.schildi.lib.preferences.ScPreferencesStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * SC preferences for tests: each setting's default, unless it's set here, e.g. to its upstream value to test upstream's behaviour.
 */
class InMemoryScPreferencesStore(
    values: Map<ScPref<*>, Any?> = emptyMap(),
) : ScPreferencesStore {
    private val settings = MutableStateFlow(values.mapKeys { it.key.sKey })

    @Suppress("UNCHECKED_CAST")
    private fun <T> valueOf(scPref: ScPref<T>, settings: Map<String, Any?>): T =
        if (scPref.sKey in settings) settings[scPref.sKey] as T else scPref.defaultValue

    override suspend fun <T> setSetting(scPref: ScPref<T>, value: T) {
        settings.value += scPref.sKey to value
    }

    override suspend fun <T> setSettingTypesafe(scPref: ScPref<T>, value: Any?) {
        settings.value += scPref.sKey to value
    }

    override fun <T> settingFlow(scPref: ScPref<T>): Flow<T> = settings.map { valueOf(scPref, it) }

    override fun <T> combinedSettingValueAndEnabledFlow(transform: ((ScPref<*>) -> Any?, (ScPref<*>) -> Boolean) -> T): Flow<T> =
        settings.map { current -> transform({ valueOf(it, current) }, { true }) }

    override fun isEnabledFlow(scPref: AbstractScPref): Flow<Boolean> = flowOf(true)

    override fun <T> getCachedOrDefaultValue(scPref: ScPref<T>): T = valueOf(scPref, settings.value)

    override suspend fun reset() {
        settings.value = emptyMap()
    }

    override suspend fun prefetch() = Unit
}
