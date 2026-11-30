/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.appnav.loggedin

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import androidx.core.app.NotificationManagerCompat
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import io.element.android.libraries.di.annotations.ApplicationContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged

/** Haven: whether the system lets the app show notifications. */
interface AppNotificationsAllowed {
    fun asFlow(): Flow<Boolean>
}

@ContributesBinding(AppScope::class)
class DefaultAppNotificationsAllowed(
    @ApplicationContext private val context: Context,
) : AppNotificationsAllowed {
    /**
     * Android doesn't tell about a change made in its settings or by its permission dialog, but an activity is resumed
     * after either, so it's read again then.
     */
    override fun asFlow(): Flow<Boolean> = callbackFlow {
        val notificationManager = NotificationManagerCompat.from(context)
        val application = context.applicationContext as Application
        val callbacks = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                trySend(notificationManager.areNotificationsEnabled())
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        application.registerActivityLifecycleCallbacks(callbacks)
        trySend(notificationManager.areNotificationsEnabled())
        awaitClose { application.unregisterActivityLifecycleCallbacks(callbacks) }
    }
        .conflate()
        .distinctUntilChanged()
}
