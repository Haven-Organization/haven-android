/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.messages.impl.timeline.components.event.webxdc

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.Binds
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.IntoMap
import io.element.android.features.messages.impl.timeline.di.TimelineItemEventContentKey
import io.element.android.features.messages.impl.timeline.di.TimelineItemPresenterFactory
import io.element.android.features.messages.impl.timeline.model.event.TimelineItemFileContent
import io.element.android.features.social.api.GameApp
import io.element.android.features.social.api.HavenAppItem
import io.element.android.features.social.api.HavenAppPrompts
import io.element.android.features.social.api.HavenAppRemoval
import io.element.android.features.social.api.HavenAppsService
import io.element.android.features.social.api.findFor
import io.element.android.features.social.api.rememberHavenAppPrompts
import io.element.android.features.social.api.rememberHavenAppRemoval
import io.element.android.features.widgets.api.GameAppAdder
import io.element.android.features.widgets.api.GameInMessage
import io.element.android.features.widgets.api.WEBXDC_COVER_READ_MAX_SIZE
import io.element.android.features.widgets.api.isFlashFile
import io.element.android.features.widgets.api.isWebxdcFile
import io.element.android.features.widgets.api.webxdcFallbackName
import io.element.android.libraries.architecture.Presenter
import io.element.android.libraries.di.RoomScope
import io.element.android.libraries.di.annotations.SessionCoroutineScope
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.room.BaseRoom
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

data class WebxdcCartridgeState(
    /** The game's name: its manifest's, or its file's. */
    val name: String,
    /** A Flash game, rather than a webxdc one. */
    val flash: Boolean,
    /** The game's cover, once read. */
    val cover: WebxdcTimelineCover?,
    /** Whether Apps are turned on (Settings > Apps), so a game can be added to them. */
    val appsEnabled: Boolean,
    /** The user's game apps, and what tells which of them this one is. */
    val gameApps: ImmutableList<GameApp>,
    val roomId: String,
    val mxc: String,
    val removal: HavenAppRemoval,
    val prompts: HavenAppPrompts,
    /** Adding or removing a game from Apps. */
    val changingApps: Boolean,
    val eventSink: (WebxdcCartridgeEvent) -> Unit,
) {
    /** The user's app for the game posted as [eventId], if there is one. */
    fun appFor(eventId: EventId): GameApp? = gameApps.findFor(roomId, eventId.value, mxc, saveKey = null)
}

sealed interface WebxdcCartridgeEvent {
    /** Reads the game's name and icon, for a small enough game (like Desktop, which reads them when media shows). */
    data object LoadCover : WebxdcCartridgeEvent

    /** Adds the game posted as [eventId] to the user's Apps, or removes it. */
    data class ToggleApp(val eventId: EventId) : WebxdcCartridgeEvent
}

/**
 * Haven: a webxdc game in the timeline, shown as Desktop shows it: a cartridge with the game's icon, its name, and
 * Play, Add to Apps and Download.
 */
@AssistedInject
class WebxdcCartridgePresenter(
    @Assisted private val content: TimelineItemFileContent,
    private val room: BaseRoom,
    private val covers: WebxdcCovers,
    private val appsService: HavenAppsService,
    private val adder: GameAppAdder,
    @SessionCoroutineScope private val sessionCoroutineScope: CoroutineScope,
) : Presenter<WebxdcCartridgeState> {
    @AssistedFactory
    fun interface Factory : TimelineItemPresenterFactory<TimelineItemFileContent, WebxdcCartridgeState> {
        override fun create(content: TimelineItemFileContent): WebxdcCartridgePresenter
    }

    @Composable
    override fun present(): WebxdcCartridgeState {
        val scope = rememberCoroutineScope()
        var cover by remember { mutableStateOf(covers.cached(content.mediaSource)) }
        var changingApps by remember { mutableStateOf(false) }
        val gameApps by appsService.gameApps.collectAsState()
        val appPreferences by appsService.appPreferences.collectAsState()
        val roomId = room.roomId.value
        val removal = rememberHavenAppRemoval(appsService)
        val prompts = rememberHavenAppPrompts()
        val apps = remember(gameApps) { gameApps.map { it.app }.filter { !it.bundled }.toImmutableList() }
        val name = cover?.cover?.name ?: webxdcFallbackName(content.filename) ?: content.filename
        // Like Desktop: a Flash movie has no name or icon of its own, so it's only downloaded to play.
        val flash = remember(content) { !isWebxdcFile(content.filename, content.mimeType) && isFlashFile(content.filename, content.mimeType) }

        fun handle(event: WebxdcCartridgeEvent) {
            when (event) {
                WebxdcCartridgeEvent.LoadCover -> {
                    val size = content.fileSize ?: return
                    if (flash || cover != null || size > WEBXDC_COVER_READ_MAX_SIZE) return
                    scope.launch { covers.load(content.mediaSource, content.mimeType, content.filename)?.let { cover = it } }
                }
                is WebxdcCartridgeEvent.ToggleApp -> {
                    if (changingApps) return
                    val added = apps.findFor(roomId, event.eventId.value, content.mediaSource.safeUrl, saveKey = null)
                    if (added != null) {
                        removal.request(HavenAppItem.Game(added))
                        return
                    }
                    changingApps = true
                    sessionCoroutineScope.launch {
                        try {
                            adder.add(
                                GameInMessage(
                                    roomId = roomId,
                                    roomName = room.info().name,
                                    eventId = event.eventId.value,
                                    source = content.mediaSource,
                                    fileName = content.filename,
                                    mimeType = content.mimeType,
                                    size = content.fileSize,
                                ),
                                prompts,
                            )
                        } finally {
                            changingApps = false
                        }
                    }
                }
            }
        }

        return WebxdcCartridgeState(
            name = name,
            flash = flash,
            cover = cover,
            appsEnabled = !appPreferences.disabled,
            gameApps = apps,
            roomId = roomId,
            mxc = content.mediaSource.safeUrl,
            removal = removal,
            prompts = prompts,
            changingApps = changingApps,
            eventSink = ::handle,
        )
    }
}

@BindingContainer
@ContributesTo(RoomScope::class)
interface WebxdcCartridgePresenterBindingContainer {
    @Binds
    @IntoMap
    @TimelineItemEventContentKey(TimelineItemFileContent::class)
    fun bindWebxdcCartridgePresenterFactory(factory: WebxdcCartridgePresenter.Factory): TimelineItemPresenterFactory<*, *>
}
