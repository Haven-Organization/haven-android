/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.webxdc

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Parcelable
import android.util.Base64
import android.view.ViewGroup
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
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
import io.element.android.features.social.api.AppSettings
import io.element.android.features.social.api.AppTarget
import io.element.android.features.social.api.GameApp
import io.element.android.features.social.api.GameMoves
import io.element.android.features.social.api.GameSaves
import io.element.android.features.social.api.GameSource
import io.element.android.features.social.api.HavenAppItem
import io.element.android.features.social.api.HavenAppPrompts
import io.element.android.features.social.api.HavenAppPromptsHost
import io.element.android.features.social.api.HavenAppRemovalDialogs
import io.element.android.features.social.api.HavenAppsService
import io.element.android.features.social.api.findFor
import io.element.android.features.social.api.gameSaveSlot
import io.element.android.features.social.api.movesWith
import io.element.android.features.social.api.rememberHavenAppPrompts
import io.element.android.features.social.api.rememberHavenAppRemoval
import io.element.android.features.social.api.savesWith
import io.element.android.features.social.api.settingsOf
import io.element.android.features.social.api.targetRoom
import io.element.android.features.widgets.api.AppPopouts
import io.element.android.features.widgets.api.GameAppAdder
import io.element.android.features.widgets.api.GameInMessage
import io.element.android.features.widgets.api.PopoutHost
import io.element.android.features.widgets.api.PopoutTarget
import io.element.android.features.widgets.api.WidgetsEntryPoint
import io.element.android.features.widgets.api.isWebxdcFile
import io.element.android.features.widgets.api.webxdcFallbackName
import io.element.android.features.widgets.api.webxdcGameId
import io.element.android.features.widgets.impl.R
import io.element.android.features.widgets.impl.apps.HavenRooms
import io.element.android.features.widgets.impl.apps.OpenApps
import io.element.android.features.widgets.impl.apps.OpenElsewhere
import io.element.android.features.widgets.impl.apps.PopoutFrame
import io.element.android.features.widgets.impl.apps.letterTaskIcon
import io.element.android.features.widgets.impl.apps.taskIcon
import io.element.android.libraries.architecture.NodeInputs
import io.element.android.libraries.architecture.callback
import io.element.android.libraries.architecture.inputs
import io.element.android.libraries.designsystem.components.button.BackButton
import io.element.android.libraries.designsystem.theme.components.Button
import io.element.android.libraries.designsystem.theme.components.CircularProgressIndicator
import io.element.android.libraries.designsystem.theme.components.DropdownMenu
import io.element.android.libraries.designsystem.theme.components.DropdownMenuItem
import io.element.android.libraries.designsystem.theme.components.Icon
import io.element.android.libraries.designsystem.theme.components.IconButton
import io.element.android.libraries.designsystem.theme.components.Scaffold
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.designsystem.theme.components.TextButton
import io.element.android.libraries.designsystem.theme.components.TopAppBar
import io.element.android.libraries.designsystem.utils.OnLifecycleEvent
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.parcelize.Parcelize
import okhttp3.OkHttpClient
import org.json.JSONObject
import timber.log.Timber

/** The game's file, read. */
private class LoadedGame(val name: String, val flash: Boolean, val gameId: String, val archive: WebxdcArchive, val message: GameMessage?)

private sealed interface LoadState {
    data object Loading : LoadState
    class Problem(val title: Int?, val message: Int, val retry: Boolean = false) : LoadState
    class Loaded(val game: LoadedGame) : LoadState
}

private sealed interface RunState {
    data object Starting : RunState
    class Problem(val title: Int?, val message: Int, val retry: Boolean = false) : RunState
    class Running(val game: LoadedGame, val session: WebxdcSession, val details: WebxdcDetails, val saveSlot: String) : RunState
}

private enum class SaveState { Idle, Saving, Saved, Failed }

private enum class PlaceMenu { Saves, Moves }

/**
 * A webxdc game, like Haven Desktop's, played in a sandbox (see WebxdcSandbox): one of the user's Apps, or a
 * .xdc file message (or a Flash .swf one, in a build with Ruffle: see WebxdcFlash). Played from its message, its moves are
 * in the room and its save in the player's account. Played from Apps, they're where the player chose, in the "..." menu.
 * Can be popped out into a window of its own.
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
    private val files: GameFiles,
    private val saves: WebxdcSaves,
    private val storage: GameStorage,
    private val manager: GameManager,
    private val rooms: HavenRooms,
    private val adder: GameAppAdder,
    private val openApps: OpenApps,
    private val popouts: AppPopouts,
) : Node(buildContext, plugins = plugins) {
    sealed interface Inputs : NodeInputs, Parcelable {
        @Parcelize
        data class Message(val roomId: RoomId, val eventId: EventId) : Inputs

        @Parcelize
        data class App(val appId: String) : Inputs
    }

    private val inputs = inputs<Inputs>()
    private val callback: WidgetsEntryPoint.Callback = callback()

    /** The window it's in, when it has one of its own. */
    private val popout: PopoutHost? = plugins.filterIsInstance<PopoutHost>().firstOrNull()
    private val owner = OpenApps.Owner(
        target = when (val i = inputs) {
            is Inputs.Message -> PopoutTarget.GameMessage(i.roomId, i.eventId)
            is Inputs.App -> PopoutTarget.App(i.appId, isGame = true)
        },
        isPopout = popout != null,
    )

    @Composable
    override fun View(modifier: Modifier) {
        val scope = rememberCoroutineScope()
        val viewContext = LocalContext.current
        var menuOpen by remember { mutableStateOf(false) }
        var saveState by remember { mutableStateOf(SaveState.Idle) }
        var closing by remember { mutableStateOf(false) }
        var paused by remember { mutableStateOf(false) }
        var attempt by remember { mutableIntStateOf(0) }
        val prompts = rememberHavenAppPrompts()
        val gameApps by appsService.gameApps.collectAsState()
        val allSettings by appsService.appSettings.collectAsState()
        val message = inputs as? Inputs.Message
        val appId = (inputs as? Inputs.App)?.appId
        val app = appId?.let { id -> gameApps.firstOrNull { it.id == id }?.app }
        val settings = appId?.let { allSettings[it] } ?: AppSettings()
        // Removed from Apps: nothing left to show
        var hadApp by remember { mutableStateOf(false) }
        LaunchedEffect(app == null) {
            if (app != null) hadApp = true else if (appId != null && hadApp) callback.onDone()
        }

        val load by produceState<LoadState>(LoadState.Loading, attempt, appId != null && app == null) {
            value = LoadState.Loading
            value = when {
                message != null -> load(message)
                app != null -> load(app)
                else -> return@produceState
            }
        }
        val game = (load as? LoadState.Loaded)?.game
        // As opening it says it is, so learning that doesn't start it again
        val openApp = app?.let { a -> game?.let { a.copy(usesMoves = if (a.flash) a.usesMoves else a.usesMoves ?: it.archive.usesMoves, saveKey = it.archive.saveKey) } ?: a }
        val movesPlace = message?.let { GameMoves.Room(it.roomId.value, it.eventId.value) } ?: openApp?.movesWith(settings) ?: GameMoves.None
        val savesPlace = if (message != null) GameSaves.Account else savesWith(settings)

        // By its save: the same game can be open from its message and from Apps
        val claim = openApps.claim(game?.let { gameSaveSlot(it.archive.saveKey, savesPlace) }, owner)

        // The page relaying the game's messages; set once it has sent one.
        val replyProxy = remember { arrayOfNulls<JavaScriptReplyProxy>(1) }
        val currentApp by rememberUpdatedState(openApp)
        val running = remember { arrayOfNulls<WebxdcSession>(1) }
        val pause = remember {
            object : GamePause {
                override suspend fun flush() {
                    running[0]?.saveNow()
                }

                override suspend fun stop() {
                    running[0]?.let {
                        it.saveNow()
                        it.settle()
                        it.stop()
                    }
                    paused = true
                }

                override suspend fun whilePaused(change: suspend () -> Unit) {
                    stop()
                    try {
                        change()
                    } finally {
                        paused = false
                    }
                }
            }
        }
        val run by produceState<RunState>(RunState.Starting, game, movesPlace, savesPlace, paused, attempt, claim.isHeld) {
            value = RunState.Starting
            if (game == null || paused || !claim.isHeld) return@produceState
            val moves = manager.startMoves(movesPlace, game.archive.saveKey, game.name)
            var session: WebxdcSession? = null
            replyProxy[0] = null
            try {
                if (savesPlace is GameSaves.Room && rooms.isIn(savesPlace.roomId) == false) {
                    value = RunState.Problem(R.string.games_save_left_title, R.string.games_save_left_text)
                    return@produceState
                }
                saves.whenSaved(game.archive.saveKey)
                val save = saves.load(game.archive.saveKey, savesPlace)
                moves.start()
                val room = (moves as? RoomMoves)?.room
                val selfAddr = matrixClient.sessionId.value
                session = WebxdcSession(
                    scope = scope,
                    moves = moves,
                    saves = saves,
                    saveKey = game.archive.saveKey,
                    savesPlace = savesPlace,
                    name = game.name,
                    save = save,
                    post = { replyProxy[0]?.postMessage(it.toString()) },
                    onSendFailed = { full ->
                        val text = when {
                            full -> R.string.games_moves_full
                            movesPlace is GameMoves.Room -> R.string.webxdc_send_failed
                            else -> R.string.games_moves_not_kept
                        }
                        Toast.makeText(context, text, Toast.LENGTH_LONG).show()
                    },
                    onUnkeptMove = { local ->
                        currentApp?.takeUnless { it.flash }?.let { current ->
                            scope.launch {
                                manager.offerToKeepMoves(current, local, prompts, pause)
                            }
                        }
                    },
                    realtime = (movesPlace as? GameMoves.Room)?.let { place ->
                        room?.let { WebxdcRealtime(scope, matrixClient, it, EventId(place.eventId), okHttpClient) }
                    },
                )
                running[0] = session
                value = RunState.Running(
                    game = game,
                    session = session,
                    details = WebxdcDetails(
                        token = newWebxdcToken(),
                        selfAddr = selfAddr,
                        selfName = room?.userDisplayName(matrixClient.sessionId)?.getOrNull()
                            ?: matrixClient.userProfile.value.displayName
                            ?: selfAddr,
                    ),
                    saveSlot = gameSaveSlot(game.archive.saveKey, savesPlace),
                )
                awaitCancellation()
            } catch (e: CancellationException) {
                throw e
            } catch (e: GameUnavailableException) {
                value = if (message != null) {
                    RunState.Problem(null, R.string.webxdc_not_joined)
                } else {
                    RunState.Problem(R.string.games_moves_left_title, R.string.games_moves_left_text)
                }
            } catch (e: Exception) {
                Timber.w(e, "webxdc: couldn't start a game")
                value = RunState.Problem(null, R.string.games_data_unreadable, retry = true)
            } finally {
                if (running[0] === session) running[0] = null
                session?.stop() ?: moves.stop()
            }
        }
        // Not for the one that was paused: it has been stopped
        val ready = (run as? RunState.Running)?.takeIf { !paused }

        if (app != null && game != null) {
            LaunchedEffect(game) { learn(app, game) }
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
        val name = app?.name ?: game?.name ?: stringResource(R.string.webxdc_game)
        val saveButton: @Composable () -> Unit = {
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
            }
        }
        val content: @Composable () -> Unit = {
            Box(Modifier.fillMaxSize()) {
                val loadState = load
                val runState = run
                val elsewhere = claim.elsewhere
                when {
                    elsewhere != null -> OpenElsewhere(onShow = { popouts.open(viewContext, matrixClient.sessionId, elsewhere) })
                    loadState is LoadState.Problem -> Problem(
                        title = loadState.title?.let { stringResource(it) },
                        text = stringResource(loadState.message, app?.name ?: name, app?.origin?.roomName ?: stringResource(R.string.games_its_room)),
                        onRetry = if (loadState.retry) ({ attempt += 1 }) else null,
                    )
                    runState is RunState.Problem && !paused -> Problem(
                        title = runState.title?.let { stringResource(it) },
                        text = stringResource(runState.message, name),
                        onRetry = if (runState.retry) ({ attempt += 1 }) else null,
                        action = if (runState.title == R.string.games_save_left_title && openApp != null) {
                            stringResource(R.string.games_use_account_save) to { scope.launch { manager.switchSaves(openApp, GameSaves.Account, prompts, pause) } }
                        } else {
                            null
                        },
                    )
                    ready != null -> key(ready) { GameWebView(ready, onReplyProxy = { replyProxy[0] = it }) }
                    else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                }
            }
        }
        if (popout != null) {
            val icon by produceState<Bitmap?>(null, game, app?.icon, name) { value = withContext(Dispatchers.Default) { taskIconOf(game, app, name) } }
            LaunchedEffect(name, icon) { icon?.let { popout.describe(name, it) } }
            PopoutFrame(
                title = name,
                icon = icon,
                hideSystemBars = true,
                keepMenu = menuOpen || saveState == SaveState.Saving,
                // So that closing it then loses nothing
                onMenuShown = { scope.launch { ready?.session?.saveNow() } },
                onClose = ::close,
                actions = {
                    saveButton()
                    GameMenu(openApp, settings, game, prompts, pause, onOpenChange = { menuOpen = it })
                },
                modifier = modifier,
                content = content,
            )
        } else {
            BackHandler { close() }
            Scaffold(
                modifier = modifier,
                topBar = {
                    TopAppBar(
                        titleStr = name,
                        navigationIcon = { BackButton(onClick = ::close) },
                        actions = {
                            saveButton()
                            if (ready != null) {
                                IconButton(
                                    onClick = {
                                        if (!closing) {
                                            closing = true
                                            scope.launch {
                                                // Saved and stopped first: it goes on in the window from there
                                                pause.stop()
                                                popouts.open(viewContext, matrixClient.sessionId, owner.target)
                                                callback.onDone()
                                            }
                                        }
                                    },
                                ) {
                                    Icon(CompoundIcons.PopOut(), contentDescription = stringResource(R.string.popout_open))
                                }
                            }
                            GameMenu(openApp, settings, game, prompts, pause, onOpenChange = {})
                        },
                    )
                },
            ) { padding ->
                Box(Modifier.padding(padding)) { content() }
            }
        }
        HavenAppPromptsHost(prompts)
    }

    /** What the window of the game is shown with in the app switcher. */
    private fun taskIconOf(game: LoadedGame?, app: GameApp?, name: String): Bitmap {
        val bytes = game?.archive?.icon
            ?: app?.icon?.takeIf { it.startsWith("data:image/") && ";base64," in it }?.let { runCatching { Base64.decode(it.substringAfter(','), Base64.DEFAULT) }.getOrNull() }
        return bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }?.let(::taskIcon) ?: letterTaskIcon(name)
    }

    private fun readArchive(flash: Boolean, file: File, name: String): WebxdcArchive =
        if (flash) readFlashArchive(context, file, name) else WebxdcArchive.read(file)

    /** Reads a game, from its file. */
    private suspend fun loading(read: suspend () -> LoadedGame): LoadState {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return LoadState.Problem(null, R.string.webxdc_unsupported)
        return try {
            LoadState.Loaded(withContext(Dispatchers.IO) { read() })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "webxdc: couldn't open a game")
            when (e) {
                is GameUnavailableException -> when (e.problem) {
                    GameProblem.Left -> LoadState.Problem(R.string.games_left_title, R.string.games_left_text)
                    GameProblem.Deleted -> LoadState.Problem(R.string.games_deleted_title, R.string.games_deleted_text)
                    GameProblem.Missing -> LoadState.Problem(R.string.games_missing_title, R.string.games_missing_text, retry = true)
                    GameProblem.Download -> LoadState.Problem(null, R.string.webxdc_download_failed, retry = true)
                }
                is FlashPlayerException -> LoadState.Problem(null, R.string.webxdc_player_failed, retry = true)
                is WebxdcArchiveException -> LoadState.Problem(null, R.string.webxdc_failed)
                else -> LoadState.Problem(null, R.string.webxdc_download_failed, retry = true)
            }
        }
    }

    private suspend fun load(inputs: Inputs.Message): LoadState = loading {
        val message = files.message(inputs.roomId.value, inputs.eventId.value)
        val fileName = message.file.filename
        val mimeType = message.file.info?.mimetype
        // A Flash movie (in a build with Ruffle) is packaged with the Flash player, to play like a webxdc game.
        val flash = !isWebxdcFile(fileName, mimeType)
        val fallbackName = webxdcFallbackName(fileName) ?: fileName
        val file = File.createTempFile("game", null, context.cacheDir)
        try {
            files.download(message.file.source, mimeType, fileName, file)
            val archive = readArchive(flash, file, fallbackName)
            LoadedGame(archive.name ?: fallbackName, flash, webxdcGameId(inputs.roomId.value, inputs.eventId.value), archive, message)
        } finally {
            file.delete()
        }
    }

    // In the user's apps, a game is the same one wherever its file came from
    private suspend fun load(app: GameApp): LoadState = loading {
        val archive = files.withFile(app) { readArchive(app.flash, it, app.name) }
        LoadedGame(app.name, app.flash, archive.saveKey, archive, null)
    }

    /** Keeps what's learned about a game by opening it: what it's known by, and where else its file is. */
    private suspend fun learn(app: GameApp, game: LoadedGame) {
        val saveKey = game.archive.saveKey
        val usesMoves = !app.flash && game.archive.usesMoves
        val result = if (app.bundled) {
            val known = appsService.settingsOf(app.id)
            if (known.saveKey == saveKey && known.usesMoves == usesMoves) return
            appsService.changeSettings(app.id) { it.copy(saveKey = saveKey, usesMoves = usesMoves) }
        } else {
            if (app.saveKey == saveKey && app.usesMoves == usesMoves) return
            // A game from an old link to its message: from now on, only an encrypted one needs the message
            val source = app.source
            val message = if (source is GameSource.Event) runCatching { files.message(source.roomId, source.eventId) }.getOrNull() else null
            appsService.updateGameApp(app.id) {
                it.copy(
                    saveKey = saveKey,
                    usesMoves = usesMoves,
                    fileName = message?.file?.filename ?: it.fileName,
                    mimeType = message?.file?.info?.mimetype ?: it.mimeType,
                    size = message?.file?.info?.size ?: it.size,
                    source = message?.plainUrl?.let { url -> GameSource.Mxc(url) } ?: it.source,
                )
            }
        }
        result.onFailure { Timber.w(it, "webxdc: couldn't update a game app") }
    }

    /** The top bar's menu: where the game's save and moves are, the way to its room, resetting it, and its place in Apps. */
    @Composable
    private fun GameMenu(app: GameApp?, settings: AppSettings, game: LoadedGame?, prompts: HavenAppPrompts, pause: GamePause, onOpenChange: (Boolean) -> Unit) {
        val scope = rememberCoroutineScope()
        var expanded by remember { mutableStateOf(false) }
        var placeMenu by remember { mutableStateOf<PlaceMenu?>(null) }
        var busy by remember { mutableStateOf(false) }
        LaunchedEffect(expanded, placeMenu, busy) { onOpenChange(expanded || placeMenu != null || busy) }
        val gameApps by appsService.gameApps.collectAsState()
        val appsDisabled = appsService.appPreferences.collectAsState().value.disabled
        val removal = rememberHavenAppRemoval(appsService)
        HavenAppRemovalDialogs(removal)
        val message = inputs as? Inputs.Message
        val added = if (message != null) {
            gameApps.map { it.app }.filter { !it.bundled }.findFor(message.roomId.value, message.eventId.value, game?.message?.plainUrl, game?.archive?.saveKey)
        } else {
            app
        }
        fun change(action: suspend () -> Unit) {
            if (busy) return
            busy = true
            scope.launch {
                try {
                    action()
                } finally {
                    busy = false
                }
            }
        }
        Box {
            IconButton(onClick = { expanded = true }) {
                Icon(CompoundIcons.OverflowVertical(), contentDescription = stringResource(R.string.widgets_more))
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                if (app != null) {
                    val saveLabel by produceState("", settings) { value = manager.describe(manager.savesOf(app)) }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.games_save_menu, saveLabel)) },
                        enabled = !busy,
                        onClick = {
                            expanded = false
                            placeMenu = PlaceMenu.Saves
                        },
                    )
                    if (!app.flash) {
                        val movesLabel by produceState("", settings, app) { value = manager.describe(manager.movesOf(app)) }
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.games_moves_menu, movesLabel)) },
                            enabled = !busy,
                            onClick = {
                                expanded = false
                                placeMenu = PlaceMenu.Moves
                            },
                        )
                    }
                }
                if (!appsDisabled && message != null && game?.message != null && added == null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.widgets_add_to_apps)) },
                        enabled = !busy,
                        onClick = {
                            expanded = false
                            val file = game.message.file
                            change {
                                adder.add(
                                    GameInMessage(
                                        roomId = message.roomId.value,
                                        roomName = matrixClient.getRoom(message.roomId)?.use { it.info().name },
                                        eventId = message.eventId.value,
                                        source = file.source,
                                        fileName = file.filename,
                                        mimeType = file.info?.mimetype,
                                        size = file.info?.size,
                                    ),
                                    prompts,
                                )
                            }
                        },
                    )
                }
                val target = message?.let { AppTarget(it.roomId.value, it.eventId.value, null) }
                    ?: app?.let { HavenAppItem.Game(it).targetRoom(settings) }
                if (target != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.widgets_go_to_room)) },
                        onClick = {
                            expanded = false
                            scope.launch {
                                pause.flush()
                                callback.navigateToRoom(RoomId(target.roomId), target.eventId?.let(::EventId))
                            }
                        },
                    )
                }
                if (app != null) {
                    val changes by storage.changes.collectAsState()
                    val canReset by produceState(false, settings, changes) { value = storage.inUse(app).isNotEmpty() }
                    if (canReset) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.games_reset)) },
                            enabled = !busy,
                            onClick = {
                                expanded = false
                                change { manager.reset(app, prompts, pause) }
                            },
                        )
                    }
                }
                if (!appsDisabled && added != null && !added.bundled) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.widgets_remove_from_apps), color = ElementTheme.colors.textCriticalPrimary) },
                        enabled = !busy,
                        onClick = {
                            expanded = false
                            // Stopped first: a game left running would write its save back
                            removal.request(HavenAppItem.Game(added), before = { if (app != null) pause.stop() })
                        },
                    )
                }
            }
        }
        if (app != null) {
            when (placeMenu) {
                PlaceMenu.Saves -> GameSavesSheet(manager, app, onDismiss = { placeMenu = null }) { action -> change { action(prompts, pause) } }
                PlaceMenu.Moves -> GameMovesSheet(manager, app, onDismiss = { placeMenu = null }) { action -> change { action(prompts, pause) } }
                null -> Unit
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Composable
    private fun GameWebView(ready: RunState.Running, onReplyProxy: (JavaScriptReplyProxy) -> Unit) {
        val isLight = ElementTheme.isLightTheme
        // Left for another app: it's paused, and goes on when it's back
        var webView by remember { mutableStateOf<WebView?>(null) }
        OnLifecycleEvent { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> webView?.onPause()
                Lifecycle.Event.ON_START -> webView?.onResume()
                else -> Unit
            }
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
                        gameId = ready.game.gameId,
                        archive = ready.game.archive,
                        details = ready.details,
                        session = ready.session,
                        saveSlot = ready.saveSlot,
                    )
                    WebViewCompat.addWebMessageListener(this, BRIDGE, setOf(HOST_ORIGIN)) { _, message, _, isMainFrame, replyProxy ->
                        if (!isMainFrame) return@addWebMessageListener
                        onReplyProxy(replyProxy)
                        val json = message.data?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return@addWebMessageListener
                        ready.session.handle(json)
                    }
                    loadUrl("$HOST_ORIGIN/")
                    webView = this
                }
            },
            onRelease = { it.destroy() },
        )
    }

    @Composable
    private fun Problem(title: String?, text: String, onRetry: (() -> Unit)?, action: Pair<String, () -> Unit>? = null) {
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            title?.let { Text(it, style = ElementTheme.typography.fontHeadingSmMedium, textAlign = TextAlign.Center, color = ElementTheme.colors.textPrimary) }
            Text(text, textAlign = TextAlign.Center, color = ElementTheme.colors.textSecondary)
            action?.let { (label, onClick) -> Button(text = label, onClick = onClick) }
            onRetry?.let { Button(text = stringResource(R.string.games_try_again), onClick = it) }
        }
    }

    private companion object {
        /** The relay object the host page gets (see WebxdcSandboxClient's host page). */
        const val BRIDGE = "havenXdc"
    }
}

