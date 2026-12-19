/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.data

import android.content.Context
import io.element.android.features.social.api.AppSettings
import io.element.android.features.social.api.GameApp
import io.element.android.features.social.api.GameMoves
import io.element.android.features.social.api.GameSource
import io.element.android.features.social.api.HavenAccountDataStore
import io.element.android.features.social.api.HavenGameData
import io.element.android.features.social.api.WidgetApp
import io.element.android.features.social.api.WidgetRoom
import io.element.android.features.social.api.movesWith
import io.element.android.features.social.api.newWidgetAppId
import io.element.android.features.social.api.roomIdWith
import io.element.android.features.social.api.saveKeyWith
import io.element.android.features.social.api.settingsOf
import io.element.android.features.social.api.widgetNeedsRoom
import io.element.android.features.social.api.widgetOrigin
import io.element.android.features.social.api.widgetTemplate
import io.element.android.features.social.api.widgetUsesRoomId
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.features.social.api.HavenAppPreferences
import java.util.concurrent.atomic.AtomicBoolean
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.SingleIn
import io.element.android.features.social.api.HavenAppItem
import io.element.android.features.social.api.HavenAppsService
import io.element.android.features.social.impl.msc.HavenAccountData
import io.element.android.features.social.impl.msc.optStringOrNull
import io.element.android.features.social.impl.msc.toStringList
import io.element.android.libraries.di.CacheDirectory
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.SessionCoroutineScope
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.roomlist.awaitRoomListLoaded
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.media.MediaSource
import io.element.android.libraries.matrix.api.room.havenStateEventRaw
import io.element.android.services.appnavstate.api.AppForegroundStateService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.security.MessageDigest
import kotlin.time.Duration.Companion.seconds

/**
 * Pinned apps, widget apps and game apps, in account data shared with Haven Desktop (see HavenAppsCodec), and the apps
 * bundled with Haven (see BundledApps).
 *
 * The lists, and the widgets' icons, are also saved to the cache directory, so after a restart the pinned apps and their
 * icons show straight away (from the saved copy, without waiting for the session or the network) and are then brought
 * up to date from the account data.
 */
@SingleIn(SessionScope::class)
@ContributesBinding(SessionScope::class)
class DefaultHavenAppsService(
    private val matrixClient: MatrixClient,
    @SessionCoroutineScope private val sessionScope: CoroutineScope,
    socialRepository: SocialRepository,
    socialTimelineStore: SocialTimelineStore,
    @CacheDirectory cacheDirectory: File,
    private val accountData: HavenAccountDataStore,
    private val lazyGameData: Lazy<HavenGameData>,
    @ApplicationContext context: Context,
    appForegroundStateService: AppForegroundStateService,
) : HavenAppsService {
    private val bundled = BundledApps.read(context)
    override val gameData: HavenGameData get() = lazyGameData.value

    /** The lists before these, for an account not converted yet. */
    @Volatile private var oldWidgets: JSONObject? = null
    @Volatile private var oldGames: JSONObject? = null
    private val cacheDir = File(cacheDirectory, "haven_apps")
    private val iconDir = File(cacheDir, "icons")
    private val savedFile = File(cacheDir, sha(matrixClient.sessionId.value) + ".json")

    /** The account data, as last read or written (what the saved copy holds). */
    @Volatile private var widgetsContent: JSONObject? = null
    @Volatile private var gamesContent: JSONObject? = null
    @Volatile private var settingsContent: JSONObject? = null
    private val _pinnedAppIds = MutableStateFlow<List<String>>(emptyList())
    override val pinnedAppIds: StateFlow<List<String>> = _pinnedAppIds.asStateFlow()

    private val _widgetApps = MutableStateFlow<List<HavenAppItem.Widget>>(emptyList())
    override val widgetApps: StateFlow<List<HavenAppItem.Widget>> = _widgetApps.asStateFlow()

    override fun bundledCopyOf(url: String): HavenAppItem.Widget? = bundled.widgets.firstOrNull { it.isCopyOf(url) }?.toItem()

    private val _gameApps = MutableStateFlow<List<HavenAppItem.Game>>(emptyList())
    override val gameApps: StateFlow<List<HavenAppItem.Game>> = _gameApps.asStateFlow()

    private val _appSettings = MutableStateFlow<Map<String, AppSettings>>(emptyMap())
    override val appSettings: StateFlow<Map<String, AppSettings>> = _appSettings.asStateFlow()

    private val _appPreferences = MutableStateFlow(HavenAppPreferences())
    override val appPreferences: StateFlow<HavenAppPreferences> = _appPreferences.asStateFlow()

    init {
        // The saved copy first (a small file, read here so the very first frame already has the pinned apps)...
        readSaved()
        sessionScope.launch {
            // ...then the account data, when there is some (none yet means "not synced yet", so the saved copy stays)
            if (!readAccountData()) {
                // Couldn't reach the server either (offline): the first sync brings the account data
                matrixClient.awaitRoomListLoaded()
                readAccountData()
            }
            save()
            syncWidgetRoomsFirst()
            refreshFromRooms()
            cacheIcons()
        }
        // Created with the home screen: find and load the Social rooms ahead of time, so the Feed, Groups and Profile
        // are ready when the Social app is opened.
        sessionScope.launch {
            // Not until the room list's first sync is in: on a fresh cache every Social room is still unknown, and
            // subscribing to them all (plus the feed's own sync) on top of that first sync could leave it stuck.
            matrixClient.awaitRoomListLoaded()
            socialRepository.refreshSocialRooms()
            // One sliding sync request for the feed rooms' latest posts (no room timelines are opened for this).
            socialTimelineStore.prefetchFeed(socialRepository.feedRooms.value.map { it.roomId })
        }
        // Switching between this device's own settings and the shared ones (see HavenAccountDataStore.deviceOnly)
        sessionScope.launch {
            accountData.deviceOnly.drop(1).collect { if (readAccountData()) save() }
        }
        // What Haven Desktop or another device changes (pinning an app, say) shows as soon as the sync brings it. The SDK can't
        // tell us when custom account data changes, so while the app is in the foreground the session's store is looked at
        // (no request to the server) for a change.
        sessionScope.launch {
            var seen: List<String?>? = null
            appForegroundStateService.isInForeground.collectLatest { inForeground ->
                while (inForeground) {
                    val now = WATCHED_ACCOUNT_DATA.map { matrixClient.getAccountData(it).getOrNull() }
                    if (seen != null && now != seen && readAccountData()) save()
                    seen = now
                    delay(WATCH_INTERVAL)
                }
            }
        }
    }

    /**
     * After clearing the cache, the widget and game apps' rooms are synced ahead of the rest, so the apps open straight
     * away (the bar shows them already: everything it needs is in the account data).
     */
    private suspend fun syncWidgetRoomsFirst() {
        val rooms = _widgetApps.value.flatMap { listOfNotNull(it.app.roomIdWith(settingsOf(it.id)), it.app.linked?.roomId) } +
            _gameApps.value.mapNotNull { (it.app.movesWith(settingsOf(it.id)) as? GameMoves.Room)?.roomId }
        val unknown = rooms.distinct()
            .mapNotNull { runCatching { RoomId(it) }.getOrNull() }
            .filter { roomId -> matrixClient.getRoom(roomId)?.use { true } != true }
        if (unknown.isNotEmpty()) matrixClient.roomListService.subscribeToVisibleRooms(unknown)
    }

    private val refreshing = AtomicBoolean(false)
    @Volatile private var lastRefresh = 0L

    override fun refresh() {
        val now = System.currentTimeMillis()
        if (now - lastRefresh < REFRESH_INTERVAL_MS || !refreshing.compareAndSet(false, true)) return
        lastRefresh = now
        sessionScope.launch {
            try {
                if (readAccountData()) save()
                refreshFromRooms()
                cacheIcons()
            } finally {
                refreshing.set(false)
            }
        }
    }

    /**
     * Keeps widget apps in step with their rooms, like Haven Desktop (its useWidgetAppsWatcher and widgetUpdates):
     *  - a change to the copy a widget was added from is taken when the same account (or the user) made it, and it's still
     *    loaded from the same site. Others are asked about on the widget's page;
     *  - a widget the user removed from the room its app runs in goes on without a room.
     */
    private suspend fun refreshFromRooms() {
        val me = matrixClient.sessionId.value
        val apps = _widgetApps.value.map { it.app }
        val rooms = apps.flatMap { listOfNotNull(it.linked?.roomId, it.roomIdWith(settingsOf(it.id))) }.distinct()
        for (roomId in rooms) {
            val room = runCatching { RoomId(roomId) }.getOrNull()?.let { matrixClient.getRoom(it) } ?: continue
            // Widgets aren't in what sliding sync stores for a room, so they come from the server
            val state = room.use { it.havenFetchState(listOf(HavenAppsCodec.LEGACY_WIDGET_TYPE to "*")).getOrNull() } ?: continue
            val widgets = state.mapNotNull { runCatching { JSONObject(it) }.getOrNull() }
                .filter { it.optString("type") == HavenAppsCodec.LEGACY_WIDGET_TYPE }
            for (app in apps) {
                if (app.linked?.roomId == roomId) followCopy(app, widgets, me)
                if (app.roomIdWith(settingsOf(app.id)) == roomId) followRemoval(app, roomId, widgets, me)
            }
        }
    }

    private suspend fun followCopy(app: WidgetApp, widgets: List<JSONObject>, me: String) {
        val event = widgets.firstOrNull { it.optString("state_key") == app.linked?.widgetId } ?: return
        val content = HavenAppsCodec.widgetContent(event.optJSONObject("content"))?.takeIf { it.optString("url").isNotEmpty() } ?: return
        val before = JSONObject(app.contentJson)
        val sender = event.optString("sender")
        val origin = widgetOrigin(before.optString("url"))
        if (jsonEquals(before, content) || origin == null || widgetOrigin(content.optString("url")) != origin) return
        if (sender != app.sender && sender != me) return
        updateWidgetApp(app.id) { it.copy(contentJson = content.toString(), sender = sender) }
            .onFailure { Timber.w(it, "Couldn't update a widget app") }
    }

    private suspend fun followRemoval(app: WidgetApp, roomId: String, widgets: List<JSONObject>, me: String) {
        // One that can't do without a room: its page asks for another
        if (widgetNeedsRoom(JSONObject(app.contentJson).optString("type"))) return
        val template = JSONObject(app.contentJson).optString("url")
        fun urlOf(event: JSONObject) = event.optJSONObject("content")?.optStringOrNull("url")
        fun isLinked(event: JSONObject) = app.linked?.roomId == roomId && app.linked?.widgetId == event.optString("state_key")
        if (widgets.any { event -> urlOf(event)?.let { widgetTemplate(it) == template || isLinked(event) } == true }) return
        val removed = widgets.any { event ->
            val previous = event.optJSONObject("unsigned")?.optJSONObject("prev_content")?.optStringOrNull("url")
            event.optString("sender") == me && urlOf(event) == null &&
                (if (previous != null) widgetTemplate(previous) == template else isLinked(event))
        }
        if (removed) {
            changeSettings(app.id) { it.copy(room = WidgetRoom.NoRoom) }
                .onFailure { Timber.w(it, "Couldn't take a removed widget's app out of its room") }
        }
    }

    /** Whether two JSON values are the same, whatever order their keys are in. */
    private fun jsonEquals(a: Any?, b: Any?): Boolean = when {
        a is JSONObject && b is JSONObject -> a.length() == b.length() && a.keys().asSequence().all { b.has(it) && jsonEquals(a.opt(it), b.opt(it)) }
        a is JSONArray && b is JSONArray -> a.length() == b.length() && (0 until a.length()).all { jsonEquals(a.opt(it), b.opt(it)) }
        a is Number && b is Number -> a.toDouble() == b.toDouble()
        else -> a == b
    }

    /** Returns whether it could all be read (from the session's store, or else from the server). */
    private suspend fun readAccountData(): Boolean {
        val pinned = accountData.read(HavenAccountData.PINNED_APPS)
            .onSuccess { content -> content?.let { _pinnedAppIds.value = it.optJSONArray("pinned").toStringList() } }
        val widgets = accountData.read(HavenAccountData.APPS_WIDGETS)
        val games = accountData.read(HavenAccountData.APPS_GAMES)
        val settings = accountData.read(HavenAccountData.APP_SETTINGS)
        // The lists before these only matter until these are first written
        var oldRead = true
        if (widgets.isSuccess && widgets.getOrNull()?.optJSONArray("widgets") == null) {
            accountData.read(HavenAccountData.WIDGET_APPS).onSuccess { oldWidgets = it }.onFailure { oldRead = false }
        }
        if (games.isSuccess && games.getOrNull()?.optJSONArray("games") == null) {
            accountData.read(HavenAccountData.GAME_APPS).onSuccess { oldGames = it }.onFailure { oldRead = false }
        }
        if (oldRead) {
            settings.onSuccess { settingsContent = it }
            widgets.onSuccess { widgetsContent = it }
            games.onSuccess { gamesContent = it }
            publish()
        }
        accountData.read(HavenAccountData.APP_PREFERENCES).onSuccess { content -> _appPreferences.value = preferencesFrom(content) }
        return pinned.isSuccess && widgets.isSuccess && games.isSuccess && settings.isSuccess && oldRead
    }

    /** Shows what the account data holds. */
    private fun publish() {
        val ids = settingsContent?.optJSONObject("apps")?.keys()?.asSequence()?.toList().orEmpty()
        _appSettings.value = ids.associateWith { HavenAppsCodec.settings(settingsContent, it) }
        _widgetApps.value = (bundled.widgets + HavenAppsCodec.storedWidgets(widgetsContent, oldWidgets).mapNotNull(HavenAppsCodec::widget)).map { it.toItem() }
        val added = HavenAppsCodec.storedGames(gamesContent, oldGames).mapNotNull(HavenAppsCodec::game)
        _gameApps.value = (bundledNotAdded(added) + added).map { HavenAppItem.Game(it) }
    }

    /** The bundled games, without those the user has in their apps already. */
    private fun bundledNotAdded(added: List<GameApp>): List<GameApp> = bundled.games.filter { game ->
        val saveKey = game.saveKeyWith(HavenAppsCodec.settings(settingsContent, game.id))
        added.none { saveKey != null && it.saveKey == saveKey || game.source is GameSource.Mxc && it.source == game.source }
    }

    /** Changes the stored widgets. [change] returns null to leave them as they are. */
    private suspend fun changeWidgets(change: (List<Any?>) -> List<Any?>?): Result<Unit> {
        // Read before the change: an account not converted yet starts from its old list
        val old = accountData.read(HavenAccountData.WIDGET_APPS).getOrElse { return Result.failure(it) }
        return accountData.change(HavenAccountData.APPS_WIDGETS) { content ->
            change(HavenAppsCodec.storedWidgets(content, old))?.let { HavenAppsCodec.withList(content, "widgets", it) }
        }.map {
            oldWidgets = old
            widgetsContent = it
            publish()
            save()
        }
    }

    private suspend fun changeGames(change: (List<Any?>) -> List<Any?>?): Result<Unit> {
        val old = accountData.read(HavenAccountData.GAME_APPS).getOrElse { return Result.failure(it) }
        return accountData.change(HavenAccountData.APPS_GAMES) { content ->
            change(HavenAppsCodec.storedGames(content, old))?.let { HavenAppsCodec.withList(content, "games", it) }
        }.map {
            oldGames = old
            gamesContent = it
            publish()
            save()
        }
    }

    private fun readSaved() {
        runCatching {
            if (!savedFile.exists()) return@runCatching
            val saved = JSONObject(savedFile.readText())
            _pinnedAppIds.value = saved.optJSONArray("pinned").toStringList()
            widgetsContent = saved.optJSONObject("apps_widgets")
            gamesContent = saved.optJSONObject("apps_games")
            settingsContent = saved.optJSONObject("app_settings")
            oldWidgets = saved.optJSONObject("old_widgets")
            oldGames = saved.optJSONObject("old_games")
            _appPreferences.value = preferencesFrom(saved.optJSONObject("preferences"))
        }.onFailure { Timber.w(it, "Couldn't read the saved apps") }
        publish()
    }

    private suspend fun save() = withContext(Dispatchers.IO) {
        runCatching {
            val json = JSONObject()
                .put("pinned", JSONArray(_pinnedAppIds.value))
                .put("apps_widgets", widgetsContent)
                .put("apps_games", gamesContent)
                .put("app_settings", settingsContent)
                .put("old_widgets", oldWidgets)
                .put("old_games", oldGames)
                .put(
                    "preferences",
                    JSONObject().put("disabled", _appPreferences.value.disabled).put("hidden", JSONArray(_appPreferences.value.hidden)),
                )
            cacheDir.mkdirs()
            val tmp = File(savedFile.path + ".tmp")
            tmp.writeText(json.toString())
            if (!tmp.renameTo(savedFile)) {
                savedFile.delete()
                tmp.renameTo(savedFile)
            }
        }.onFailure { Timber.w(it, "Couldn't save the apps") }
    }

    private fun iconFile(avatarUrl: String) = File(iconDir, sha(avatarUrl))

    /** Downloads the icons not saved yet (once each: an icon's mxc URL never changes what it points to). */
    private suspend fun cacheIcons() {
        val missing = _widgetApps.value.mapNotNull { it.avatarUrl }.filter { it.startsWith("mxc://") }.distinct().filter { !iconFile(it).exists() }
        if (missing.isEmpty()) return
        var added = false
        missing.forEach { url ->
            matrixClient.matrixMediaLoader.loadMediaThumbnail(MediaSource(url), ICON_SIZE, ICON_SIZE)
                .onSuccess { bytes ->
                    withContext(Dispatchers.IO) {
                        runCatching {
                            iconDir.mkdirs()
                            val tmp = File(iconFile(url).path + ".tmp")
                            tmp.writeBytes(bytes)
                            tmp.renameTo(iconFile(url))
                            added = true
                        }
                    }
                }
                .onFailure { Timber.w(it, "Couldn't save an app icon") }
        }
        if (added) publish()
    }

    private fun WidgetApp.toItem(): HavenAppItem.Widget {
        val content = JSONObject(contentJson)
        val name = content.optStringOrNull("name")?.trim()?.takeIf { it.isNotEmpty() }
            ?: content.optJSONObject("data")?.optStringOrNull("title")?.trim()?.takeIf { it.isNotEmpty() }
            ?: "Widget"
        val avatarUrl = content.optStringOrNull("avatar_url")?.takeIf { it.startsWith("mxc://") || bundled && it.startsWith("https://") }
        return HavenAppItem.Widget(
            app = this,
            name = name,
            avatarUrl = avatarUrl,
            iconFile = avatarUrl?.let { iconFile(it) }?.takeIf { it.exists() }?.path,
        )
    }

    override suspend fun setPinned(appId: String, pinned: Boolean): Result<Unit> =
        // Like Haven Desktop: removed, then (when pinning) appended
        accountData.change(HavenAccountData.PINNED_APPS) { content ->
            val others = content?.optJSONArray("pinned").toStringList().filter { it != appId }
            (content ?: JSONObject()).put("pinned", JSONArray(if (pinned) others + appId else others))
        }.map {
            _pinnedAppIds.value = it?.optJSONArray("pinned").toStringList()
            save()
        }

    override suspend fun setAppsDisabled(disabled: Boolean): Result<Unit> = writePreferences { it.put("disabled", disabled) }

    override suspend fun setAppHidden(appId: String, hidden: Boolean): Result<Unit> = writePreferences { content ->
        val others = content.optJSONArray("hidden").toStringList().filter { it != appId }
        content.put("hidden", JSONArray(if (hidden) others + appId else others))
    }

    /** Like Haven Desktop: changes the latest preferences, keeping any fields a newer version added. */
    private suspend fun writePreferences(change: (JSONObject) -> Unit): Result<Unit> =
        accountData.change(HavenAccountData.APP_PREFERENCES) { content -> (content ?: JSONObject()).also(change) }.map {
            _appPreferences.value = preferencesFrom(it)
            save()
        }

    private fun preferencesFrom(content: JSONObject?) = HavenAppPreferences(
        disabled = content?.optBoolean("disabled") == true,
        hidden = content?.optJSONArray("hidden").toStringList(),
    )

    /**
     * Runs a change of more than one step to its end, even if what asked for it goes away meanwhile: an app's page closes as
     * soon as the app is gone from the list.
     */
    private suspend fun toTheEnd(change: suspend () -> Unit): Result<Unit> = sessionScope.async { runCatching { change() } }.await()

    override suspend fun addWidgetApp(roomId: String, widgetId: String): Result<Unit> = toTheEnd {
        val room = matrixClient.getRoom(RoomId(roomId)) ?: error("Room not found")
        val app = room.use {
            val legacy = it.havenStateEventRaw(HavenAppsCodec.LEGACY_WIDGET_TYPE, widgetId)?.let { json -> JSONObject(json) } ?: error("Widget not found")
            val content = HavenAppsCodec.widgetContent(legacy.optJSONObject("content") ?: legacy)
                ?.takeIf { c -> c.optStringOrNull("url") != null } ?: error("Widget was removed")
            val stable = it.havenStateEventRaw(HavenAppsCodec.WIDGET_TYPE, widgetId)?.let { json -> runCatching { JSONObject(json) }.getOrNull() }
            val hasStable = (stable?.optJSONObject("content") ?: stable)?.optStringOrNull("url") != null
            val url = content.getString("url")
            WidgetApp(
                id = newWidgetAppId(url),
                contentJson = content.toString(),
                sender = legacy.optStringOrNull("sender"),
                linked = WidgetApp.Linked(roomId, widgetId, it.info().name),
                stateTypes = listOfNotNull(HavenAppsCodec.LEGACY_WIDGET_TYPE, HavenAppsCodec.WIDGET_TYPE.takeIf { hasStable }),
                // One that says which room it's in starts in the room it came from
                defaultRoomId = roomId.takeIf { widgetUsesRoomId(url) },
            )
        }
        changeWidgets { widgets -> widgets.filter { !HavenAppsCodec.hasId(it, app.id) } + HavenAppsCodec.storeWidget(app) }.getOrThrow()
        sessionScope.launch { cacheIcons() }
        setPinned(app.id, true).getOrThrow()
    }

    override suspend fun addGameApp(app: GameApp): Result<Unit> = toTheEnd {
        require(app.icon?.startsWith("data:image/") != false) { "Not a data:image/ URL" }
        changeGames { games -> games.filter { !HavenAppsCodec.hasId(it, app.id) } + HavenAppsCodec.storeGame(app) }.getOrThrow()
        setPinned(app.id, true).getOrThrow()
    }

    override suspend fun updateWidgetApp(appId: String, change: (WidgetApp) -> WidgetApp): Result<Unit> = changeWidgets { widgets ->
        val at = widgets.indexOfFirst { HavenAppsCodec.hasId(it, appId) }
        val app = widgets.getOrNull(at)?.let(HavenAppsCodec::widget) ?: return@changeWidgets null
        widgets.toMutableList().also { it[at] = HavenAppsCodec.storeWidget(change(app), widgets[at] as JSONObject) }
    }

    override suspend fun updateGameApp(appId: String, change: (GameApp) -> GameApp): Result<Unit> = changeGames { games ->
        val at = games.indexOfFirst { HavenAppsCodec.hasId(it, appId) }
        val app = games.getOrNull(at)?.let(HavenAppsCodec::game) ?: return@changeGames null
        games.toMutableList().also { it[at] = HavenAppsCodec.storeGame(change(app), games[at] as JSONObject) }
    }

    override suspend fun changeSettings(appId: String, change: (AppSettings) -> AppSettings): Result<Unit> =
        writeSettings { content -> HavenAppsCodec.withSettings(content, appId, change) }

    private suspend fun writeSettings(change: (JSONObject?) -> JSONObject?): Result<Unit> =
        accountData.change(HavenAccountData.APP_SETTINGS, change).map {
            settingsContent = it
            publish()
            save()
        }

    override suspend fun removeApp(appId: String): Result<Unit> = toTheEnd {
        fun without(list: List<Any?>) = if (list.any { HavenAppsCodec.hasId(it, appId) }) list.filter { !HavenAppsCodec.hasId(it, appId) } else null
        val isGame = _gameApps.value.any { it.id == appId }
        if (isGame) changeGames(::without).getOrThrow() else changeWidgets(::without).getOrThrow()
        setPinned(appId, false).getOrThrow()
        writeSettings { HavenAppsCodec.withoutSettings(it, appId) }.getOrThrow()
        if (isGame) gameData.forget(appId)
    }

    private companion object {
        /** The least time between two [refresh]es. */
        const val REFRESH_INTERVAL_MS = 60_000L

        /** How often the session's store is looked at for a change to the apps' account data. */
        val WATCH_INTERVAL = 2.seconds

        /** The account data the bars and the Apps menu show. */
        val WATCHED_ACCOUNT_DATA = listOf(
            HavenAccountData.PINNED_APPS,
            HavenAccountData.APPS_WIDGETS,
            HavenAccountData.APPS_GAMES,
            HavenAccountData.APP_SETTINGS,
            HavenAccountData.APP_PREFERENCES,
        )

        /** Px; the same size the icons were already asked for, at most 64dp-ish on the bars. */
        const val ICON_SIZE = 128L

        fun sha(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(32)
    }
}
