/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2023-2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.appnav

import android.os.Parcelable
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import com.bumble.appyx.core.composable.PermanentChild
import com.bumble.appyx.core.lifecycle.subscribe
import com.bumble.appyx.core.modality.BuildContext
import com.bumble.appyx.core.navigation.NavElements
import com.bumble.appyx.core.navigation.NavKey
import com.bumble.appyx.core.navigation.model.permanent.PermanentNavModel
import com.bumble.appyx.core.node.Node
import com.bumble.appyx.core.plugin.Plugin
import com.bumble.appyx.navmodel.backstack.BackStack
import com.bumble.appyx.navmodel.backstack.BackStack.State.ACTIVE
import com.bumble.appyx.navmodel.backstack.BackStack.State.CREATED
import com.bumble.appyx.navmodel.backstack.BackStack.State.STASHED
import com.bumble.appyx.navmodel.backstack.BackStackElement
import com.bumble.appyx.navmodel.backstack.BackStackElements
import com.bumble.appyx.navmodel.backstack.operation.BackStackOperation
import com.bumble.appyx.navmodel.backstack.operation.Push
import com.bumble.appyx.navmodel.backstack.operation.pop
import com.bumble.appyx.navmodel.backstack.operation.push
import com.bumble.appyx.navmodel.backstack.operation.replace
import com.bumble.appyx.navmodel.backstack.operation.singleTop
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedInject
import io.element.android.annotations.ContributesNode
import io.element.android.appnav.loggedin.LoggedInNode
import io.element.android.appnav.loggedin.MediaPreviewConfigMigration
import io.element.android.appnav.loggedin.SendQueues
import io.element.android.appnav.room.RoomFlowNode
import io.element.android.appnav.room.RoomNavigationTarget
import io.element.android.appnav.room.joined.JoinedRoomLoadedFlowNode
import io.element.android.compound.colors.SemanticColorsLightDark
import io.element.android.features.callnative.api.NativeCallHost
import io.element.android.features.createroom.api.CreateRoomEntryPoint
import io.element.android.features.enterprise.api.EnterpriseService
import io.element.android.features.enterprise.api.SessionEnterpriseService
import io.element.android.features.ftue.api.FtueEntryPoint
import io.element.android.features.ftue.api.state.FtueService
import io.element.android.features.ftue.api.state.FtueState
import io.element.android.features.home.api.HomeEntryPoint
import io.element.android.features.linknewdevice.api.LinkNewDeviceEntryPoint
import io.element.android.features.location.api.LocalMapTilerConfig
import io.element.android.features.location.api.LocationService
import io.element.android.features.location.api.live.ActiveLiveLocationShareManager
import io.element.android.features.networkmonitor.api.NetworkMonitor
import io.element.android.features.networkmonitor.api.NetworkStatus
import io.element.android.features.networkmonitor.api.ui.ConnectivityIndicatorContainer
import io.element.android.features.preferences.api.PreferencesEntryPoint
import io.element.android.features.roomdirectory.api.RoomDescription
import io.element.android.features.roomdirectory.api.RoomDirectoryEntryPoint
import io.element.android.features.securebackup.api.SecureBackupEntryPoint
import io.element.android.features.securebackup.api.SecureBackupRecoveryKeyEntryPoint
import io.element.android.features.startchat.api.StartChatEntryPoint
import io.element.android.features.userprofile.api.UserProfileEntryPoint
import io.element.android.features.verifysession.api.IncomingVerificationEntryPoint
import io.element.android.libraries.architecture.BackstackView
import io.element.android.libraries.architecture.BaseFlowNode
import io.element.android.libraries.architecture.callback
import io.element.android.libraries.architecture.createNode
import io.element.android.libraries.architecture.waitForChildAttached
import io.element.android.libraries.architecture.waitForNavTargetAttached
import io.element.android.libraries.core.meta.BuildMeta
import io.element.android.libraries.designsystem.theme.ElementThemeApp
import io.element.android.libraries.designsystem.utils.snackbar.SnackbarDispatcher
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.SessionCoroutineScope
import io.element.android.libraries.featureflag.api.FeatureFlagService
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.RoomIdOrAlias
import io.element.android.libraries.matrix.api.core.SessionId
import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.matrix.api.core.toRoomIdOrAlias
import io.element.android.libraries.matrix.api.core.asEventId
import io.element.android.libraries.matrix.api.permalink.PermalinkData
import io.element.android.libraries.matrix.api.room.JoinedRoom
import io.element.android.libraries.matrix.api.sync.SyncService
import io.element.android.libraries.matrix.api.verification.VerificationRequest
import io.element.android.libraries.preferences.api.store.AppPreferencesStore
import io.element.android.libraries.push.api.notifications.conversations.NotificationConversationService
import io.element.android.libraries.ui.common.nodes.EmptyState
import io.element.android.libraries.ui.common.nodes.emptyNode
import io.element.android.libraries.ui.strings.CommonStrings
import io.element.android.services.analytics.api.AnalyticsLongRunningTransaction
import io.element.android.services.analytics.api.AnalyticsService
import io.element.android.services.analytics.api.watchers.AnalyticsRoomListStateWatcher
import io.element.android.services.appnavstate.api.AppNavigationStateService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.parcelize.Parcelize
import timber.log.Timber
import java.util.Optional
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import im.vector.app.features.analytics.plan.JoinedRoom as JoinedRoomAnalyticsEvent

// The maximum number of room nodes that should be kept in the backstack at the same time.
// Having 5 rooms in the backstack seems reasonable and shouldn't grow the saved state size too much.
private const val MAX_ROOM_NODE_COUNT = 5

@ContributesNode(SessionScope::class)
@AssistedInject
class LoggedInFlowNode(
    @Assisted buildContext: BuildContext,
    @Assisted plugins: List<Plugin>,
    private val homeEntryPoint: HomeEntryPoint,
    private val preferencesEntryPoint: PreferencesEntryPoint,
    private val startChatEntryPoint: StartChatEntryPoint,
    private val appNavigationStateService: AppNavigationStateService,
    private val secureBackupEntryPoint: SecureBackupEntryPoint,
    private val secureBackupRecoveryKeyEntryPoint: SecureBackupRecoveryKeyEntryPoint,
    private val userProfileEntryPoint: UserProfileEntryPoint,
    private val ftueEntryPoint: FtueEntryPoint,
    private val linkNewDeviceEntryPoint: LinkNewDeviceEntryPoint,
    @SessionCoroutineScope
    private val sessionCoroutineScope: CoroutineScope,
    private val ftueService: FtueService,
    private val roomDirectoryEntryPoint: RoomDirectoryEntryPoint,
    private val socialEntryPoint: io.element.android.features.social.api.SocialEntryPoint, // Haven
    private val socialPermalinkResolver: io.element.android.features.social.api.SocialPermalinkResolver, // Haven
    private val widgetsEntryPoint: io.element.android.features.widgets.api.WidgetsEntryPoint, // Haven
    private val directRoomsFixer: io.element.android.features.widgets.api.DirectRoomsFixer, // Haven
    private val matrixClient: MatrixClient,
    private val sendingQueue: SendQueues,
    private val nativeCallHost: NativeCallHost,
    private val incomingVerificationEntryPoint: IncomingVerificationEntryPoint,
    private val mediaPreviewConfigMigration: MediaPreviewConfigMigration,
    private val sessionEnterpriseService: SessionEnterpriseService,
    private val networkMonitor: NetworkMonitor,
    private val notificationConversationService: NotificationConversationService,
    private val syncService: SyncService,
    private val enterpriseService: EnterpriseService,
    private val appPreferencesStore: AppPreferencesStore,
    private val featureFlagService: FeatureFlagService,
    private val buildMeta: BuildMeta,
    snackbarDispatcher: SnackbarDispatcher,
    private val analyticsService: AnalyticsService,
    private val analyticsRoomListStateWatcher: AnalyticsRoomListStateWatcher,
    private val createRoomEntryPoint: CreateRoomEntryPoint,
    private val activeLiveLocationShareManager: ActiveLiveLocationShareManager,
    private val locationService: LocationService,
    loggedInEventProcessorFactory: LoggedInEventProcessor.Factory,
    // Haven: MSC4589 formatted display names
    private val formattedDisplayNames: io.element.android.libraries.matrix.ui.formattedname.FormattedDisplayNames,
    // Haven: users' handles on other networks (MSC4607, MSC4503)
    private val externalHandleStore: io.element.android.libraries.matrix.ui.externalhandle.ExternalHandleStore,
    private val havenNotificationsStore: io.element.android.libraries.matrix.ui.notifications.HavenNotificationsStore, // Haven
    // Haven: user and member pages' View Profile button
    socialProfileLinks: io.element.android.features.social.api.SocialProfileLinks,
    private val socialBanners: io.element.android.features.social.api.SocialBanners, // Haven
    // Haven: the emoji and sticker pickers' settings button
    private val emojiSettingsOpener: io.element.android.libraries.emoji.api.picker.EmojiSettingsOpener,
) : BaseFlowNode<LoggedInFlowNode.NavTarget>(
    backstack = BackStack(
        initialElement = NavTarget.Placeholder,
        savedStateMap = buildContext.savedStateMap,
    ),
    permanentNavModel = PermanentNavModel(
        navTargets = setOf(NavTarget.LoggedInPermanent),
        savedStateMap = buildContext.savedStateMap,
    ),
    buildContext = buildContext,
    plugins = plugins
) {
    interface Callback : Plugin {
        fun navigateToBugReport()
        fun navigateToAddAccount()
        fun navigateToSession(sessionId: SessionId)
    }

    private val callback: Callback = callback()
    private val loggedInFlowProcessor = loggedInEventProcessorFactory.create(snackbarDispatcher)

    /**
     * Display the incoming verification request, the app is expected to be in foreground.
     */
    fun onIncomingVerificationRequest(verificationRequest: VerificationRequest.Incoming) {
        lifecycleScope.launch {
            // Wait for the RoomList UI to be ready so the incoming verification screen can be displayed on top of it
            // Otherwise, the RoomList UI may be incorrectly displayed on top
            withTimeout(5.seconds) {
                backstack.elements.first { elements ->
                    elements.any { it.key.navTarget == NavTarget.Home }
                }
            }

            backstack.singleTop(NavTarget.IncomingVerificationRequest(verificationRequest))
        }
    }

    /** Haven: see NotificationConversationService.onRoomsUpdated. */
    @OptIn(kotlinx.coroutines.FlowPreview::class)
    private suspend fun updateConversationShortcuts() {
        matrixClient.roomListService.allRooms.summaries
            .map { rooms ->
                rooms.filter { it.info.currentUserMembership == io.element.android.libraries.matrix.api.room.CurrentUserMembership.JOINED }
                    .map { room ->
                        io.element.android.libraries.push.api.notifications.conversations.ConversationShortcutRoom(
                            roomId = room.roomId,
                            name = room.info.name,
                            isDirect = room.info.isDm,
                            // As when sending a message: a direct chat without a picture shows the other person's
                            avatarUrl = room.info.avatarUrl ?: room.info.heroes.singleOrNull()?.avatarUrl?.takeIf { room.info.isDm },
                        )
                    }
            }
            .distinctUntilChanged()
            .debounce(5_000)
            .collect { rooms -> notificationConversationService.onRoomsUpdated(matrixClient.sessionId, rooms) }
    }

    override fun onBuilt() {
        super.onBuilt()
        lifecycleScope.launch {
            sessionEnterpriseService.init()
            activeLiveLocationShareManager.setup()
        }
        // Haven: a widget's software.haven.create_profile opens Social's Create Profile, over the widget
        io.element.android.features.social.api.HavenCreateProfileRequests.requested
            .onEach { sessionId -> if (sessionId == matrixClient.sessionId) backstack.push(NavTarget.Social(createProfile = true)) }
            .launchIn(lifecycleScope)
        lifecycle.subscribe(
            onCreate = {
                analyticsRoomListStateWatcher.start()
                appNavigationStateService.onNavigateToSession(id, matrixClient.sessionId)
                loggedInFlowProcessor.observeEvents(sessionCoroutineScope)
                mediaPreviewConfigMigration()
                // Haven: rooms joined from a direct chat invite, such as the bridges' Notifications rooms, listed as direct chats
                sessionCoroutineScope.launch { directRoomsFixer.run() }
                // Haven: share sheet shortcuts follow their room's name and picture
                sessionCoroutineScope.launch { updateConversationShortcuts() }
                sessionCoroutineScope.launch {
                    // Wait for the network to be connected before pre-fetching the max file upload size
                    networkMonitor.connectivity.first { networkStatus -> networkStatus == NetworkStatus.Connected }
                    matrixClient.getMaxFileUploadSize()
                }

                analyticsService.startLongRunningTransaction(AnalyticsLongRunningTransaction.FirstRoomsDisplayed)

                ftueService.state
                    .onEach { ftueState ->
                        when (ftueState) {
                            is FtueState.Unknown -> Unit // Nothing to do
                            is FtueState.Incomplete -> backstack.safeRoot(NavTarget.Ftue)
                            is FtueState.Complete -> backstack.safeRoot(NavTarget.Home)
                        }
                    }
                    .launchIn(lifecycleScope)
                // Haven: from wherever a picker is shown
                emojiSettingsOpener.requests
                    .onEach { backstack.push(NavTarget.Settings(PreferencesEntryPoint.InitialTarget.EmojiAndStickers)) }
                    .launchIn(lifecycleScope)
            },
            onResume = {
                lifecycleScope.launch {
                    val availableRoomIds = matrixClient.getJoinedRoomIds().getOrNull() ?: return@launch
                    notificationConversationService.onAvailableRoomsChanged(sessionId = matrixClient.sessionId, roomIds = availableRoomIds)
                }
            },
            onDestroy = {
                appNavigationStateService.onLeavingSession(id)
                loggedInFlowProcessor.stopObserving()
                analyticsRoomListStateWatcher.stop()
            }
        )
        setupSendingQueue()
    }

    private fun setupSendingQueue() {
        sendingQueue.launchIn(lifecycleScope)
    }

    sealed interface NavTarget : Parcelable {
        @Parcelize
        data object Placeholder : NavTarget

        @Parcelize
        data object LoggedInPermanent : NavTarget

        @Parcelize
        data object Home : NavTarget

        @Parcelize
        data class Room(
            val roomIdOrAlias: RoomIdOrAlias,
            val serverNames: List<String> = emptyList(),
            val trigger: JoinedRoomAnalyticsEvent.Trigger? = null,
            val roomDescription: RoomDescription? = null,
            val initialElement: RoomNavigationTarget = RoomNavigationTarget.Root(),
            val targetId: UUID = UUID.randomUUID(),
        ) : NavTarget

        @Parcelize
        data class UserProfile(
            val userId: UserId,
        ) : NavTarget

        @Parcelize
        data class Settings(
            val initialElement: PreferencesEntryPoint.InitialTarget = PreferencesEntryPoint.InitialTarget.Root
        ) : NavTarget

        @Parcelize
        data object CreateRoom : NavTarget

        @Parcelize
        data object CreateSpace : NavTarget

        @Parcelize
        data class SecureBackup(
            val initialElement: SecureBackupEntryPoint.InitialTarget = SecureBackupEntryPoint.InitialTarget.Root
        ) : NavTarget

        @Parcelize
        data object SetUpRecovery : NavTarget

        @Parcelize
        data object Ftue : NavTarget

        @Parcelize
        data object LinkNewDevice : NavTarget

        @Parcelize
        data object RoomDirectory : NavTarget

        // Haven: the Social app, at its home or (from a matrix.to link) at a profile/group page or post
        @Parcelize
        data class Social(
            val initialTarget: io.element.android.features.social.api.SocialEntryPoint.InitialTarget? = null,
            // At Create Profile, for a widget's software.haven.create_profile
            val createProfile: Boolean = false,
        ) : NavTarget

        // Haven: a widget or game in Apps
        @Parcelize
        data class HavenApp(val appId: String, val isGame: Boolean) : NavTarget

        // Haven: a room's widget
        @Parcelize
        data class RoomWidget(val roomId: RoomId, val widgetId: String) : NavTarget

        @Parcelize
        data class IncomingVerificationRequest(val data: VerificationRequest.Incoming) : NavTarget
    }

    override fun resolve(navTarget: NavTarget, buildContext: BuildContext): Node {
        return when (navTarget) {
            // Rendered while the FtueState is Unknown. Render a loading state rather than nothing at all,
            // since there is no guarantee that this state will be left.
            NavTarget.Placeholder -> emptyNode(buildContext, state = EmptyState(delayBeforeShowingContent = 500.milliseconds))
            NavTarget.LoggedInPermanent -> {
                val callback = object : LoggedInNode.Callback {
                    override fun navigateToNotificationTroubleshoot() {
                        backstack.push(NavTarget.Settings(PreferencesEntryPoint.InitialTarget.NotificationTroubleshoot))
                    }
                }
                createNode<LoggedInNode>(buildContext, listOf(callback))
            }
            NavTarget.Home -> {
                val callback = object : HomeEntryPoint.Callback {
                    override fun navigateToRoom(roomId: RoomId, eventId: EventId?, joinedRoom: JoinedRoom?) {
                        lifecycleScope.launch {
                            attachRoom(
                                roomIdOrAlias = roomId.toRoomIdOrAlias(),
                                initialElement = RoomNavigationTarget.Root(joinedRoom = joinedRoom, eventId = eventId),
                                clearBackstack = false,
                            )
                        }
                    }

                    override fun navigateToSettings() {
                        backstack.push(NavTarget.Settings())
                    }

                    override fun navigateToCreateRoom() {
                        backstack.push(NavTarget.CreateRoom)
                    }

                    override fun navigateToCreateSpace() {
                        backstack.push(NavTarget.CreateSpace)
                    }

                    override fun navigateToSetUpRecovery() {
                        backstack.push(NavTarget.SetUpRecovery)
                    }

                    override fun navigateToEnterRecoveryKey() {
                        backstack.push(NavTarget.SecureBackup(initialElement = SecureBackupEntryPoint.InitialTarget.EnterRecoveryKey))
                    }

                    override fun navigateToRoomSettings(roomId: RoomId) {
                        lifecycleScope.launch {
                            attachRoom(
                                roomIdOrAlias = roomId.toRoomIdOrAlias(),
                                initialElement = RoomNavigationTarget.Details,
                                clearBackstack = false
                            )
                        }
                    }

                    override fun navigateToBugReport() {
                        callback.navigateToBugReport()
                    }

                    override fun navigateToAddAccount() {
                        callback.navigateToAddAccount()
                    }

                    override fun navigateToSession(sessionId: SessionId) {
                        callback.navigateToSession(sessionId)
                    }

                    // Haven
                    override fun navigateToHavenApp(appId: String, isGame: Boolean) {
                        when {
                            io.element.android.features.social.api.HavenApp.fromId(appId) == io.element.android.features.social.api.HavenApp.Social ->
                                backstack.push(NavTarget.Social())
                            else -> backstack.push(NavTarget.HavenApp(appId, isGame))
                        }
                    }

                    override fun navigateToHavenAppSettings(appId: String) {
                        backstack.push(NavTarget.Settings(PreferencesEntryPoint.InitialTarget.HavenAppSettings(appId)))
                    }

                    override fun navigateToNotificationEvent(roomId: RoomId, eventId: EventId) {
                        lifecycleScope.launch { openNotificationEvent(roomId, eventId) }
                    }

                    override fun socialCallback() = this@LoggedInFlowNode.socialCallback
                }
                homeEntryPoint.createNode(
                    parentNode = this,
                    buildContext = buildContext,
                    callback = callback,
                )
            }
            is NavTarget.Room -> {
                val joinedRoomCallback = object : JoinedRoomLoadedFlowNode.Callback {
                    override fun onDone() {
                        backstack.pop()
                    }

                    override fun navigateToRoom(roomId: RoomId, serverNames: List<String>, clearBackStack: Boolean) {
                        lifecycleScope.launch {
                            attachRoom(roomIdOrAlias = roomId.toRoomIdOrAlias(), serverNames = serverNames, clearBackstack = clearBackStack)
                        }
                    }

                    override fun handlePermalinkClick(data: PermalinkData, pushToBackstack: Boolean) {
                        when (data) {
                            is PermalinkData.UserLink -> {
                                // Should not happen (handled by MessagesNode)
                                Timber.e("User link clicked: ${data.userId}.")
                            }
                            is PermalinkData.RoomLink -> lifecycleScope.launch {
                                // Haven: a profile or group room (or a post in one) opens in Social, like Haven Desktop
                                val social = socialTargetOf(data)
                                if (social != null) {
                                    if (pushToBackstack) backstack.push(social) else backstack.replace(social)
                                } else if (pushToBackstack) {
                                    attachRoom(
                                        roomIdOrAlias = data.roomIdOrAlias,
                                        serverNames = data.viaParameters,
                                        trigger = JoinedRoomAnalyticsEvent.Trigger.Timeline,
                                        initialElement = RoomNavigationTarget.Root(data.eventId),
                                        clearBackstack = false
                                    )
                                } else {
                                    backstack.replace(
                                        NavTarget.Room(
                                            roomIdOrAlias = data.roomIdOrAlias,
                                            serverNames = data.viaParameters,
                                            trigger = JoinedRoomAnalyticsEvent.Trigger.Timeline,
                                            initialElement = RoomNavigationTarget.Root(data.eventId),
                                        )
                                    )
                                }
                            }
                            is PermalinkData.FallbackLink,
                            is PermalinkData.RoomEmailInviteLink -> {
                                // Should not happen (handled by MessagesNode)
                            }
                        }
                    }

                    override fun navigateToGlobalNotificationSettings() {
                        backstack.push(NavTarget.Settings(PreferencesEntryPoint.InitialTarget.NotificationSettings))
                    }

                    override fun navigateToDeveloperSettings() {
                        backstack.push(NavTarget.Settings(PreferencesEntryPoint.InitialTarget.DeveloperSettings))
                    }
                }
                val inputs = RoomFlowNode.Inputs(
                    roomIdOrAlias = navTarget.roomIdOrAlias,
                    roomDescription = Optional.ofNullable(navTarget.roomDescription),
                    serverNames = navTarget.serverNames,
                    trigger = Optional.ofNullable(navTarget.trigger),
                    initialElement = navTarget.initialElement
                )
                createNode<RoomFlowNode>(buildContext, plugins = listOf(inputs, joinedRoomCallback))
            }
            is NavTarget.UserProfile -> {
                val callback = object : UserProfileEntryPoint.Callback {
                    override fun navigateToRoom(roomId: RoomId) {
                        lifecycleScope.launch {
                            attachRoom(roomIdOrAlias = roomId.toRoomIdOrAlias(), clearBackstack = false)
                        }
                    }
                }
                userProfileEntryPoint.createNode(
                    parentNode = this,
                    buildContext = buildContext,
                    params = UserProfileEntryPoint.Params(userId = navTarget.userId),
                    callback = callback,
                )
            }
            is NavTarget.Settings -> {
                val callback = object : PreferencesEntryPoint.Callback {
                    override fun navigateToAddAccount() {
                        callback.navigateToAddAccount()
                    }

                    override fun navigateToSession(sessionId: SessionId) {
                        callback.navigateToSession(sessionId)
                    }

                    override fun navigateToLinkNewDevice() {
                        backstack.push(NavTarget.LinkNewDevice)
                    }

                    override fun navigateToBugReport() {
                        callback.navigateToBugReport()
                    }

                    override fun navigateToSecureBackup() {
                        backstack.push(NavTarget.SecureBackup())
                    }

                    override fun navigateToRoomNotificationSettings(roomId: RoomId) {
                        lifecycleScope.launch {
                            attachRoom(
                                roomIdOrAlias = roomId.toRoomIdOrAlias(),
                                initialElement = RoomNavigationTarget.NotificationSettings,
                            )
                        }
                    }

                    override fun navigateToEvent(roomId: RoomId, eventId: EventId) {
                        lifecycleScope.launch {
                            attachRoom(
                                roomIdOrAlias = roomId.toRoomIdOrAlias(),
                                initialElement = RoomNavigationTarget.Root(eventId),
                                clearBackstack = false
                            )
                        }
                    }
                }
                val inputs = PreferencesEntryPoint.Params(navTarget.initialElement)
                preferencesEntryPoint.createNode(
                    parentNode = this,
                    buildContext = buildContext,
                    params = inputs,
                    callback = callback,
                )
            }
            NavTarget.CreateRoom -> {
                val callback = object : StartChatEntryPoint.Callback {
                    override fun onRoomCreated(roomIdOrAlias: RoomIdOrAlias, serverNames: List<String>) {
                        backstack.replace(NavTarget.Room(roomIdOrAlias = roomIdOrAlias, serverNames = serverNames))
                    }

                    override fun navigateToRoomDirectory() {
                        backstack.push(NavTarget.RoomDirectory)
                    }
                }

                startChatEntryPoint.createNode(
                    parentNode = this,
                    buildContext = buildContext,
                    callback = callback,
                )
            }
            is NavTarget.CreateSpace -> {
                val callback = object : CreateRoomEntryPoint.Callback {
                    override fun onRoomCreated(roomId: RoomId) {
                        lifecycleScope.launch {
                            attachRoom(
                                roomIdOrAlias = roomId.toRoomIdOrAlias(),
                                serverNames = emptyList(),
                                clearBackstack = false,
                            )
                        }
                    }
                }
                createRoomEntryPoint
                    .builder(parentNode = this, buildContext = buildContext, callback = callback)
                    .setIsSpace(true)
                    .build()
            }
            is NavTarget.SecureBackup -> {
                secureBackupEntryPoint.createNode(
                    parentNode = this,
                    buildContext = buildContext,
                    params = SecureBackupEntryPoint.Params(initialElement = navTarget.initialElement),
                    callback = object : SecureBackupEntryPoint.Callback {
                        override fun onDone() {
                            backstack.pop()
                        }

                        // The session is already verified here, so signing out is never offered.
                        override fun onSignOut() = Unit
                    },
                )
            }
            NavTarget.SetUpRecovery -> {
                secureBackupRecoveryKeyEntryPoint.createNode(
                    parentNode = this,
                    buildContext = buildContext,
                    inputs = SecureBackupRecoveryKeyEntryPoint.Inputs(
                        mode = SecureBackupRecoveryKeyEntryPoint.Mode.Generate(isReplacingExistingKey = false),
                        doneButtonText = CommonStrings.action_done,
                    ),
                    callback = object : SecureBackupRecoveryKeyEntryPoint.Callback {
                        override fun onDone() {
                            backstack.pop()
                        }
                    },
                )
            }
            NavTarget.Ftue -> {
                ftueEntryPoint.createNode(this, buildContext)
            }
            NavTarget.LinkNewDevice -> {
                val callback = object : LinkNewDeviceEntryPoint.Callback {
                    override fun onDone() {
                        backstack.pop()
                    }
                }
                linkNewDeviceEntryPoint.createNode(this, buildContext, callback)
            }
            is NavTarget.HavenApp,
            is NavTarget.RoomWidget -> {
                val widgetsCallback = object : io.element.android.features.widgets.api.WidgetsEntryPoint.Callback {
                    override fun onDone() {
                        backstack.pop()
                    }

                    override fun navigateToRoom(roomId: RoomId, eventId: EventId?) {
                        backstack.push(NavTarget.Room(roomId.toRoomIdOrAlias(), initialElement = RoomNavigationTarget.Root(eventId)))
                    }

                    override fun openWidget(roomId: RoomId, widgetId: String) {
                        backstack.push(NavTarget.RoomWidget(roomId, widgetId))
                    }

                    // Haven: like a link tapped in a message, with profile/group rooms (or posts in them) in Social, like
                    // Haven Desktop. Over the widget, so Back goes back to it.
                    override fun openPermalink(link: PermalinkData, url: String) {
                        lifecycleScope.launch {
                            when (link) {
                                is PermalinkData.RoomLink -> backstack.push(
                                    socialTargetOf(link) ?: NavTarget.Room(
                                        roomIdOrAlias = link.roomIdOrAlias,
                                        serverNames = link.viaParameters,
                                        trigger = im.vector.app.features.analytics.plan.JoinedRoom.Trigger.MobilePermalink,
                                        initialElement = RoomNavigationTarget.Root(eventId = link.threadId?.asEventId() ?: link.eventId),
                                    )
                                )
                                is PermalinkData.UserLink -> backstack.push(NavTarget.UserProfile(userId = link.userId))
                                else -> Unit
                            }
                        }
                    }
                }
                when (navTarget) {
                    is NavTarget.HavenApp -> widgetsEntryPoint.createAppNode(this, buildContext, navTarget.appId, navTarget.isGame, widgetsCallback)
                    is NavTarget.RoomWidget -> widgetsEntryPoint.createWidgetNode(this, buildContext, navTarget.roomId, navTarget.widgetId, widgetsCallback)
                    else -> error("Not a widget or game")
                }
            }
            is NavTarget.Social -> {
                socialEntryPoint.createNode(
                    parentNode = this,
                    buildContext = buildContext,
                    initialTarget = navTarget.initialTarget,
                    createProfile = navTarget.createProfile,
                    callback = socialCallback,
                )
            }
            NavTarget.RoomDirectory -> {
                roomDirectoryEntryPoint.createNode(
                    parentNode = this,
                    buildContext = buildContext,
                    callback = object : RoomDirectoryEntryPoint.Callback {
                        override fun navigateToRoom(roomDescription: RoomDescription) {
                            lifecycleScope.launch {
                                attachRoom(
                                    roomIdOrAlias = roomDescription.roomId.toRoomIdOrAlias(),
                                    roomDescription = roomDescription,
                                    trigger = JoinedRoomAnalyticsEvent.Trigger.RoomDirectory,
                                )
                            }
                        }
                    },
                )
            }
            is NavTarget.IncomingVerificationRequest -> {
                incomingVerificationEntryPoint.createNode(
                    parentNode = this,
                    buildContext = buildContext,
                    params = IncomingVerificationEntryPoint.Params(navTarget.data),
                    callback = object : IncomingVerificationEntryPoint.Callback {
                        override fun onDone() {
                            backstack.pop()
                        }
                    },
                )
            }
        }
    }

    /**
     * Wait for the home screen to be attached, i.e. for the FTUE to be complete.
     */
    internal suspend fun waitForHome() {
        waitForNavTargetAttached { navTarget ->
            navTarget is NavTarget.Home
        }
    }

    /** Haven: what Social leaves to the app (room settings, members, timeline, chat, user pages). */
    private val socialCallback = object : io.element.android.features.social.api.SocialEntryPoint.Callback {
        override fun navigateToRoomDetails(roomId: RoomId) {
            backstack.push(NavTarget.Room(roomId.toRoomIdOrAlias(), initialElement = RoomNavigationTarget.Details))
        }

        override fun navigateToRoomMembers(roomId: RoomId) {
            backstack.push(NavTarget.Room(roomId.toRoomIdOrAlias(), initialElement = RoomNavigationTarget.MemberList))
        }

        override fun navigateToRoom(roomId: RoomId) {
            backstack.push(NavTarget.Room(roomId.toRoomIdOrAlias()))
        }

        override fun navigateToRoomChat(roomId: RoomId) {
            backstack.push(NavTarget.Room(roomId.toRoomIdOrAlias(), initialElement = RoomNavigationTarget.Root(socialChat = true)))
        }

        override fun navigateToUser(userId: UserId) {
            backstack.push(NavTarget.UserProfile(userId))
        }

        override fun navigateToRoomEvent(roomId: RoomId, eventId: EventId) {
            backstack.push(NavTarget.Room(roomId.toRoomIdOrAlias(), initialElement = RoomNavigationTarget.Root(eventId = eventId)))
        }
    }

    /** Haven: opens Social at a user's profile, from the View Profile button of user and member pages. */
    private val socialProfileOpener = io.element.android.features.social.api.SocialProfileOpener(socialProfileLinks) { target ->
        backstack.push(NavTarget.Social(target))
    }

    /**
     * Haven: opens an event picked from Notifications. In a profile or group room, it opens in Social at that post, like
     * Haven Desktop's notifications panel; any other room opens at the event.
     */
    private suspend fun openNotificationEvent(roomId: RoomId, eventId: EventId) {
        val socialRoomId = socialPermalinkResolver.socialRoomId(roomId.toRoomIdOrAlias(), emptyList())
        if (socialRoomId != null) {
            backstack.push(
                NavTarget.Social(io.element.android.features.social.api.SocialEntryPoint.InitialTarget(roomId = socialRoomId, eventId = eventId.value, via = emptyList()))
            )
        } else {
            attachRoom(roomIdOrAlias = roomId.toRoomIdOrAlias(), initialElement = RoomNavigationTarget.Root(eventId = eventId), clearBackstack = false)
        }
    }

    /** Haven: Social at the link's profile/group page or post, when the link points into Social; else null. */
    private suspend fun socialTargetOf(link: PermalinkData.RoomLink): NavTarget.Social? {
        val roomId = socialPermalinkResolver.socialRoomId(link.roomIdOrAlias, link.viaParameters) ?: return null
        return NavTarget.Social(
            io.element.android.features.social.api.SocialEntryPoint.InitialTarget(
                roomId = roomId,
                eventId = link.eventId?.value,
                via = link.viaParameters,
            )
        )
    }

    /**
     * Haven: opens a link from outside the app (or from Social) in Social when it points to a profile or group room, or a
     * post in one, like Haven Desktop. Returns false (nothing done) for any other room.
     */
    suspend fun attachSocialPermalink(link: PermalinkData.RoomLink): Boolean {
        waitForNavTargetAttached { navTarget -> navTarget is NavTarget.Home }
        val social = socialTargetOf(link) ?: return false
        backstack.accept(AttachRoomOperation(social, clearBackstack = true))
        return true
    }

    suspend fun attachRoom(
        roomIdOrAlias: RoomIdOrAlias,
        serverNames: List<String> = emptyList(),
        trigger: JoinedRoomAnalyticsEvent.Trigger? = null,
        roomDescription: RoomDescription? = null,
        initialElement: RoomNavigationTarget = RoomNavigationTarget.Root(),
        clearBackstack: Boolean = false,
    ): RoomFlowNode {
        waitForNavTargetAttached { navTarget ->
            navTarget is NavTarget.Home
        }
        attachChild<RoomFlowNode> {
            val roomNavTarget = NavTarget.Room(
                roomIdOrAlias = roomIdOrAlias,
                serverNames = serverNames,
                roomDescription = roomDescription,
                trigger = trigger,
                initialElement = initialElement,
            )
            backstack.accept(AttachRoomOperation(roomNavTarget, clearBackstack))
        }

        // If we don't do this check, we might be returning while a previous node with the same type is still displayed
        // This means we may attach some new nodes to that one, which will be quickly replaced by the one instantiated above
        return waitForChildAttached<RoomFlowNode, NavTarget> {
            it is NavTarget.Room &&
                it.roomIdOrAlias == roomIdOrAlias &&
                it.initialElement == initialElement
        }
    }

    suspend fun attachUser(userId: UserId) {
        waitForNavTargetAttached { navTarget ->
            navTarget is NavTarget.Home
        }
        attachChild<Node> {
            backstack.push(
                NavTarget.UserProfile(
                    userId = userId,
                )
            )
        }
    }

    @Composable
    override fun View(modifier: Modifier) {
        val colors by remember {
            enterpriseService.semanticColorsFlow(sessionId = matrixClient.sessionId)
        }.collectAsState(SemanticColorsLightDark.default)

        val mapTilerConfig by locationService.mapTilerConfig.collectAsState()

        ElementThemeApp(
            appPreferencesStore = appPreferencesStore,
            featureFlagService = featureFlagService,
            compoundLight = colors.light,
            compoundDark = colors.dark,
            buildMeta = buildMeta,
        ) {
            CompositionLocalProvider(
                LocalMapTilerConfig provides mapTilerConfig,
                io.element.android.libraries.matrix.ui.formattedname.LocalFormattedDisplayNames provides formattedDisplayNames, // Haven
                io.element.android.libraries.matrix.ui.externalhandle.LocalExternalHandleStore provides externalHandleStore, // Haven
                io.element.android.libraries.matrix.ui.notifications.LocalHavenNotificationsStore provides havenNotificationsStore, // Haven
                io.element.android.features.social.api.LocalSocialProfileOpener provides socialProfileOpener, // Haven
                io.element.android.features.social.api.LocalSocialBanners provides socialBanners, // Haven
            ) {
                val isOnline by syncService.isOnline.collectAsState()
                // Outside the connectivity indicator so the two strips stack rather than fight: an
                // offline banner during a call belongs under the call bar, not over it.
                nativeCallHost.Render(modifier = modifier) { callContentModifier ->
                    ConnectivityIndicatorContainer(
                        isOnline = isOnline,
                        modifier = callContentModifier,
                    ) { contentModifier ->
                        Box(modifier = contentModifier) {
                            val ftueState by ftueService.state.collectAsState()
                            BackstackView(transitionHandler = rememberLoggedInFlowTransitionHandler(backstack))
                            if (ftueState is FtueState.Complete) {
                                PermanentChild(permanentNavModel = permanentNavModel, navTarget = NavTarget.LoggedInPermanent)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Parcelize
private class AttachRoomOperation(
    // Haven: also Social at a linked page or post (only ever with clearBackstack)
    val roomTarget: LoggedInFlowNode.NavTarget,
    val clearBackstack: Boolean,
) : BackStackOperation<LoggedInFlowNode.NavTarget> {
    /**
     * Returns a list containing last [count] elements that match [predicate] while preserving other elements.
     */
    private fun <T> List<T>.keepingLast(count: Int, predicate: (T) -> Boolean): List<T> {
        val matchingIndices = indices.filter { predicate(this[it]) }
        val indicesToRemove = matchingIndices.dropLast(count).toSet()
        return filterIndexed { index, _ -> index !in indicesToRemove }
    }

    override fun isApplicable(elements: NavElements<LoggedInFlowNode.NavTarget, BackStack.State>) = true

    override fun invoke(elements: BackStackElements<LoggedInFlowNode.NavTarget>): BackStackElements<LoggedInFlowNode.NavTarget> {
        return if (clearBackstack) {
            // Makes sure the room list target is alone in the backstack and stashed
            elements.mapNotNull { element ->
                if (element.key.navTarget == LoggedInFlowNode.NavTarget.Home) {
                    element.transitionTo(STASHED, this)
                } else {
                    null
                }
            } + BackStackElement(
                key = NavKey(roomTarget),
                fromState = CREATED,
                targetState = ACTIVE,
                operation = this
            )
        } else {
            val existingRoomElement = elements.find {
                val roomNavTarget = it.key.navTarget as? LoggedInFlowNode.NavTarget.Room
                val target = roomTarget as? LoggedInFlowNode.NavTarget.Room
                target != null && roomNavTarget?.roomIdOrAlias == target.roomIdOrAlias
            }

            // Make sure the backstack of rooms can't grow indefinitely when opening permalinks.
            val roomElementCount = elements.count { it.key.navTarget is LoggedInFlowNode.NavTarget.Room }

            Timber.d("Current room nodes: $roomElementCount/$MAX_ROOM_NODE_COUNT")
            // Crate a new list keeping all the elements, but for Room ones just keep the last MAX_ROOM_NODE_COUNT
            val currentElements = elements.keepingLast(MAX_ROOM_NODE_COUNT) { element ->
                element.key.navTarget is LoggedInFlowNode.NavTarget.Room
            }

            // If the room already existed, remove it from the stack and add a new node at the end
            if (existingRoomElement != null) {
                currentElements.mapNotNull { element ->
                    if (element == existingRoomElement) {
                        null
                    } else {
                        element.transitionTo(STASHED, this)
                    }
                } + // Always create a new element, otherwise we wouldn't be navigating to the target event id or child node
                    BackStackElement(
                        key = NavKey(roomTarget),
                        fromState = CREATED,
                        targetState = ACTIVE,
                        operation = this
                    )
            } else {
                // Otherwise, just push the new node to the end of the backstack
                Push<LoggedInFlowNode.NavTarget>(roomTarget).invoke(currentElements)
            }
        }
    }
}
