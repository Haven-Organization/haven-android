/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2023-2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.x.di

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.SingleIn
import io.element.android.appnav.di.SessionGraphFactory
import io.element.android.libraries.matrix.api.MatrixClient
import java.util.IdentityHashMap

@SingleIn(AppScope::class) // Haven: for the shared graphs
@ContributesBinding(AppScope::class)
class DefaultSessionGraphFactory(
    private val appGraph: AppGraph,
) : SessionGraphFactory {
    override fun create(client: MatrixClient): Any {
        return appGraph.sessionGraphFactory.create(client)
    }

    // Haven
    private class Shared(val graph: Any, var users: Int)

    private val shared = IdentityHashMap<MatrixClient, Shared>()

    override fun acquire(client: MatrixClient): Any = synchronized(shared) {
        val entry = shared.getOrPut(client) { Shared(create(client), 0) }
        entry.users++
        entry.graph
    }

    override fun release(client: MatrixClient) {
        synchronized(shared) {
            val entry = shared[client] ?: return
            entry.users--
            if (entry.users <= 0) shared.remove(client)
        }
    }
}
