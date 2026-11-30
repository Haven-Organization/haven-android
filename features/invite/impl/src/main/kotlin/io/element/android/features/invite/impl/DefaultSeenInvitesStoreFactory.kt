/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.features.invite.impl

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.SingleIn
import io.element.android.features.invite.api.SeenInvitesStore
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.matrix.api.core.SessionId
import io.element.android.libraries.sessionstorage.api.observer.SessionObserver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import java.util.concurrent.ConcurrentHashMap

@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class DefaultSeenInvitesStoreFactory(
    @ApplicationContext private val context: Context,
    private val sessionObserver: SessionObserver,
) : SeenInvitesStoreFactory {
    // We can have only one class accessing a single data store, so keep a cache of them.
    private val cache = ConcurrentHashMap<SessionId, CachedStore>()

    // Haven
    private class CachedStore(val store: SeenInvitesStore, val scope: CoroutineScope)

    override fun getOrCreate(
        sessionId: SessionId,
        sessionCoroutineScope: CoroutineScope,
    ): SeenInvitesStore {
        // Haven: the store stops working with the scope of its session, so once that has ended (signing out, clearing the
        // cache) the user's next session needs a new one. With the old one, the room list would wait for it forever.
        return cache.compute(sessionId) { _, cached ->
            cached?.takeIf { it.scope.isActive } ?: CachedStore(
                store = DefaultSeenInvitesStore(
                    context = context,
                    sessionId = sessionId,
                    sessionCoroutineScope = sessionCoroutineScope,
                    sessionObserver = sessionObserver,
                ),
                scope = sessionCoroutineScope,
            )
        }!!.store
    }
}
