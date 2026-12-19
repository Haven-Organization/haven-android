/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.x.popout

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.core.content.IntentCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.bumble.appyx.core.integrationpoint.NodeActivity
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.ContributesTo
import io.element.android.appnav.di.SessionGraphFactory
import io.element.android.compound.colors.SemanticColorsLightDark
import io.element.android.compound.theme.ElementTheme
import io.element.android.features.lockscreen.api.LockScreenLockState
import io.element.android.features.lockscreen.api.handleSecureFlag
import io.element.android.features.preferences.api.CacheService
import io.element.android.features.widgets.api.AppPopouts
import io.element.android.features.widgets.api.PopoutHost
import io.element.android.features.widgets.api.PopoutTarget
import io.element.android.features.widgets.api.WidgetsEntryPoint
import io.element.android.libraries.architecture.appyx.DebugNavStateNodeHost
import io.element.android.libraries.architecture.bindings
import io.element.android.libraries.designsystem.theme.ElementThemeApp
import io.element.android.libraries.designsystem.utils.snackbar.LocalSnackbarDispatcher
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.MatrixClientProvider
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.permalink.PermalinkData
import io.element.android.libraries.matrix.api.core.SessionId
import io.element.android.libraries.matrixmedia.api.ImageLoaderHolder
import io.element.android.libraries.push.impl.intent.IntentProvider
import io.element.android.libraries.sessionstorage.api.SessionStore
import io.element.android.services.analytics.compose.LocalAnalyticsService
import io.element.android.x.di.AppBindings
import io.element.android.x.intent.SafeUriHandler
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import timber.log.Timber

@ContributesTo(AppScope::class)
interface HavenPopoutBindings {
    fun matrixClientProvider(): MatrixClientProvider
    fun sessionGraphFactory(): SessionGraphFactory
    fun widgetsEntryPoint(): WidgetsEntryPoint
    fun intentProvider(): IntentProvider
    fun sessionStore(): SessionStore
    fun cacheService(): CacheService
    fun imageLoaderHolder(): ImageLoaderHolder
}

/**
 * Haven: a widget or game in a window of its own: a task, with a card in the app switcher under the app's own icon. Its
 * name there can't be set at run time (only the one read to those who can't see it), so it's the activity's: there's one for
 * games and one for widgets.
 */
abstract class HavenPopoutActivity : NodeActivity(), PopoutHost {
    private var matrixClient by mutableStateOf<MatrixClient?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sessionId = intent.getStringExtra(EXTRA_SESSION_ID)?.let(::SessionId)
        val target = IntentCompat.getParcelableExtra(intent, EXTRA_TARGET, PopoutTarget::class.java)
        if (sessionId == null || target == null) {
            finishAndRemoveTask()
            return
        }
        val appBindings: AppBindings = bindings()
        val bindings: HavenPopoutBindings = bindings()
        handleLock(appBindings)
        closeWithSession(bindings, sessionId)
        enableEdgeToEdge()
        lifecycleScope.launch {
            bindings.matrixClientProvider().getOrRestore(sessionId)
                .onSuccess { matrixClient = it }
                .onFailure {
                    Timber.w(it, "Couldn't restore the session of a popped out app")
                    finishAndRemoveTask()
                }
        }
        setContent { Content(appBindings, bindings, sessionId, target) }
    }

    /** The same lock as the main window's. */
    private fun handleLock(appBindings: AppBindings) {
        val lockScreenService = appBindings.lockScreenService()
        lockScreenService.handleSecureFlag(this)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                lockScreenService.lockState.collect { state ->
                    if (state == LockScreenLockState.Locked) startActivity(appBindings.lockScreenEntryPoint().pinUnlockIntent(this@HavenPopoutActivity))
                }
            }
        }
    }

    /** Closes when the account is logged out, or its cache is cleared (its session is started anew then). */
    private fun closeWithSession(bindings: HavenPopoutBindings, sessionId: SessionId) {
        lifecycleScope.launch {
            bindings.sessionStore().sessionsFlow().first { sessions -> sessions.none { it.userId == sessionId.value && it.isTokenValid } }
            finishAndRemoveTask()
        }
        lifecycleScope.launch {
            bindings.cacheService().clearedCacheEventFlow.first { it == sessionId }
            finishAndRemoveTask()
        }
    }

    @Composable
    private fun Content(appBindings: AppBindings, bindings: HavenPopoutBindings, sessionId: SessionId, target: PopoutTarget) {
        val colors by remember {
            appBindings.enterpriseService().semanticColorsFlow(sessionId = sessionId)
        }.collectAsState(SemanticColorsLightDark.default)
        ElementThemeApp(
            appPreferencesStore = appBindings.preferencesStore(),
            featureFlagService = appBindings.featureFlagService(),
            compoundLight = colors.light,
            compoundDark = colors.dark,
            buildMeta = appBindings.buildMeta(),
        ) {
            CompositionLocalProvider(
                LocalSnackbarDispatcher provides appBindings.snackbarDispatcher(),
                LocalUriHandler provides SafeUriHandler(this),
                LocalAnalyticsService provides appBindings.analyticsService(),
            ) {
                Box(Modifier.fillMaxSize().background(ElementTheme.colors.bgCanvasDefault)) {
                    matrixClient?.let { AppWindow(bindings, it, target) }
                }
            }
        }
    }

    @Composable
    private fun AppWindow(bindings: HavenPopoutBindings, client: MatrixClient, target: PopoutTarget) {
        // The main window's graph, when that's open: two would each have a copy of what writes a game's moves
        val graph = remember(client) { bindings.sessionGraphFactory().acquire(client) }
        DisposableEffect(client) {
            onDispose { bindings.sessionGraphFactory().release(client) }
        }
        val callback = remember(client) {
            object : WidgetsEntryPoint.Callback {
                override fun onDone() = close()

                override fun navigateToRoom(roomId: RoomId, eventId: EventId?) {
                    startActivity(bindings.intentProvider().getViewRoomIntent(client.sessionId, roomId, threadId = null, eventId = eventId))
                }

                override fun openWidget(roomId: RoomId, widgetId: String) = Unit

                // Haven: in the main window, as a matrix.to link opened from outside (profile/group rooms in Social)
                override fun openPermalink(link: PermalinkData, url: String) {
                    runCatching {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(packageName))
                    }.onFailure { Timber.w(it, "Couldn't open a widget's link in the app") }
                }

                // Haven: in the main window, brought up over this one
                override fun openCreateProfile(sessionId: SessionId): Boolean {
                    val opened = super.openCreateProfile(sessionId)
                    if (opened) {
                        runCatching {
                            packageManager.getLaunchIntentForPackage(packageName)?.let {
                                startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                            }
                        }.onFailure { Timber.w(it, "Couldn't bring up the main window for Create Profile") }
                    }
                    return opened
                }
            }
        }
        DebugNavStateNodeHost(integrationPoint = appyxV1IntegrationPoint) { buildContext ->
            HavenPopoutNode(
                buildContext = buildContext,
                graph = graph,
                target = target,
                matrixClient = client,
                imageLoaderHolder = bindings.imageLoaderHolder(),
                widgetsEntryPoint = bindings.widgetsEntryPoint(),
                callback = callback,
                host = this@HavenPopoutActivity,
            )
        }
    }

    override fun describe(name: String, icon: Bitmap) {
        val description = if (Build.VERSION.SDK_INT >= ANDROID_17) {
            ActivityManager.TaskDescription.Builder().setLabel(name).setIcon(Icon.createWithBitmap(icon)).build()
        } else {
            // The builder before that only takes an icon of the app's resources
            @Suppress("DEPRECATION")
            ActivityManager.TaskDescription(name, icon)
        }
        setTaskDescription(description)
    }

    override fun close() = finishAndRemoveTask()

    companion object {
        private const val EXTRA_SESSION_ID = "session_id"
        private const val EXTRA_TARGET = "target"
        private const val ANDROID_17 = 37

        /** What the window's task is known by. */
        internal fun uriOf(sessionId: SessionId, target: PopoutTarget): Uri =
            "haven-popout://${Uri.encode(sessionId.value)}/${Uri.encode(target.key)}".toUri()

        internal fun intent(context: Context, sessionId: SessionId, target: PopoutTarget): Intent {
            val activity = if (target.isGame) HavenGamePopoutActivity::class.java else HavenWidgetPopoutActivity::class.java
            return Intent(context, activity)
                .setData(uriOf(sessionId, target))
                .putExtra(EXTRA_SESSION_ID, sessionId.value)
                .putExtra(EXTRA_TARGET, target)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
        }
    }
}

class HavenGamePopoutActivity : HavenPopoutActivity()

class HavenWidgetPopoutActivity : HavenPopoutActivity()

@ContributesBinding(AppScope::class)
class DefaultAppPopouts : AppPopouts {
    override fun open(context: Context, sessionId: SessionId, target: PopoutTarget) {
        val uri = HavenPopoutActivity.uriOf(sessionId, target)
        // Not started again when it's open: that would start the app in it afresh
        val task = context.getSystemService(ActivityManager::class.java).appTasks.firstOrNull { task ->
            runCatching { task.taskInfo?.baseIntent?.data }.getOrNull() == uri
        }
        if (task != null) task.moveToFront() else context.startActivity(HavenPopoutActivity.intent(context, sessionId, target))
    }
}
