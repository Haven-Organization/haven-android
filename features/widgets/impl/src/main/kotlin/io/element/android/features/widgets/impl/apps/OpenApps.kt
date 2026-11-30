/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.apps

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.element.android.features.widgets.api.PopoutTarget
import io.element.android.libraries.di.SessionScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/**
 * Haven: the widgets and games that are open, so each runs in one place at a time, here or in a window of its own: two
 * copies of a game would write over each other's saves.
 */
@SingleIn(SessionScope::class)
@Inject
class OpenApps {
    /** A page or window that's open. */
    class Owner(val target: PopoutTarget, val isPopout: Boolean)

    /** [elsewhere]: the window it's running in instead. */
    class Claim(val isHeld: Boolean, val elsewhere: PopoutTarget? = null)

    private class Held(val owner: Owner, val token: Any)

    private val held = MutableStateFlow<Map<String, Held>>(emptyMap())

    private fun claim(key: String, owner: Owner, token: Any): Boolean = synchronized(this) {
        val holder = held.value[key]
        if (holder != null && holder.owner !== owner) return false
        held.value += key to Held(owner, token)
        true
    }

    private fun release(key: String, token: Any) = synchronized(this) {
        if (held.value[key]?.token === token) held.value -= key
    }

    /** Claims what runs under [key] (null: nothing to run yet) for [owner], when nothing else has it, for as long as it's composed. */
    @Composable
    fun claim(key: String?, owner: Owner): Claim {
        val claim by produceState(Claim(false), key, owner) {
            value = Claim(false)
            if (key == null) return@produceState
            val token = Any()
            try {
                while (!claim(key, owner, token)) {
                    val holder = held.value[key]
                    // A page that's closing lets go of it in a moment
                    value = Claim(false, holder?.owner?.takeIf { it.isPopout }?.target)
                    held.first { it[key] !== holder }
                }
                value = Claim(true)
                awaitCancellation()
            } finally {
                release(key, token)
            }
        }
        return claim
    }
}
