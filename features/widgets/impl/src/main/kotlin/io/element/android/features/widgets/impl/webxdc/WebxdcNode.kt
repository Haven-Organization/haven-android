/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.webxdc

import android.annotation.SuppressLint
import android.content.Context
import android.os.Parcelable
import android.view.ViewGroup
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.JavaScriptReplyProxy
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
import io.element.android.features.social.api.HavenAppItem
import io.element.android.features.social.api.HavenAppRemovalDialogs
import io.element.android.features.social.api.HavenAppsService
import io.element.android.features.social.api.rememberHavenAppRemoval
import io.element.android.features.widgets.api.WidgetsEntryPoint
import io.element.android.features.widgets.api.isGameFile
import io.element.android.features.widgets.api.isWebxdcFile
import io.element.android.features.widgets.api.webxdcFallbackName
import io.element.android.features.widgets.api.webxdcGameId
import io.element.android.features.widgets.api.webxdcIconDataUrl
import io.element.android.features.widgets.impl.ImmersiveMode
import io.element.android.features.widgets.impl.R
import io.element.android.libraries.architecture.NodeInputs
import io.element.android.libraries.architecture.callback
import io.element.android.libraries.architecture.inputs
import io.element.android.libraries.designsystem.components.button.BackButton
import io.element.android.libraries.designsystem.theme.components.CircularProgressIndicator
import io.element.android.libraries.designsystem.theme.components.DropdownMenu
import io.element.android.libraries.designsystem.theme.components.DropdownMenuItem
import io.element.android.libraries.designsystem.theme.components.Icon
import io.element.android.libraries.designsystem.theme.components.IconButton
import io.element.android.libraries.designsystem.theme.components.Scaffold
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.designsystem.theme.components.TextButton
import io.element.android.libraries.designsystem.theme.components.TopAppBar
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.room.CreateTimelineParams
import io.element.android.libraries.matrix.api.room.JoinedRoom
import io.element.android.libraries.matrix.api.timeline.MatrixTimelineItem
import io.element.android.libraries.matrix.api.timeline.item.event.FileMessageType
import io.element.android.libraries.matrix.api.timeline.item.event.MessageContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.parcelize.Parcelize
import okhttp3.OkHttpClient
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import kotlin.time.Duration.Companion.seconds

private sealed interface GameState {
    data object Loading : GameState
    data class Problem(val messageRes: Int) : GameState
    class Ready(
        val room: JoinedRoom,
        val name: String,
        val gameId: String,
        val archive: WebxdcArchive,
        val session: WebxdcSession,
        val details: WebxdcDetails,
    ) : GameState
}

private enum class SaveState { Idle, Saving, Saved, Failed }

/**
 * A webxdc game, like Haven Desktop's: a .xdc file message (or a Flash .swf one, in a build with Ruffle: see
 * WebxdcFlash), played full screen in a sandbox (see WebxdcSandbox), with its moves shared in its room, its live packets
 * sent to the players in it (see WebxdcRealtime), and its save kept in the player's account data. The top bar, like a
 * widget app's, has Save (keeps the player's progress now), full screen, and Add to Apps.
 */
@ContributesNode(SessionScope::class)
@AssistedInject
class WebxdcNode(
    @Assisted buildContext: BuildContext,
    @Assisted plugins: List<Plugin>,
    @ApplicationContext private val context: Context,
    private val matrixClient: MatrixClient,
    private val appsService: HavenAppsService,
    private val okHttpClient: OkHttpClient,
) : Node(buildContext, plugins = plugins) {
    @Parcelize
    data class Inputs(val roomId: RoomId, val eventId: EventId) : NodeInputs, Parcelable

    private val inputs = inputs<Inputs>()
    private val callback: WidgetsEntryPoint.Callback = callback()

    @Composable
    override fun View(modifier: Modifier) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        var fullscreen by remember { mutableStateOf(false) }
        var saveState by remember { mutableStateOf(SaveState.Idle) }
        var closing by remember { mutableStateOf(false) }
        // The page relaying the game's messages; set once it has sent one.
        val replyProxy = remember { arrayOfNulls<JavaScriptReplyProxy>(1) }
        val state by produceState<GameState>(GameState.Loading) {
            value = load(
                post = { message -> replyProxy[0]?.postMessage(message.toString()) },
                onSendFailed = {
                    Toast.makeText(context, R.string.webxdc_send_failed, Toast.LENGTH_SHORT).show()
                },
            )
        }
        val ready = state as? GameState.Ready
        DisposableEffect(ready) {
            onDispose {
                ready?.session?.stop()
                ready?.room?.destroy()
            }
        }
        if (saveState == SaveState.Saved || saveState == SaveState.Failed) {
            LaunchedEffect(saveState) {
                delay(2500)
                saveState = SaveState.Idle
            }
        }
        // Closing keeps the player's progress first, like Desktop's Close.
        fun close() {
            if (closing) return
            closing = true
            scope.launch {
                ready?.session?.saveNow()
                callback.onDone()
            }
        }
        ImmersiveMode(enabled = fullscreen)
        BackHandler(enabled = fullscreen) { fullscreen = false }
        BackHandler(enabled = !fullscreen) { close() }
        Scaffold(
            modifier = modifier,
            topBar = {
                if (!fullscreen) {
                    TopAppBar(
                        titleStr = ready?.name ?: stringResource(R.string.webxdc_game),
                        navigationIcon = { BackButton(onClick = ::close) },
                        actions = {
                            if (ready != null) {
                                TextButton(
                                    text = stringResource(
                                        when (saveState) {
                                            SaveState.Idle -> R.string.webxdc_save
                                            SaveState.Saving -> R.string.webxdc_saving
                                            SaveState.Saved -> R.string.webxdc_saved
                                            SaveState.Failed -> R.string.webxdc_save_failed
                                        }
                                    ),
                                    enabled = saveState != SaveState.Saving,
                                    onClick = {
                                        saveState = SaveState.Saving
                                        scope.launch { saveState = if (ready.session.saveNow()) SaveState.Saved else SaveState.Failed }
                                    },
                                )
                                IconButton(onClick = { fullscreen = true }) {
                                    Icon(CompoundIcons.Expand(), contentDescription = stringResource(R.string.widgets_fullscreen))
                                }
                            }
                            GameMenu(ready)
                        },
                    )
                }
            },
        ) { padding ->
            Box(Modifier.padding(padding).fillMaxSize()) {
                when (val s = state) {
                    GameState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    is GameState.Problem -> Message(stringResource(s.messageRes))
                    is GameState.Ready -> GameWebView(s, onReplyProxy = { replyProxy[0] = it })
                }
                if (fullscreen) {
                    IconButton(
                        onClick = { fullscreen = false },
                        modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
                    ) {
                        Icon(CompoundIcons.Collapse(), contentDescription = stringResource(R.string.widgets_exit_fullscreen))
                    }
                }
            }
        }
    }

    /** Finds the game's message, downloads and unpacks it, reads the save, and starts the session. */
    private suspend fun kotlinx.coroutines.CoroutineScope.load(
        post: (JSONObject) -> Unit,
        onSendFailed: () -> Unit,
    ): GameState {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return GameState.Problem(R.string.webxdc_unsupported)
        val room = matrixClient.getJoinedRoom(inputs.roomId) ?: return GameState.Problem(R.string.webxdc_not_joined)
        var keepRoom = false
        try {
            // A timeline around the game's message: the message itself (decrypted), then the moves after it.
            val timeline = room.createTimeline(CreateTimelineParams.HavenFocusedAll(inputs.eventId)).getOrElse {
                Timber.w(it, "webxdc: couldn't open the game's timeline")
                return GameState.Problem(R.string.webxdc_not_found)
            }
            var timelineHandedOver = false
            try {
                val file = withTimeoutOrNull(20.seconds) {
                    timeline.timelineItems.first { items -> items.any { (it as? MatrixTimelineItem.Event)?.eventId == inputs.eventId } }
                        .firstNotNullOf { item ->
                            (item as? MatrixTimelineItem.Event)?.event?.takeIf { it.eventId == inputs.eventId }
                        }
                }?.content.let { (it as? MessageContent)?.type as? FileMessageType }
                    ?: return GameState.Problem(R.string.webxdc_not_found)
                if (!isGameFile(file.filename, file.info?.mimetype)) return GameState.Problem(R.string.webxdc_not_a_game)
                // A Flash movie (in a build with Ruffle) is packaged with the Flash player, to play like a webxdc game.
                val flash = !isWebxdcFile(file.filename, file.info?.mimetype)
                val fallbackName = webxdcFallbackName(file.filename) ?: file.filename
                val read = withContext(Dispatchers.IO) {
                    val media = matrixClient.matrixMediaLoader.downloadMediaFile(file.source, file.info?.mimetype, file.filename).getOrElse {
                        Timber.w(it, "webxdc: couldn't download the game")
                        return@withContext null
                    }
                    media.use {
                        runCatching {
                            if (flash) readFlashArchive(context, File(it.path()), fallbackName) else WebxdcArchive.read(File(it.path()))
                        }.onFailure { e -> Timber.w(e, "webxdc: not a game") }
                    }
                }
                val archive = read?.getOrNull()
                    ?: return GameState.Problem(if (read?.exceptionOrNull() is FlashPlayerException) R.string.webxdc_player_failed else R.string.webxdc_failed)
                val save = runCatching { WebxdcSaves(matrixClient).load(archive.saveKey) }.getOrNull()
                val selfAddr = matrixClient.sessionId.value
                val session = WebxdcSession(
                    scope = this,
                    room = room,
                    gameEventId = inputs.eventId,
                    saves = WebxdcSaves(matrixClient),
                    saveKey = archive.saveKey,
                    save = save,
                    post = post,
                    onSendFailed = onSendFailed,
                    realtime = WebxdcRealtime(this, matrixClient, room, inputs.eventId, okHttpClient),
                )
                session.start(timeline)
                timelineHandedOver = true
                keepRoom = true
                return GameState.Ready(
                    room = room,
                    name = archive.name ?: fallbackName,
                    gameId = webxdcGameId(inputs.roomId.value, inputs.eventId.value),
                    archive = archive,
                    session = session,
                    details = WebxdcDetails(
                        token = newWebxdcToken(),
                        selfAddr = selfAddr,
                        selfName = room.userDisplayName(matrixClient.sessionId).getOrNull() ?: selfAddr,
                    ),
                )
            } finally {
                if (!timelineHandedOver) runCatching { timeline.close() }
            }
        } finally {
            if (!keepRoom) room.destroy()
        }
    }

    /** The top bar's menu: Add to (or Remove from) Apps, and Go to room. */
    @Composable
    private fun GameMenu(ready: GameState.Ready?) {
        val scope = rememberCoroutineScope()
        var expanded by remember { mutableStateOf(false) }
        val gameApps by appsService.gameApps.collectAsState()
        val appsDisabled = appsService.appPreferences.collectAsState().value.disabled
        val appId = HavenAppItem.gameAppId(inputs.roomId.value, inputs.eventId.value)
        val app = gameApps.firstOrNull { it.id == appId }
        val removal = rememberHavenAppRemoval(appsService)
        HavenAppRemovalDialogs(removal)
        Box {
            IconButton(onClick = { expanded = true }) {
                Icon(CompoundIcons.OverflowVertical(), contentDescription = stringResource(R.string.widgets_more))
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                if (!appsDisabled && (app != null || ready != null)) {
                    DropdownMenuItem(
                        text = { Text(stringResource(if (app != null) R.string.widgets_remove_from_apps else R.string.widgets_add_to_apps)) },
                        onClick = {
                            expanded = false
                            when {
                                app != null -> removal.request(app)
                                ready != null -> scope.launch {
                                    appsService.addGameApp(
                                        HavenAppItem.Game(
                                            roomId = inputs.roomId.value,
                                            eventId = inputs.eventId.value,
                                            gameId = ready.gameId,
                                            name = ready.name,
                                            icon = withContext(Dispatchers.Default) { ready.archive.icon?.let(::webxdcIconDataUrl) },
                                            roomName = ready.room.info().name,
                                        )
                                    )
                                }
                            }
                        },
                    )
                }
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.widgets_go_to_room)) },
                    onClick = {
                        expanded = false
                        callback.navigateToRoom(inputs.roomId)
                    },
                )
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Composable
    private fun GameWebView(ready: GameState.Ready, onReplyProxy: (JavaScriptReplyProxy) -> Unit) {
        val isLight = ElementTheme.isLightTheme
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                val themedContext = android.view.ContextThemeWrapper(
                    context,
                    if (isLight) android.R.style.Theme_DeviceDefault_Light_NoActionBar else android.R.style.Theme_DeviceDefault_NoActionBar,
                )
                WebView(themedContext).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    with(settings) {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        allowFileAccess = false
                        allowContentAccess = false
                        mediaPlaybackRequiresUserGesture = false
                        // A link the game opens in a new window would leave the sandbox.
                        setSupportMultipleWindows(false)
                        javaScriptCanOpenWindowsAutomatically = false
                    }
                    webChromeClient = object : WebChromeClient() {
                        // No camera, microphone or anything else: the spec gives games none.
                        override fun onPermissionRequest(request: PermissionRequest) = request.deny()
                    }
                    webViewClient = WebxdcSandboxClient(
                        context = context,
                        gameId = ready.gameId,
                        archive = ready.archive,
                        details = ready.details,
                        session = ready.session,
                    )
                    WebViewCompat.addWebMessageListener(this, BRIDGE, setOf(HOST_ORIGIN)) { _, message, _, isMainFrame, replyProxy ->
                        if (!isMainFrame) return@addWebMessageListener
                        onReplyProxy(replyProxy)
                        val json = message.data?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return@addWebMessageListener
                        ready.session.handle(json)
                    }
                    loadUrl("$HOST_ORIGIN/")
                }
            },
            onRelease = { it.destroy() },
        )
    }

    @Composable
    private fun Message(text: String) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(text, textAlign = TextAlign.Center, color = ElementTheme.colors.textSecondary)
        }
    }

    private companion object {
        /** The relay object the host page gets (see WebxdcSandboxClient's host page). */
        const val BRIDGE = "havenXdc"
    }
}

