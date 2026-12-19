/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Message
import android.os.Parcelable
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.bumble.appyx.core.modality.BuildContext
import com.bumble.appyx.core.node.Node
import com.bumble.appyx.core.plugin.Plugin
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedInject
import io.element.android.annotations.ContributesNode
import io.element.android.compound.theme.ElementTheme
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.features.social.api.AppChoice
import io.element.android.features.social.api.AppSettings
import io.element.android.features.social.api.HavenAppItem
import io.element.android.features.social.api.HavenAppPrompts
import io.element.android.features.social.api.HavenAppPromptsHost
import io.element.android.features.social.api.HavenAppRemovalDialogs
import io.element.android.features.social.api.HavenAppsService
import io.element.android.features.social.api.WidgetApp
import io.element.android.features.social.api.bundledSiteHost
import io.element.android.features.social.api.findFor
import io.element.android.features.social.api.rememberHavenAppPrompts
import io.element.android.features.social.api.rememberHavenAppRemoval
import io.element.android.features.social.api.roomIdWith
import io.element.android.features.social.api.widgetNeedsRoom
import io.element.android.features.social.api.widgetOrigin
import io.element.android.features.widgets.api.AppPopouts
import io.element.android.features.widgets.api.PopoutHost
import io.element.android.features.widgets.api.PopoutTarget
import io.element.android.features.widgets.api.WidgetsEntryPoint
import io.element.android.features.widgets.impl.apps.WidgetBack
import io.element.android.features.widgets.impl.apps.AppPermissionMemory
import io.element.android.features.widgets.impl.apps.BundledSite
import io.element.android.features.widgets.impl.apps.BundledSiteStorage
import io.element.android.features.widgets.impl.apps.HavenHttp
import io.element.android.features.widgets.impl.apps.OpenApps
import io.element.android.features.widgets.impl.apps.OpenElsewhere
import io.element.android.features.widgets.impl.apps.PopoutFrame
import io.element.android.features.widgets.impl.apps.RoomlessWidgetDriver
import io.element.android.features.widgets.impl.apps.SharedMemory
import io.element.android.features.widgets.impl.apps.WIDGET_HOST_PAGE_URL
import io.element.android.features.widgets.impl.apps.WidgetAppStatus
import io.element.android.features.widgets.impl.apps.WidgetManager
import io.element.android.features.widgets.impl.apps.WidgetRoomSheet
import io.element.android.features.widgets.impl.apps.WidgetUpdate
import io.element.android.features.widgets.impl.apps.WidgetUploads
import io.element.android.features.widgets.impl.apps.WidgetWebViewClient
import io.element.android.features.widgets.impl.apps.letterTaskIcon
import io.element.android.features.widgets.impl.apps.openWindowOutside
import io.element.android.features.widgets.impl.apps.rememberWidgetFileChooser
import io.element.android.features.widgets.impl.apps.WidgetMicrophone
import io.element.android.features.widgets.impl.apps.rememberWidgetMicrophone
import io.element.android.features.widgets.impl.apps.taskIcon
import io.element.android.features.widgets.impl.worldrelay.RelayQuestionHost
import io.element.android.features.widgets.impl.worldrelay.RelayQuestions
import io.element.android.features.widgets.impl.worldrelay.WorldRelayBridge
import io.element.android.features.widgets.impl.worldrelay.WorldRelays
import io.element.android.libraries.architecture.NodeInputs
import io.element.android.libraries.architecture.callback
import io.element.android.libraries.architecture.inputs
import io.element.android.libraries.designsystem.components.button.BackButton
import io.element.android.libraries.designsystem.theme.components.Button
import io.element.android.libraries.designsystem.theme.components.ButtonSize
import io.element.android.libraries.designsystem.theme.components.CircularProgressIndicator
import io.element.android.libraries.designsystem.theme.components.DropdownMenu
import io.element.android.libraries.designsystem.theme.components.DropdownMenuItem
import io.element.android.libraries.designsystem.theme.components.Icon
import io.element.android.libraries.designsystem.theme.components.IconButton
import io.element.android.libraries.designsystem.theme.components.OutlinedButton
import io.element.android.libraries.designsystem.theme.components.Scaffold
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.designsystem.theme.components.TopAppBar
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.permalink.PermalinkParser
import io.element.android.libraries.matrix.api.permalink.PermalinkData
import io.element.android.libraries.matrix.api.media.MediaSource
import io.element.android.libraries.matrix.api.room.JoinedRoom
import io.element.android.libraries.matrix.api.widget.MatrixWidgetDriver
import io.element.android.libraries.matrix.api.widget.MatrixWidgetSettings
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.parcelize.Parcelize
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber

/** A widget, as it's run: a room's, or an app's. */
private class WidgetToRun(
    val widgetId: String,
    val name: String,
    val url: String,
    val data: JSONObject,
    val waitForIframeLoad: Boolean,
    /** The origin that may use shared memory, and the one that may ask for the microphone, for a bundled app's site. */
    val sharedMemoryOrigin: String? = null,
    val microphoneOrigin: String? = null,
    /** The app it is, for what the user told it to remember. */
    val appId: String? = null,
    /** The app that may act as the user in worlds, and its site. */
    val relayAppId: String? = null,
    val relayOrigin: String? = null,
    /** A bundled widget's site in the app. */
    val bundledSite: BundledSite? = null,
    /**
     * For a bundled bridge widget: its bot's localpart, such as "fediverse", for its Create Profile window. It names the rooms
     * it's about itself, so it always runs without one: the SDK's driver would only let it use the one it's in.
     */
    val bridgeBot: String? = null,
)

/** The bundled bridge widgets, by their ids in bundled.json, which are their bots' localparts too. */
private val BRIDGE_WIDGETS = setOf("fediverse", "bluesky", "nostr")

private fun RoomWidget.toRun() = WidgetToRun(widgetId, name, url, data, waitForIframeLoad)

private sealed interface WidgetLoadState {
    data object Loading : WidgetLoadState
    data object NotJoined : WidgetLoadState
    data object Removed : WidgetLoadState
    data class Unavailable(val status: WidgetAppStatus) : WidgetLoadState
    data class NeedsConsent(val widget: RoomWidget) : WidgetLoadState

    /** [room] is null for an app without one. */
    data class Ready(val widget: WidgetToRun, val room: JoinedRoom?, val driver: MatrixWidgetDriver, val url: String) : WidgetLoadState
    data class Failed(val message: String) : WidgetLoadState
}

/**
 * A widget, running through the Matrix widget API: a room's, or one of the user's Apps (like Haven Desktop's widget app
 * page), in the room the user chose for it or without one. Can be popped out into a window of its own.
 */
@ContributesNode(SessionScope::class)
@AssistedInject
class WidgetNode(
    @Assisted buildContext: BuildContext,
    @Assisted plugins: List<Plugin>,
    @ApplicationContext private val context: Context,
    private val matrixClient: MatrixClient,
    private val roomWidgets: RoomWidgets,
    private val appsService: HavenAppsService,
    private val manager: WidgetManager,
    private val http: HavenHttp,
    private val openApps: OpenApps,
    private val popouts: AppPopouts,
    private val relays: WorldRelays,
    private val permalinkParser: PermalinkParser,
    private val siteStorage: BundledSiteStorage,
    private val permissionMemory: AppPermissionMemory,
) : Node(buildContext, plugins = plugins) {
    sealed interface Inputs : NodeInputs, Parcelable {
        @Parcelize
        data class RoomWidget(val roomId: RoomId, val widgetId: String) : Inputs

        @Parcelize
        data class App(val appId: String) : Inputs
    }

    /** In a folder that's emptied at the app's start too. */
    private val uploads = WidgetUploads(File(context.cacheDir, "temp/media/widget-${UUID.randomUUID()}"))

    private val inputs = inputs<Inputs>()
    private val callback: WidgetsEntryPoint.Callback = callback()

    /** The window it's in, when it has one of its own. */
    private val popout: PopoutHost? = plugins.filterIsInstance<PopoutHost>().firstOrNull()
    private val owner = OpenApps.Owner(
        target = when (val i = inputs) {
            is Inputs.RoomWidget -> PopoutTarget.RoomWidget(i.roomId, i.widgetId)
            is Inputs.App -> PopoutTarget.App(i.appId, isGame = false)
        },
        isPopout = popout != null,
    )

    // Here rather than in the composition, which goes while another screen is over this one
    private val back = WidgetBack()

    @Composable
    override fun View(modifier: Modifier) {
        val scope = rememberCoroutineScope()
        var consentGiven by remember { mutableStateOf(false) }
        val viewContext = LocalContext.current
        val claim = openApps.claim(owner.target.key, owner)
        var menuOpen by remember { mutableStateOf(false) }
        var attempt by remember { mutableIntStateOf(0) }
        val prompts = rememberHavenAppPrompts()
        var choosingRoom by remember { mutableStateOf(false) }
        val widgetApps by appsService.widgetApps.collectAsState()
        val allSettings by appsService.appSettings.collectAsState()
        val appId = (inputs as? Inputs.App)?.appId
        val item = appId?.let { id -> widgetApps.firstOrNull { it.id == id } }
        val app = item?.app
        val roomId = app?.roomIdWith(allSettings[app.id] ?: AppSettings())
        // Removed from Apps: nothing left to show
        var hadApp by remember { mutableStateOf(false) }
        LaunchedEffect(app == null) {
            if (app != null) hadApp = true else if (appId != null && hadApp) callback.onDone()
        }
        // The app's own theme (not the system's), like Haven Desktop's $org.matrix.msc2873.client_theme.
        val clientTheme = if (ElementTheme.isLightTheme) "light" else "dark"
        // What a widget may do, asked of the user: an app's answer can be remembered for the place it runs in
        fun approveFor(appId: String?, roomId: String?): suspend (List<String>) -> Boolean = { descriptions ->
            approveCapabilities(appId, roomId, descriptions, prompts)
        }
        // A widget app running now needs a room: has the user pick one. One question at a time.
        fun askForRoom() {
            val current = app ?: return
            if (choosingRoom) return
            choosingRoom = true
            scope.launch {
                try {
                    manager.chooseRoom(current, prompts, needed = true)
                } finally {
                    choosingRoom = false
                }
            }
        }
        val state by produceState<WidgetLoadState>(WidgetLoadState.Loading, consentGiven, clientTheme, attempt, app?.contentJson, roomId, claim.isHeld) {
            value = WidgetLoadState.Loading
            if (!claim.isHeld) return@produceState
            when (val i = inputs) {
                is Inputs.RoomWidget -> {
                    val widget = roomWidgets.get(i.roomId, i.widgetId)
                    val copy = widget?.let { appsService.bundledCopyOf(it.url) }
                    value = when {
                        widget == null -> WidgetLoadState.Removed
                        // Haven's own copy: nothing is loaded from the site, so there's nothing to ask either
                        copy != null -> runWithoutRoom(appToRun(copy, null), null, clientTheme, prompts, approveFor(null, null), onRoomNeeded = {})
                        !consentGiven && !roomWidgets.isLoadAllowed(widget) -> WidgetLoadState.NeedsConsent(widget)
                        else -> runInRoom(widget.toRun(), i.roomId, clientTheme, approveFor(null, null))
                    }
                }
                is Inputs.App -> if (item != null) {
                    // One added from a room, of a page Haven has a copy of: the copy
                    val copy = if (item.isBundled) null else appsService.bundledCopyOf(item.app.url)
                    if (copy != null) {
                        value = runWithoutRoom(appToRun(copy, null), item.id, clientTheme, prompts, approveFor(item.id, null), onRoomNeeded = {})
                        return@produceState
                    }
                    val status = manager.status(item.app)
                    value = if (status is WidgetAppStatus.Available) {
                        val widget = appToRun(item, status.roomId)
                        status.roomId?.takeIf { widget.bridgeBot == null }?.let { runInRoom(widget, RoomId(it), clientTheme, approveFor(item.id, it)) }
                            ?: runWithoutRoom(
                                widget,
                                item.id,
                                clientTheme,
                                prompts,
                                approveFor(item.id, null),
                                onRoomNeeded = { scope.launch { askForRoom() } },
                            )
                    } else {
                        WidgetLoadState.Unavailable(status)
                    }
                }
            }
        }
        val ready = state as? WidgetLoadState.Ready
        DisposableEffect(ready) {
            onDispose {
                ready?.let {
                    runCatching { it.driver.close() }
                    it.room?.destroy()
                }
            }
        }
        var answered by remember { mutableIntStateOf(0) }
        val update by produceState<WidgetUpdate?>(null, app, state, answered) { value = app?.let { manager.updateToAsk(it) } }
        val widgetName = item?.name ?: when (val s = state) {
            is WidgetLoadState.Ready -> s.widget.name
            is WidgetLoadState.NeedsConsent -> s.widget.name
            else -> stringResource(R.string.widgets_widget)
        }
        val content: @Composable () -> Unit = {
            Column(Modifier.fillMaxSize()) {
                val pendingUpdate = update
                if (app != null && pendingUpdate != null) {
                    UpdateNotice(
                        app = app,
                        update = pendingUpdate,
                        onAccept = { scope.launch { manager.accept(app, pendingUpdate) } },
                        onIgnore = {
                            scope.launch {
                                manager.ignore(app, pendingUpdate)
                                answered++
                            }
                        },
                    )
                }
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    val elsewhere = claim.elsewhere
                    if (elsewhere != null) {
                        OpenElsewhere(onShow = { popouts.open(viewContext, matrixClient.sessionId, elsewhere) })
                    } else when (val s = state) {
                        WidgetLoadState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                        WidgetLoadState.NotJoined -> Message(stringResource(R.string.widgets_not_joined))
                        WidgetLoadState.Removed -> Message(stringResource(R.string.widgets_removed))
                        is WidgetLoadState.Failed -> Message(s.message)
                        is WidgetLoadState.Unavailable -> if (app != null) {
                            Unavailable(app, s.status, widgetName, prompts, onRetry = { attempt++ })
                        }
                        is WidgetLoadState.NeedsConsent -> Column(
                            modifier = Modifier.fillMaxSize().padding(24.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = stringResource(R.string.widgets_consent, s.widget.sender, hostOf(s.widget.url)),
                                textAlign = TextAlign.Center,
                                color = ElementTheme.colors.textPrimary,
                            )
                            Button(text = stringResource(R.string.widgets_continue), onClick = {
                                scope.launch {
                                    roomWidgets.allowLoad(s.widget)
                                    consentGiven = true
                                }
                            })
                        }
                        is WidgetLoadState.Ready -> if (s.widget.sharedMemoryOrigin != null && !SharedMemory.isSupported) {
                            NoSharedMemory(s.widget)
                        } else {
                            key(s) {
                                var isGone by remember { mutableStateOf(false) }
                                if (isGone) {
                                    Stopped(onRetry = { attempt++ })
                                } else {
                                    WidgetWebView(s, prompts, onChooseRoom = if (appId != null) ::askForRoom else null, onGone = { isGone = true })
                                }
                            }
                        }
                    }
                }
            }
        }
        if (popout != null) {
            val icon by produceState<Bitmap?>(null, item, widgetName) { value = withContext(Dispatchers.IO) { taskIconOf(item, widgetName) } }
            LaunchedEffect(widgetName, icon) { icon?.let { popout.describe(widgetName, it) } }
            PopoutFrame(
                title = widgetName,
                icon = icon,
                hideSystemBars = false,
                keepMenu = menuOpen,
                onMenuShown = {},
                onClose = popout::close,
                actions = { WidgetMenu(item, prompts, onOpenChange = { menuOpen = it }) },
                modifier = modifier,
                content = content,
            )
        } else {
            Scaffold(
                modifier = modifier,
                topBar = {
                    TopAppBar(
                        titleStr = widgetName,
                        navigationIcon = { BackButton(onClick = callback::onDone) },
                        actions = {
                            IconButton(
                                onClick = {
                                    popouts.open(viewContext, matrixClient.sessionId, owner.target)
                                    callback.onDone()
                                },
                            ) {
                                Icon(CompoundIcons.PopOut(), contentDescription = stringResource(R.string.popout_open))
                            }
                            WidgetMenu(item, prompts, onOpenChange = {})
                        },
                    )
                },
            ) { padding ->
                Box(Modifier.padding(padding)) { content() }
            }
        }
        HavenAppPromptsHost(prompts)
    }

    /** One of the user's Apps, or a bundled one, to run in [roomId] or without a room. */
    private suspend fun appToRun(item: HavenAppItem.Widget, roomId: String?): WidgetToRun {
        val app = item.app
        val content = app.content
        val data = content.optJSONObject("data") ?: JSONObject()
        val id = app.id.removePrefix("bundled:")
        // A site in the app is at a host of this account's, for storage of its own
        val site = app.assetRoot?.let { folder -> BundledSite(siteStorage.hostFor(id, matrixClient.sessionId.value), folder) }
        return WidgetToRun(
            // Its id is Haven's own, one for each room: what the user lets a widget do in one isn't let in another
            widgetId = "haven_${item.id}" + (roomId?.let { "_$it" } ?: ""),
            name = item.name,
            url = if (site == null) app.url else app.url.replaceFirst("https://${bundledSiteHost(id)}/", "https://${site.host}/"),
            data = data,
            waitForIframeLoad = data.optBoolean("waitForIframeLoad", content.optBoolean("waitForIframeLoad", true)),
            sharedMemoryOrigin = widgetOrigin(app.url).takeIf { app.sharedMemory },
            microphoneOrigin = widgetOrigin(app.url).takeIf { app.microphone },
            appId = item.id,
            relayAppId = app.id.takeIf { app.worldRelay },
            relayOrigin = widgetOrigin(app.url).takeIf { app.worldRelay },
            bridgeBot = id.takeIf { site != null && it in BRIDGE_WIDGETS },
            bundledSite = site,
        )
    }

    /** What the window of the widget is shown with in the app switcher. */
    private suspend fun taskIconOf(item: HavenAppItem.Widget?, name: String): Bitmap {
        val avatarUrl = item?.avatarUrl ?: (inputs as? Inputs.RoomWidget)?.let { roomWidgets.get(it.roomId, it.widgetId)?.avatarUrl }
        val bitmap = item?.iconFile?.let { BitmapFactory.decodeFile(it) }
            ?: avatarUrl?.takeIf { it.startsWith("mxc://") }?.let { url ->
                matrixClient.matrixMediaLoader.loadMediaThumbnail(MediaSource(url), 192, 192).getOrNull()?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            }
        return bitmap?.let(::taskIcon) ?: letterTaskIcon(name)
    }

    private suspend fun runInRoom(
        widget: WidgetToRun,
        roomId: RoomId,
        clientTheme: String,
        approveCapabilities: suspend (List<String>) -> Boolean,
    ): WidgetLoadState {
        val room = matrixClient.getJoinedRoom(roomId) ?: return WidgetLoadState.NotJoined
        val settings = MatrixWidgetSettings(
            id = widget.widgetId,
            initAfterContentLoad = !widget.waitForIframeLoad,
            rawUrl = substituteDataTemplates(widget, clientTheme),
        )
        val result = room.generateWidgetWebViewUrl(
            widgetSettings = settings,
            clientId = CLIENT_ID,
            languageTag = Locale.getDefault().toLanguageTag(),
            theme = clientTheme,
        ).mapCatching { url ->
            WidgetLoadState.Ready(widget, room, room.havenGetWidgetDriver(settings, approveCapabilities).getOrThrow(), url)
        }
        return result.getOrElse {
            room.destroy()
            WidgetLoadState.Failed(it.message ?: it.toString())
        }
    }

    /** What a bundled bridge widget may do in the user's rooms. */
    private fun profileRooms(bot: String, approve: suspend (List<String>) -> Boolean) = object : RoomlessWidgetDriver.ProfileRooms {
        override val botLocalpart = bot
        override val userId = matrixClient.sessionId.value

        override suspend fun approve(descriptions: List<String>) = approve(descriptions)

        override suspend fun readState(type: String, stateKey: String?): List<JSONObject> {
            // One sliding sync request of all the joined rooms, with only that state
            val list = JSONObject()
                .put("ranges", JSONArray().put(JSONArray().put(0).put(4999)))
                .put("timeline_limit", 0)
                .put("required_state", JSONArray().put(JSONArray().put(type).put(stateKey ?: "*")))
                .put("filters", JSONObject().put("is_invite", false))
            val body = JSONObject().put("conn_id", "haven-widget-profile-rooms").put("lists", JSONObject().put("rooms", list))
            val rooms = http.call("POST", "/_matrix/client/unstable/org.matrix.simplified_msc3575/sync?timeout=0", body).optJSONObject("rooms")
                ?: return emptyList()
            return rooms.keys().asSequence().flatMap { roomId ->
                val state = rooms.optJSONObject(roomId)?.optJSONArray("required_state") ?: JSONArray()
                (0 until state.length()).asSequence().mapNotNull(state::optJSONObject)
                    .filter { it.optString("type") == type && (stateKey == null || it.optString("state_key") == stateKey) }
                    .map { JSONObject(it.toString()).put("room_id", roomId) }
            }.toList()
        }

        override suspend fun sendState(roomId: String, type: String, stateKey: String, content: JSONObject): String {
            val path = "/_matrix/client/v3/rooms/${android.net.Uri.encode(roomId)}/state/${android.net.Uri.encode(type)}/${android.net.Uri.encode(stateKey)}"
            return http.call("PUT", path, content).optString("event_id")
        }

        override suspend fun sendEvent(roomId: String, type: String, content: JSONObject): String {
            val room = matrixClient.getRoom(RoomId(roomId)) ?: error("You aren't in that room")
            return room.use { it.sendRaw(type, content.toString()).getOrThrow() }
        }

        override suspend fun redactOwn(roomId: String, eventId: String): String {
            val room = "/_matrix/client/v3/rooms/${android.net.Uri.encode(roomId)}"
            val event = android.net.Uri.encode(eventId)
            // In a room they moderate the server would let them delete anyone's
            if (http.call("GET", "$room/event/$event").optString("sender") != userId) error("Only your own messages can be deleted here")
            return http.call("PUT", "$room/redact/$event/${UUID.randomUUID()}", JSONObject()).optString("event_id")
        }

        override suspend fun upload(data: JSONObject): String {
            val file = uploads.take(data.optString(UPLOAD_ID)) ?: error("No file")
            try {
                return http.upload(file, data.optString("name").takeIf { it.isNotEmpty() }, data.optString("type"))
            } finally {
                file.delete()
            }
        }

        override suspend fun download(contentUri: String): ByteArray? =
            matrixClient.matrixMediaLoader.loadMediaContent(MediaSource(contentUri)).getOrNull()
    }

    /**
     * Asks the user to let a widget do what it asked to. For an app ([appId]), what they allowed and said to remember is
     * allowed in [roomId] (or with no room) from then on, as on Haven Desktop.
     */
    private suspend fun approveCapabilities(appId: String?, roomId: String?, descriptions: List<String>, prompts: HavenAppPrompts): Boolean {
        if (appId != null && permissionMemory.capabilities(appId, roomId).containsAll(descriptions)) return true
        val title = context.getString(R.string.widgets_capabilities_title)
        val text = context.getString(R.string.widgets_capabilities_content) + "\n\n" + descriptions.joinToString("\n") { "• $it" }
        val choices = listOf(
            AppChoice(true, context.getString(R.string.widgets_allow), primary = true),
            AppChoice(false, context.getString(R.string.widgets_deny)),
        )
        if (appId == null) return prompts.choose(title, text, choices, wait = true) == true
        val answer = prompts.chooseRemembering(title, text, choices, context.getString(R.string.app_permissions_remember), wait = true)
        // As on Haven Desktop, what's remembered is what it may do: a refusal asks again
        if (answer?.value == true && answer.remember) permissionMemory.rememberCapabilities(appId, roomId, descriptions)
        return answer?.value == true
    }

    /**
     * Whether the widget may confirm who the user is to its site. An app's answer, if they said to remember it, is the answer
     * from then on (it's only asked without a room).
     */
    private suspend fun askIdentity(appId: String?, widget: WidgetToRun, prompts: HavenAppPrompts): Boolean? {
        if (appId != null) permissionMemory.identity(appId, null)?.let { return it }
        val title = context.getString(R.string.widgets_openid_title)
        val text = context.getString(R.string.widgets_openid_text, widget.name, hostOf(widget.url))
        val choices = listOf(
            AppChoice(true, context.getString(R.string.widgets_allow), primary = true),
            AppChoice(false, context.getString(R.string.widgets_deny)),
        )
        if (appId == null) return prompts.choose(title, text, choices, wait = true)
        val answer = prompts.chooseRemembering(title, text, choices, context.getString(R.string.app_permissions_remember), wait = true)
        if (answer != null && answer.remember) permissionMemory.setIdentity(appId, null, answer.value)
        return answer?.value
    }

    /** Without a room, the widget has none at all: what its URL says of its room is empty. */
    private fun runWithoutRoom(
        widget: WidgetToRun,
        appId: String?,
        clientTheme: String,
        prompts: HavenAppPrompts,
        approve: suspend (List<String>) -> Boolean,
        onRoomNeeded: () -> Unit,
    ): WidgetLoadState {
        val user = matrixClient.userProfile.value
        val values = mapOf(
            "matrix_room_id" to "",
            "matrix_user_id" to matrixClient.sessionId.value,
            "matrix_display_name" to (user.displayName ?: matrixClient.sessionId.value),
            "matrix_avatar_url" to (user.avatarUrl ?: ""),
            "matrix_widget_id" to widget.widgetId,
            "org.matrix.msc2873.client_id" to CLIENT_ID,
            "org.matrix.msc2873.client_theme" to clientTheme,
            "org.matrix.msc2873.client_language" to Locale.getDefault().toLanguageTag(),
            "org.matrix.msc3819.matrix_device_id" to matrixClient.deviceId.value,
            "org.matrix.msc4039.matrix_base_url" to matrixClient.homeserverUrl,
        )
        var url = substituteDataTemplates(widget, clientTheme)
        // The longest first, so one that's the start of another doesn't take its place
        values.keys.sortedByDescending { it.length }.forEach { url = url.replace("\$$it", android.net.Uri.encode(values[it])) }
        val driver = RoomlessWidgetDriver(
            id = widget.widgetId,
            startOnLoad = widget.waitForIframeLoad,
            requestOpenId = {
                // One whose page is in the app is Haven's own, and signs in to the bridges its config names: not asked,
                // and its host wouldn't mean anything to the user
                val choice = widget.bundledSite?.let { true } ?: askIdentity(appId, widget, prompts)
                if (choice != true) {
                    null
                } else {
                    val path = "/_matrix/client/v3/user/${android.net.Uri.encode(matrixClient.sessionId.value)}/openid/request_token"
                    runCatching { http.call("POST", path, JSONObject()) }
                        .onFailure { Timber.w(it, "Couldn't get an OpenID token for a widget") }
                        .getOrNull()
                }
            },
            onRoomNeeded = onRoomNeeded,
            profileRooms = widget.bridgeBot?.let { bot -> profileRooms(bot, approve) },
        )
        return WidgetLoadState.Ready(widget, null, driver, url)
    }

    /** Why a widget app can't run, and what can be done about it. */
    @Composable
    private fun Unavailable(app: WidgetApp, status: WidgetAppStatus, name: String, prompts: HavenAppPrompts, onRetry: () -> Unit) {
        val scope = rememberCoroutineScope()
        val itsRoom = app.linked?.roomName ?: stringResource(R.string.games_its_room)
        val (title, text) = when (status) {
            is WidgetAppStatus.Available -> return
            WidgetAppStatus.NeedsRoom -> stringResource(R.string.widgets_needs_room_title) to stringResource(R.string.widgets_needs_room_text, name)
            is WidgetAppStatus.Removed -> {
                val roomName = status.room.room.name
                stringResource(R.string.widgets_removed_title) to when (status.removedBy) {
                    null -> stringResource(R.string.widgets_removed_text, name, roomName)
                    matrixClient.sessionId.value -> stringResource(R.string.widgets_removed_by_you, name, roomName)
                    else -> stringResource(R.string.widgets_removed_by, name, roomName, status.removedBy)
                }
            }
            is WidgetAppStatus.Upgraded -> stringResource(R.string.widgets_upgraded_title) to stringResource(R.string.widgets_upgraded_text, status.room.room.name)
            is WidgetAppStatus.Left -> stringResource(R.string.widgets_left_title) to stringResource(R.string.widgets_left_text, name, status.roomName ?: itsRoom)
        }
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(title, style = ElementTheme.typography.fontHeadingSmMedium, textAlign = TextAlign.Center, color = ElementTheme.colors.textPrimary)
            Text(text, textAlign = TextAlign.Center, color = ElementTheme.colors.textSecondary)
            if (status is WidgetAppStatus.Removed && status.canAddBack) {
                Button(
                    text = stringResource(R.string.widgets_add_back),
                    onClick = { scope.launch { if (manager.confirmAdd(app, status.room, prompts)) onRetry() } },
                )
            }
            if (status is WidgetAppStatus.Upgraded) {
                Button(text = stringResource(R.string.widgets_go_to_new_room), onClick = { callback.navigateToRoom(RoomId(status.newRoomId)) })
            }
            OutlinedButton(text = stringResource(R.string.widgets_choose_room), onClick = { scope.launch { manager.chooseRoom(app, prompts) } })
            if (!widgetNeedsRoom(app.type)) {
                OutlinedButton(text = stringResource(R.string.widgets_without_room), onClick = { scope.launch { manager.setRoom(app, null, prompts) } })
            }
        }
    }

    /** The widget's page stopped working, such as by running out of memory. */
    @Composable
    private fun Stopped(onRetry: () -> Unit) {
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(stringResource(R.string.widgets_stopped), textAlign = TextAlign.Center, color = ElementTheme.colors.textSecondary)
            Button(text = stringResource(R.string.games_try_again), onClick = onRetry)
        }
    }

    /** For an app that can't run without shared memory, which needs a newer web view: the site, in the browser. */
    @Composable
    private fun NoSharedMemory(widget: WidgetToRun) {
        val uriHandler = LocalUriHandler.current
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(R.string.widgets_no_shared_memory, widget.name),
                textAlign = TextAlign.Center,
                color = ElementTheme.colors.textSecondary,
            )
            // The site as anyone has it: without what the widget's URL says of the user
            Button(
                text = stringResource(R.string.widgets_open_in_browser),
                onClick = { uriHandler.openUri(widget.url.substringBefore('#').substringBefore('?')) },
            )
        }
    }

    /** Asks about a change to the widget that the user's adding it doesn't cover. */
    @Composable
    private fun UpdateNotice(app: WidgetApp, update: WidgetUpdate, onAccept: () -> Unit, onIgnore: () -> Unit) {
        Column(
            modifier = Modifier.fillMaxWidth().background(ElementTheme.colors.bgSubtleSecondary).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val site = update.site?.takeIf { it != widgetOrigin(app.url) }
            Text(
                text = stringResource(R.string.widgets_update_text, update.sender, update.roomName) +
                    (site?.let { " " + stringResource(R.string.widgets_update_site, it) } ?: ""),
                color = ElementTheme.colors.textPrimary,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(text = stringResource(R.string.widgets_update_use), size = ButtonSize.Small, onClick = onAccept)
                OutlinedButton(text = stringResource(R.string.widgets_update_ignore), size = ButtonSize.Small, onClick = onIgnore)
            }
        }
    }

    /** The top bar's menu: the room it runs in (for an app), the way there, and its place in Apps. */
    @Composable
    private fun WidgetMenu(item: HavenAppItem.Widget?, prompts: HavenAppPrompts, onOpenChange: (Boolean) -> Unit) {
        val scope = rememberCoroutineScope()
        var expanded by remember { mutableStateOf(false) }
        var showRooms by remember { mutableStateOf(false) }
        LaunchedEffect(expanded, showRooms) { onOpenChange(expanded || showRooms) }
        val widgetApps by appsService.widgetApps.collectAsState()
        val settings by appsService.appSettings.collectAsState()
        val appsDisabled = appsService.appPreferences.collectAsState().value.disabled
        val roomWidget = inputs as? Inputs.RoomWidget
        val url by produceState<String?>(null) { value = roomWidget?.let { roomWidgets.get(it.roomId, it.widgetId)?.url } }
        val added = item ?: roomWidget?.let { w -> url?.let { widgetApps.findFor(w.roomId.value, w.widgetId, it) } }
        // Removing it from Apps: after a confirmation, like everywhere else
        val removal = rememberHavenAppRemoval(appsService)
        HavenAppRemovalDialogs(removal)
        Box {
            IconButton(onClick = { expanded = true }) {
                Icon(CompoundIcons.OverflowVertical(), contentDescription = stringResource(R.string.widgets_more))
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                if (item != null) {
                    val label by produceState("", item.app, settings[item.id]) { value = manager.describeRoom(item.app) }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.widgets_room_menu, label)) },
                        onClick = {
                            expanded = false
                            showRooms = true
                        },
                    )
                }
                val goTo by produceState(roomWidget?.roomId, item?.app, settings[item?.id]) {
                    if (item != null) value = manager.roomToGoTo(item.app)?.let { RoomId(it.roomId) }
                }
                goTo?.let { roomId ->
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.widgets_go_to_room)) },
                        onClick = {
                            expanded = false
                            callback.navigateToRoom(roomId)
                        },
                    )
                }
                if (!appsDisabled && added?.isBundled != true) {
                    DropdownMenuItem(
                        text = { Text(stringResource(if (added != null) R.string.widgets_remove_from_apps else R.string.widgets_add_to_apps)) },
                        onClick = {
                            expanded = false
                            when {
                                added != null -> removal.request(added)
                                roomWidget != null -> scope.launch {
                                    appsService.addWidgetApp(roomWidget.roomId.value, roomWidget.widgetId)
                                        .onFailure { Timber.w(it, "Couldn't add a widget to Apps") }
                                }
                            }
                        },
                    )
                }
            }
        }
        if (showRooms && item != null) {
            WidgetRoomSheet(manager, item.app, onDismiss = { showRooms = false }) { action -> scope.launch { action(prompts) } }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Composable
    private fun WidgetWebView(
        ready: WidgetLoadState.Ready,
        prompts: HavenAppPrompts,
        onChooseRoom: (() -> Unit)?,
        onGone: () -> Unit,
    ) {
        val questions = remember { RelayQuestions() }
        val relay = rememberWorldRelay(ready.widget, questions)
        val microphone = rememberWidgetMicrophone(ready.widget.name, ready.widget.microphoneOrigin, prompts, ready.widget.appId?.let { appId ->
            object : WidgetMicrophone.Memory {
                override fun get(origin: String) = permissionMemory.microphone(appId, origin)
                override fun set(origin: String, allowed: Boolean) = permissionMemory.setMicrophone(appId, origin, allowed)
            }
        })
        val files = rememberWidgetFileChooser()
        DisposableEffect(Unit) {
            onDispose {
                uploads.clear()
                back.onPageGone()
            }
        }
        // A WebView reports `prefers-color-scheme` from its context's theme (isLightTheme), and Element X's Android theme
        // is light-based (Compose does the real theming): give the WebView a theme matching what the app shows.
        val isLight = ElementTheme.isLightTheme
        // Messages from the widget (fromWidget requests, toWidget responses), relayed to the SDK's widget driver.
        val fromWidget = remember { MutableSharedFlow<String>(extraBufferCapacity = 256) }
        var webView by remember { mutableStateOf<WebView?>(null) }
        // When it's first shown, and back from a question of Haven's
        val isAsking = questions.current != null
        LaunchedEffect(webView, isAsking) { if (!isAsking) webView?.focusWidget() }
        val backScope = rememberCoroutineScope()
        val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
        // Back goes through the screens of a bridge widget first
        BackHandler(enabled = back.canGoBack) {
            backScope.launch {
                val handled = back.goBack(ready.widget.widgetId) { webView?.evaluateJavascript("window.havenToWidget($it)", null) }
                if (!handled) {
                    // Once this handler is off, which takes a frame: Back would come here again
                    repeat(2) { withFrameNanos { } }
                    backDispatcher?.onBackPressed()
                }
            }
        }
        LaunchedEffect(ready.driver) {
            // Off the main thread: widgets can send many messages, and each one is a call into the Rust SDK.
            launch(Dispatchers.Default) {
                ready.driver.incomingMessages.collect { message ->
                    withContext(Dispatchers.Main) {
                        webView?.evaluateJavascript("window.havenToWidget($message)", null)
                    }
                }
            }
            launch(Dispatchers.Default) {
                fromWidget.collect { message ->
                    when {
                        message.startsWith(UPLOAD_PART) -> {
                            val part = JSONObject(message)
                            val id = part.getString(UPLOAD_ID)
                            val taken = ready.widget.bridgeBot != null && uploads.add(id, part.getString("part"))
                            withContext(Dispatchers.Main) { webView?.evaluateJavascript("window.havenUploadTaken(${JSONObject.quote(id)}, $taken)", null) }
                        }
                        message == PAGE_LOADED -> (ready.driver as? RoomlessWidgetDriver)?.onLoaded()
                        ready.widget.bridgeBot != null && isHavenRequest(message, ready.widget.widgetId, WidgetBack.STATE_ACTION) ->
                            withContext(Dispatchers.Main) {
                                val json = JSONObject(message)
                                val reply = json.put("response", back.onState(json.optJSONObject("data")))
                                webView?.evaluateJavascript("window.havenToWidget($reply)", null)
                            }
                        isAnswerTo(message, WidgetBack.BACK_ACTION) -> withContext(Dispatchers.Main) {
                            val json = JSONObject(message)
                            back.onAnswer(json.optString("requestId"), json.optJSONObject("response"))
                        }
                        onChooseRoom != null && isChooseRoom(message, ready.widget.widgetId) -> withContext(Dispatchers.Main) {
                            // Haven's own, for an app to ask for a room: the SDK doesn't know it
                            val reply = JSONObject(message).put("response", JSONObject())
                            webView?.evaluateJavascript("window.havenToWidget($reply)", null)
                            onChooseRoom()
                        }
                        // Haven's own, for the bridge widgets to open Create Profile: answered once it's open, without waiting
                        isHavenRequest(message, ready.widget.widgetId, CREATE_PROFILE_ACTION) -> withContext(Dispatchers.Main) {
                            val opened = callback.openCreateProfile(matrixClient.sessionId)
                            val response = if (opened) {
                                JSONObject()
                            } else {
                                JSONObject().put("error", JSONObject().put("message", "Couldn't open Create Profile"))
                            }
                            webView?.evaluateJavascript("window.havenToWidget(${JSONObject(message).put("response", response)})", null)
                        }
                        // Haven: MSC2931 navigate, which the SDK doesn't do: a matrix.to link opens in the app, like Haven Desktop
                        isNavigate(message, ready.widget.widgetId) -> withContext(Dispatchers.Main) {
                            val json = JSONObject(message)
                            val uri = json.optJSONObject("data")?.optString("uri")
                            val link = uri?.let(::appPermalink)
                            val response = if (link != null) {
                                JSONObject()
                            } else {
                                JSONObject().put("error", JSONObject().put("message", "Not a Matrix link"))
                            }
                            webView?.evaluateJavascript("window.havenToWidget(${json.put("response", response)})", null)
                            if (link != null && uri != null) callback.openPermalink(link, uri)
                        }
                        // One that may act as the user here gets nothing it could act as them with elsewhere
                        ready.widget.relayOrigin != null && isOpenIdRequest(message) -> withContext(Dispatchers.Main) {
                            val reply = JSONObject(message).put("response", JSONObject().put("state", "blocked"))
                            webView?.evaluateJavascript("window.havenToWidget($reply)", null)
                        }
                        else -> ready.driver.send(message)
                    }
                }
            }
            launch(Dispatchers.Default) { ready.driver.run() }
        }
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                val themedContext = android.view.ContextThemeWrapper(
                    context,
                    if (isLight) android.R.style.Theme_DeviceDefault_Light_NoActionBar else android.R.style.Theme_DeviceDefault_NoActionBar,
                )
                WebView(themedContext).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    setBackgroundColor(android.graphics.Color.TRANSPARENT)
                    with(settings) {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        // Third-party content: no file or content access.
                        allowFileAccess = false
                        allowContentAccess = false
                        mediaPlaybackRequiresUserGesture = false
                    }
                    // A new window would otherwise open in place of this page
                    settings.setSupportMultipleWindows(true)
                    webChromeClient = object : WebChromeClient() {
                        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean =
                            openWindowOutside(context, isUserGesture, resultMsg, ::openPermalinkInApp)

                        override fun onShowFileChooser(
                            view: WebView,
                            callback: ValueCallback<Array<android.net.Uri>>,
                            params: FileChooserParams,
                        ): Boolean = files.open(callback, params)

                        override fun onPermissionRequest(request: PermissionRequest) = microphone.onRequest(request)

                        override fun onPermissionRequestCanceled(request: PermissionRequest) = microphone.onCanceled(request)
                    }
                    webViewClient = WidgetWebViewClient(context, onGone, ready.widget.bundledSite, ::openPermalinkInApp)
                    if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                        // Only for this page: an interface would be in the widget's own frames too
                        WebViewCompat.addWebMessageListener(this, LISTENER, setOf(HOST_PAGE_URL.trimEnd('/'))) { _, message, _, isMainFrame, _ ->
                            if (isMainFrame) message.data?.let { fromWidget.tryEmit(it) }
                        }
                    } else {
                        addJavascriptInterface(
                            object {
                                @JavascriptInterface
                                fun postMessage(json: String?) {
                                    json?.let { fromWidget.tryEmit(it) }
                                }
                            },
                            LISTENER,
                        )
                    }
                    // Like Element/Haven Desktop, the widget runs in an iframe of a client page, so window.parent is the
                    // client: the page relays the widget API messages between the iframe and the SDK's widget driver.
                    ready.widget.sharedMemoryOrigin?.let { SharedMemory.allow(this, it) }
                    relay?.attach(this, HOST_PAGE_URL.trimEnd('/'))
                    loadDataWithBaseURL(HOST_PAGE_URL, hostPage(ready, relay != null), "text/html", "utf-8", null)
                    webView = this
                }
            },
            onRelease = { it.destroy() },
        )
    }

    /** Lets an app that may act as the user in worlds do so, for as long as its page is here. */
    @Composable
    private fun rememberWorldRelay(widget: WidgetToRun, questions: RelayQuestions): WorldRelayBridge? {
        val bridge = remember(widget) {
            val appId = widget.relayAppId
            val origin = widget.relayOrigin
            if (appId == null || origin == null || !WorldRelayBridge.isSupported) {
                null
            } else {
                lateinit var bridge: WorldRelayBridge
                val host = relays.host(appId, widget.name, origin, ask = questions::ask, post = { bridge.queue(it) })
                bridge = WorldRelayBridge(host, origin.substringAfter("://"))
                bridge
            }
        }
        LaunchedEffect(bridge) { bridge?.run() }
        DisposableEffect(bridge) {
            onDispose { bridge?.stop() }
        }
        RelayQuestionHost(questions)
        return bridge
    }

    private fun isOpenIdRequest(message: String): Boolean =
        runCatching { JSONObject(message) }.getOrNull()?.let { it.optString("api") == "fromWidget" && it.optString("action") == "get_openid" } == true

    private fun WebView.focusWidget() {
        requestFocus()
        evaluateJavascript("if (window.frame) frame.focus()", null)
    }

    /** Haven: a room, message or user link, which the app can open; null for anything else. */
    private fun appPermalink(uri: String): PermalinkData? =
        permalinkParser.parse(uri).takeIf { it is PermalinkData.RoomLink || it is PermalinkData.UserLink }

    /** Haven: opens a tapped matrix.to link in the app, as the widget API's navigate does; false if it isn't one. */
    private fun openPermalinkInApp(url: android.net.Uri): Boolean {
        val link = appPermalink(url.toString()) ?: return false
        callback.openPermalink(link, url.toString())
        return true
    }

    private fun isNavigate(message: String, widgetId: String): Boolean {
        if (NAVIGATE_ACTION !in message) return false
        val json = runCatching { JSONObject(message) }.getOrNull() ?: return false
        return json.optString("api") == "fromWidget" && json.optString("action") == NAVIGATE_ACTION &&
            json.optString("widgetId") == widgetId && !json.has("response")
    }

    private fun isChooseRoom(message: String, widgetId: String): Boolean = isHavenRequest(message, widgetId, CHOOSE_ROOM_ACTION)

    /** A request from the widget for one of Haven's own actions, which the SDK doesn't know. */
    private fun isHavenRequest(message: String, widgetId: String, action: String): Boolean {
        if (action !in message) return false
        val json = runCatching { JSONObject(message) }.getOrNull() ?: return false
        return json.optString("api") == "fromWidget" && json.optString("action") == action &&
            json.optString("widgetId") == widgetId && !json.has("response")
    }

    /** The widget's answer to one of Haven's own requests, which the SDK doesn't know of. */
    private fun isAnswerTo(message: String, action: String): Boolean {
        if (action !in message) return false
        val json = runCatching { JSONObject(message) }.getOrNull() ?: return false
        return json.optString("api") == "toWidget" && json.optString("action") == action && json.has("response")
    }

    /** The widget URL with the `widgetId` and `parentUrl` query parameters Element adds (matrix-widget-api reads them). */
    private fun widgetUrl(ready: WidgetLoadState.Ready): String {
        val uri = android.net.Uri.parse(ready.url)
        val builder = uri.buildUpon()
        if (uri.getQueryParameter("widgetId") == null) builder.appendQueryParameter("widgetId", ready.widget.widgetId)
        if (uri.getQueryParameter("parentUrl") == null) builder.appendQueryParameter("parentUrl", HOST_PAGE_URL)
        return builder.build().toString()
    }

    private fun hostPage(ready: WidgetLoadState.Ready, hasRelay: Boolean): String {
        val relayScript = ready.widget.relayOrigin?.takeIf { hasRelay }?.let(WorldRelayBridge::script).orEmpty()
        val src = widgetUrl(ready).replace("&", "&amp;").replace("\"", "&quot;")
        val takesFiles = ready.widget.bridgeBot != null
        // Each is for the site in src alone
        val allow = buildString {
            append("encrypted-media; autoplay; clipboard-write; clipboard-read; fullscreen")
            if (ready.widget.sharedMemoryOrigin != null) append("; cross-origin-isolated")
            if (ready.widget.microphoneOrigin != null) append("; microphone")
        }
        return """
            <!doctype html>
            <html><head><meta name="viewport" content="width=device-width, initial-scale=1">
            <style>html,body{margin:0;padding:0;height:100%;overflow:hidden;background:transparent}
            iframe{border:0;width:100%;height:100%;display:block}</style></head>
            <body>
            <iframe id="widget" src="$src"
                sandbox="allow-forms allow-popups allow-popups-to-escape-sandbox allow-same-origin allow-scripts allow-presentation allow-downloads"
                allow="$allow" allowfullscreen></iframe>
            <script>
                var frame = document.getElementById('widget');
                frame.addEventListener('load', function() {
                    // It would only have focus once something in it was tapped: those that take touches for themselves never would
                    frame.focus();
                    $LISTENER.postMessage('$PAGE_LOADED');
                });
                window.addEventListener('message', function(event) {
                    if (event.source !== frame.contentWindow) return;
                    var d = event.data;
                    if ($takesFiles && d && d.api === 'fromWidget' && d.action === 'org.matrix.msc4039.upload_file' &&
                        !d.response && d.data && d.data.file instanceof Blob) {
                        upload(d);
                        return;
                    }
                    if (d && typeof d === 'object' && (d.api === 'fromWidget' || d.api === 'toWidget')) {
                        $LISTENER.postMessage(JSON.stringify(d));
                    }
                });
                // A file can't be in a message to the app: it's sent first, in parts, each once the last was taken
                var uploadCount = 0, taken = {};
                window.havenUploadTaken = function(id, ok) { if (taken[id]) taken[id](ok); };
                async function upload(d) {
                    var id = 'f' + (++uploadCount), file = d.data.file, size = 768 * 1024;
                    var data = { $UPLOAD_ID: id, name: file.name || '', type: file.type || '' };
                    var request = Object.assign({}, d, { data: data });
                    try {
                        for (var at = 0; at < file.size || at === 0; at += size) {
                            var url = await new Promise(function(resolve, reject) {
                                var reader = new FileReader();
                                reader.onload = function() { resolve(reader.result); };
                                reader.onerror = reject;
                                reader.readAsDataURL(file.slice(at, at + size));
                            });
                            var ok = await new Promise(function(resolve) {
                                taken[id] = resolve;
                                $LISTENER.postMessage(JSON.stringify({ $UPLOAD_ID: id, part: url.slice(url.indexOf(',') + 1) }));
                            });
                            if (!ok) throw new Error();
                        }
                        $LISTENER.postMessage(JSON.stringify(request));
                    } catch (e) {
                        request.response = { error: { message: "Couldn't read the file, or it's too big." } };
                        frame.contentWindow.postMessage(request, '*');
                    } finally {
                        delete taken[id];
                    }
                }
                window.havenToWidget = function(message) {
                    // A downloaded file (MSC4039) comes as base64: the widget API gives it as a Blob
                    var response = message && message.response;
                    if (response && typeof response.haven_file_base64 === 'string') {
                        var bytes = Uint8Array.from(atob(response.haven_file_base64), function(c) { return c.charCodeAt(0); });
                        delete response.haven_file_base64;
                        response.file = new Blob([bytes]);
                    }
                    frame.contentWindow.postMessage(message, '*');
                };
                $relayScript
            </script>
            </body></html>
        """.trimIndent()
    }

    @Composable
    private fun Message(text: String) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(text, textAlign = TextAlign.Center, color = ElementTheme.colors.textSecondary)
        }
    }

    private companion object {
        const val LISTENER = "havenWidget"

        /** The page's own word that the widget has loaded. The widget's messages are always JSON. */
        const val PAGE_LOADED = "loaded"
        const val CHOOSE_ROOM_ACTION = "software.haven.choose_room"
        const val CREATE_PROFILE_ACTION = "software.haven.create_profile"
        const val NAVIGATE_ACTION = "org.matrix.msc2931.navigate"
        const val CLIENT_ID = "software.haven.android"

        const val HOST_PAGE_URL = WIDGET_HOST_PAGE_URL

        /** A file the widget uploads, which the page sends in parts ahead of the request: what it calls it. */
        const val UPLOAD_ID = "haven_upload"

        /** How a part's message starts. */
        const val UPLOAD_PART = "{\"$UPLOAD_ID\":"
    }
}

/**
 * Fills `$key` placeholders from the widget's `data` (matrix-widget-api templating), and Element's legacy `$theme`
 * (used e.g. by matrix-appservice-nostr's games hub); the SDK fills the `$matrix_*` and `$org.matrix.msc2873.*` ones.
 */
private fun substituteDataTemplates(widget: WidgetToRun, theme: String): String {
    var url = widget.url.replace(Regex("\\\$theme(?![A-Za-z0-9_.])"), theme)
    widget.data.keys().forEach { key ->
        val value = widget.data.opt(key)
        if (value is String || value is Number || value is Boolean) {
            url = url.replace("\$$key", android.net.Uri.encode(value.toString()))
        }
    }
    return url
}

private fun hostOf(url: String) = runCatching { android.net.Uri.parse(url).host }.getOrNull() ?: url

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
