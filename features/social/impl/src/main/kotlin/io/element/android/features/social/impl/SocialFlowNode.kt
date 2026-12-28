/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl

import io.element.android.libraries.architecture.BackstackWithOverlayBox
import io.element.android.libraries.architecture.overlay.operation.hide
import io.element.android.libraries.architecture.overlay.operation.show
import android.os.Parcelable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import io.element.android.libraries.matrix.api.permalink.PermalinkData
import androidx.compose.ui.Modifier
import com.bumble.appyx.core.lifecycle.subscribe
import com.bumble.appyx.core.modality.BuildContext
import com.bumble.appyx.core.node.Node
import com.bumble.appyx.core.node.node
import com.bumble.appyx.core.plugin.Plugin
import com.bumble.appyx.navmodel.backstack.BackStack
import com.bumble.appyx.navmodel.backstack.operation.pop
import com.bumble.appyx.navmodel.backstack.operation.push
import com.bumble.appyx.navmodel.backstack.operation.replace
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.Inject
import io.element.android.annotations.ContributesNode
import io.element.android.features.social.api.SocialEntryPoint
import io.element.android.features.social.impl.data.SocialActions
import io.element.android.features.social.impl.data.SocialHttpApi
import io.element.android.features.social.impl.data.SocialRepository
import io.element.android.features.social.impl.data.SocialRoomKind
import io.element.android.features.social.impl.data.SocialTimelineStore
import io.element.android.features.social.impl.ui.CreateSocialRoomScreen
import io.element.android.features.social.impl.ui.SocialHomeScreen
import io.element.android.features.social.impl.ui.SocialRoomScreen
import io.element.android.features.social.impl.ui.SocialThreadScreen
import io.element.android.features.social.impl.ui.SocialUserScreen
import io.element.android.libraries.architecture.BaseFlowNode
import io.element.android.libraries.architecture.callback
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.emoji.api.picker.EmojiPickerPresenter
import io.element.android.libraries.emoji.api.picker.EmojiPickerRenderer
import io.element.android.libraries.emoji.api.recentemojis.GetRecentEmojis
import io.element.android.libraries.htmlrenderer.api.HtmlMessageParser
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.matrix.api.permalink.PermalinkParser
import kotlinx.parcelize.Parcelize
import androidx.compose.runtime.LaunchedEffect
import io.element.android.features.social.impl.ui.toGalleryInfo
import io.element.android.features.social.impl.ui.toGalleryItem
import io.element.android.libraries.architecture.createNode
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.mediaviewer.api.GalleryInfo
import io.element.android.libraries.mediaviewer.api.GalleryItemData
import io.element.android.libraries.mediaviewer.api.MediaViewerEntryPoint
import androidx.lifecycle.lifecycleScope
import im.vector.app.features.analytics.plan.JoinedRoom
import io.element.android.features.joinroom.api.JoinRoomEntryPoint
import io.element.android.libraries.matrix.api.core.toRoomIdOrAlias
import io.element.android.libraries.matrix.api.room.CurrentUserMembership
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.Optional

/** How many of the user's rooms [SocialFlowNode] tries when it needs any joined room. */
private const val MAX_ROOMS_TRIED = 5

/** Everything the Social screens use, injected once into [SocialFlowNode]. */
@Inject
class SocialDeps(
    val matrixClient: MatrixClient,
    val repository: SocialRepository,
    val timelineStore: SocialTimelineStore,
    val readState: io.element.android.features.social.impl.data.SocialReadState, // Haven: the page tabs' unread dots
    val actions: SocialActions,
    val httpApi: SocialHttpApi,
    val peek: io.element.android.features.social.impl.data.SocialPeek,
    val emojiPickerPresenterFactory: EmojiPickerPresenter.Factory,
    val getRecentEmojis: GetRecentEmojis,
    val emojiPickerRenderer: EmojiPickerRenderer,
    val htmlMessageParser: HtmlMessageParser,
    val permalinkParser: PermalinkParser,
    val dateFormatter: io.element.android.libraries.dateformatter.api.DateFormatter,
    val appPreferencesStore: io.element.android.libraries.preferences.api.store.AppPreferencesStore,
    val polls: io.element.android.features.social.impl.data.SocialPolls,
    /** Haven: who may post in each room, to tell posts from chat (see SocialChat). */
    val postingRules: io.element.android.features.social.impl.data.PostingRulesProvider,
    /** Haven: bridged posts' counts on their own networks. */
    val postCounts: io.element.android.features.social.impl.data.PostCountsStore,
    /** Haven: posts' audio files, played in the post. */
    val audioPlayer: io.element.android.features.social.impl.data.SocialAudioPlayer,
)

/** What the post action sheet ([SocialNavigator.openPostActions]) leaves to Social, for its post. */
class PostActionHandlers(
    /** Whether the sheet offers "Edit" (the user's own text posts). */
    val canEdit: Boolean,
    val onReply: () -> Unit,
    val onEdit: () -> Unit,
    val onRemove: () -> Unit,
    val onPollEnded: () -> Unit,
    val onToggleReaction: (emoji: String) -> Unit,
    val onCustomReaction: () -> Unit,
    val onViewInRoom: () -> Unit,
)

/** Navigation between Social screens, and out to stock Element X screens. */
interface SocialNavigator {
    fun back()
    fun openRoomPage(roomId: RoomId)
    fun openThread(roomId: RoomId, eventId: String, via: List<String> = emptyList())

    /** A post's event source (Settings' "View source" / developer mode). */
    fun openSource(roomId: RoomId, eventId: String)

    /**
     * Element X's message action sheet for [post] (a post in a followed room), over the current screen; what it leaves to
     * Social goes to [handlers].
     */
    fun openPostActions(post: io.element.android.features.social.impl.data.FeedPost, handlers: PostActionHandlers)

    /** The post composer screen, for a new post, a reply or a quote post. */
    fun openComposer(mode: io.element.android.features.social.impl.ui.ComposeMode)

    /**
     * The stock join / knock screen, with "follow" wording for profiles and groups. Once joined (including after a
     * follow request is accepted, which the screen auto-accepts), continues to [eventId]'s post, or the room's page.
     */
    fun openFollow(roomId: RoomId, eventId: String?, via: List<String>)

    /**
     * Element X's full-screen media viewer for a post's image or video, or for [media] of the post [post] reposts, quotes
     * or replies to ([embeddedIn]); [onFailed] when it can't be opened.
     */
    fun openMedia(
        post: io.element.android.features.social.impl.data.FeedPost,
        media: io.element.android.features.social.impl.msc.PostMedia,
        embeddedIn: io.element.android.features.social.impl.msc.PostRelation? = null,
        onFailed: () -> Unit,
    )
    fun openUser(userId: UserId)
    fun createRoom(kind: SocialRoomKind)
    fun openRoomDetails(roomId: RoomId)
    fun openRoomMembers(roomId: RoomId)
    fun openRoomTimeline(roomId: RoomId)

    /** Haven: the room's chat (see SocialChatService). */
    fun openRoomChat(roomId: RoomId)

    /** The stock user profile screen. */
    fun openUserDetails(userId: UserId)

    /** Haven: the Notifications page, like Haven Desktop's notifications panel. */
    fun openNotifications()

    /** Haven: the media viewer for a page's Media tab, at [index] of its [items], each with its post's controls over it. */
    fun openMediaGallery(items: List<io.element.android.features.social.impl.ui.RoomMediaItem>, index: Int)

    /** An image by its mxc:// URL (a profile picture or banner) in the stock viewer, named [name]. */
    /** Opens the image at [url] (not an event's: a picture or banner), on the page of [roomId] when it's from one. */
    fun openImage(name: String, url: String, roomId: RoomId? = null)
}

@ContributesNode(SessionScope::class)
@AssistedInject
class SocialFlowNode(
    @Assisted buildContext: BuildContext,
    @Assisted plugins: List<Plugin>,
    private val deps: SocialDeps,
    private val joinRoomEntryPoint: JoinRoomEntryPoint,
    private val roomGraphFactory: io.element.android.appnav.di.RoomGraphFactory,
    @io.element.android.libraries.di.annotations.ApplicationContext private val context: android.content.Context,
    @io.element.android.libraries.di.annotations.SessionCoroutineScope private val sessionScope: kotlinx.coroutines.CoroutineScope,
    private val socialPermalinkResolver: io.element.android.features.social.api.SocialPermalinkResolver,
    // Haven: avatars, profile names and formatted names in posts' user pills
    private val mentionPillProfiles: io.element.android.libraries.textcomposer.mentions.MentionPillProfiles,
    private val mediaViewerEntryPoint: MediaViewerEntryPoint,
    // Haven: videos go straight to Picture-in-Picture when that's set to happen automatically, like in rooms
    private val havenVideoPipLauncher: io.element.android.libraries.mediaviewer.api.HavenVideoPipLauncher,
    private val roomlessImageViewer: io.element.android.features.social.api.RoomlessImageViewer,
) : BaseFlowNode<SocialFlowNode.NavTarget>(
    backstack = BackStack(
        // Haven: a matrix.to link opens Social straight at that page or post (Back then returns to where the link was)
        initialElement = plugins.filterIsInstance<SocialEntryPoint.InitialTarget>().firstOrNull()?.let { target ->
            val eventId = target.eventId
            if (eventId != null) {
                NavTarget.Thread(target.roomId, eventId, target.via)
            } else {
                NavTarget.RoomPage(target.roomId, target.via)
            }
        }
            // Haven: a widget's software.haven.create_profile, see HavenCreateProfileRequests
            ?: NavTarget.CreateRoom(SocialRoomKind.Profile).takeIf { plugins.any { it is SocialEntryPoint.CreateProfile } }
            ?: NavTarget.Home,
        savedStateMap = buildContext.savedStateMap,
    ),
    // Shown over the screens: the post action sheet
    overlay = io.element.android.libraries.architecture.overlay.Overlay(savedStateMap = null),
    buildContext = buildContext,
    plugins = plugins,
) {
    private val callback: SocialEntryPoint.Callback = callback()

    /** Haven: the posts of the open Media tab viewer's items (not saved: it then shows no post controls once restored). */
    private var mediaGalleryPosts: List<io.element.android.features.social.impl.data.FeedPost> = emptyList()

    /** What the open post action sheet leaves to Social (not saved: the sheet isn't restored either). */
    private var postActionHandlers: PostActionHandlers? = null

    /** The open post action sheet's post, as its room's open timeline has it, if it does (the sheet then shows at once). */
    private var postActionItem: io.element.android.libraries.matrix.api.timeline.MatrixTimelineItem.Event? = null

    /** Haven: see [NavTarget.MediaGallery]. */
    private fun mediaGalleryNode(navTarget: NavTarget.MediaGallery, buildContext: BuildContext): Node {
        val room = deps.timelineStore.cachedJoinedRoom(navTarget.viewerRoomId)
            ?: return node(buildContext) { LaunchedEffect(Unit) { backstack.pop() } }
        val opened = mediaGalleryPosts.associateBy { it.listKey }
        return createNode<SocialMediaViewerNode>(
            buildContext = buildContext,
            plugins = listOf(
                SocialMediaViewerNode.Inputs(
                    joinedRoom = room,
                    params = MediaViewerEntryPoint.Params.EventGallery(
                        // The items are of several posts: the viewer's own event actions mustn't act on any of them
                        eventId = null,
                        galleryInfo = io.element.android.libraries.mediaviewer.api.GalleryInfo(
                            caption = null,
                            senderId = null,
                            senderName = null,
                            senderAvatar = null,
                            dateSent = null,
                            dateSentFull = null,
                            initialIndex = navTarget.initialIndex,
                        ),
                        galleryItems = navTarget.items,
                    ),
                    onDone = { backstack.pop() },
                    overlay = { page, controlsShown ->
                        // The viewer counts its pages from the end of the items
                        val index = if (page < 0) navTarget.initialIndex else navTarget.items.lastIndex - page
                        val key = navTarget.postKeys.getOrNull(index)
                        val live by androidx.compose.runtime.produceState(emptyList<io.element.android.features.social.impl.data.FeedPost>(), navTarget.roomId) {
                            deps.timelineStore.posts(navTarget.roomId).collect { value = it }
                        }
                        val post = key?.let { k -> live.firstOrNull { it.listKey == k } ?: opened[k] }
                        val interactions = io.element.android.features.social.impl.ui.rememberPostInteractionState()
                        val callbacks = io.element.android.features.social.impl.ui.rememberPostCallbacks(deps, navigator, interactions)
                        io.element.android.features.social.impl.ui.MediaPostOverlay(
                            post = post,
                            media = post?.post?.content?.media,
                            visible = controlsShown,
                            deps = deps,
                            callbacks = callbacks,
                            // Back to the post, in place of the viewer
                            onOpenPost = { p -> p.eventId?.let { backstack.replace(NavTarget.Thread(p.roomId, it.value)) } },
                        )
                        io.element.android.features.social.impl.ui.PostInteractionOverlays(deps, interactions)
                    },
                )
            ),
        )
    }

    /**
     * Haven: an event picked from Notifications: at that post when its room is a profile or group, like Haven Desktop;
     * any other room opens at the event in the stock timeline.
     */
    private fun openNotificationEvent(roomId: RoomId, eventId: io.element.android.libraries.matrix.api.core.EventId) {
        lifecycleScope.launch {
            if (deps.repository.roomKind(roomId) != null) {
                navigator.openThread(roomId, eventId.value)
            } else {
                callback.navigateToRoomEvent(roomId, eventId)
            }
        }
    }

    override fun onBuilt() {
        super.onBuilt()
        // The rooms' timelines stay open while Social is, and are closed once it's left (see SocialTimelineStore.release).
        lifecycle.subscribe(
            onCreate = { deps.timelineStore.acquire() },
            onDestroy = { deps.timelineStore.release() },
        )
    }

    private val navigator = object : SocialNavigator {
        override fun back() {
            if (backstack.elements.value.size > 1) backstack.pop() else navigateUp()
        }

        override fun openRoomPage(roomId: RoomId) = backstack.push(NavTarget.RoomPage(roomId))
        override fun openThread(roomId: RoomId, eventId: String, via: List<String>) = backstack.push(NavTarget.Thread(roomId, eventId, via))

        override fun openSource(roomId: RoomId, eventId: String) = backstack.push(NavTarget.Source(roomId, eventId))
        override fun openNotifications() = backstack.push(NavTarget.Notifications)

        override fun openMediaGallery(items: List<io.element.android.features.social.impl.ui.RoomMediaItem>, index: Int) {
            val gallery = items.mapNotNull { item -> item.media.toGalleryItem()?.let { item to it } }
            val start = gallery.indexOfFirst { it.first == items.getOrNull(index) }.coerceAtLeast(0)
            val roomId = gallery.firstOrNull()?.first?.post?.roomId ?: return
            lifecycleScope.launch {
                // As for a post's media (see openMedia): the viewer needs a joined room to run in
                val room = deps.timelineStore.joinedRoom(roomId) ?: deps.timelineStore.anyCachedJoinedRoom() ?: anyJoinedRoom() ?: return@launch
                mediaGalleryPosts = gallery.map { it.first.post }
                backstack.push(
                    NavTarget.MediaGallery(
                        viewerRoomId = room.roomId,
                        roomId = roomId,
                        postKeys = gallery.map { it.first.post.listKey },
                        items = gallery.map { it.second },
                        initialIndex = start,
                    )
                )
            }
        }

        override fun openPostActions(post: io.element.android.features.social.impl.data.FeedPost, handlers: PostActionHandlers) {
            val eventId = post.eventId ?: return
            lifecycleScope.launch {
                postActionHandlers = handlers
                postActionItem = deps.timelineStore.loadedTimelineEvent(post.roomId, eventId)
                overlay.show(NavTarget.PostActions(post.roomId, eventId))
            }
        }

        override fun openComposer(mode: io.element.android.features.social.impl.ui.ComposeMode) {
            val target = when (mode) {
                is io.element.android.features.social.impl.ui.ComposeMode.NewPost -> {
                    // The room to post to: the one given, else the user's profile, else their first group.
                    val ownProfile = deps.repository.ownProfile.value
                    val roomId = mode.defaultRoomId
                        ?: (ownProfile as? io.element.android.features.social.impl.data.OwnProfileState.Linked)?.link?.roomId
                        ?: io.element.android.features.social.impl.ui.postableRooms(deps.repository.socialRooms.value, ownProfile).firstOrNull()?.roomId
                        ?: return
                    NavTarget.Compose(ComposeKind.Post, roomId, null, null)
                }
                is io.element.android.features.social.impl.ui.ComposeMode.Reply -> {
                    val eventId = mode.parent.eventId ?: return
                    // The composer shows the post at once (see SocialTimelineStore.openedPost).
                    deps.timelineStore.rememberOpenedPost(mode.parent)
                    NavTarget.Compose(ComposeKind.Reply, mode.parent.roomId, mode.parent.roomId, eventId.value)
                }
                is io.element.android.features.social.impl.ui.ComposeMode.Quote -> {
                    val eventId = mode.original.eventId ?: return
                    // Quote posts go to the user's profile.
                    val profileRoomId = (deps.repository.ownProfile.value as? io.element.android.features.social.impl.data.OwnProfileState.Linked)
                        ?.link?.roomId ?: return
                    deps.timelineStore.rememberOpenedPost(mode.original)
                    NavTarget.Compose(ComposeKind.Quote, profileRoomId, mode.original.roomId, eventId.value)
                }
                is io.element.android.features.social.impl.ui.ComposeMode.Edit -> {
                    val eventId = mode.post.eventId ?: return
                    deps.timelineStore.rememberOpenedPost(mode.post)
                    // Haven: a reply a bridge sent for the user is often in a room they haven't joined, and is edited
                    // through the bridge: the composer opens in their profile instead
                    val composerRoomId = if (mode.post.isBridgedOwn) {
                        (deps.repository.ownProfile.value as? io.element.android.features.social.impl.data.OwnProfileState.Linked)?.link?.roomId
                    } else {
                        null
                    } ?: mode.post.roomId
                    NavTarget.Compose(ComposeKind.Edit, composerRoomId, mode.post.roomId, eventId.value, initialText = mode.post.post.content.body)
                }
            }
            backstack.push(target)
        }

        override fun openFollow(roomId: RoomId, eventId: String?, via: List<String>) {
            val target = NavTarget.Follow(roomId, eventId, via)
            backstack.push(target)
            lifecycleScope.launch {
                deps.matrixClient.getRoomInfoFlow(roomId)
                    .first { it.orElse(null)?.currentUserMembership == CurrentUserMembership.JOINED }
                // Straight to the post (only if the follow screen is still the one showing); the room list catches up after.
                val elements = backstack.elements.value
                if (elements.lastOrNull()?.key?.navTarget == target) {
                    // Followed from that post or page itself: back to it (it goes live once joined) rather than a second copy,
                    // which Back would then return to.
                    val below = elements.getOrNull(elements.size - 2)?.key?.navTarget
                    val fromSameScreen = when (below) {
                        is NavTarget.Thread -> eventId != null && below.roomId == roomId && below.eventId == eventId
                        is NavTarget.RoomPage -> eventId == null && below.roomId == roomId
                        else -> false
                    }
                    if (fromSameScreen) {
                        backstack.pop()
                    } else {
                        backstack.replace(if (eventId != null) NavTarget.Thread(roomId, eventId, via) else NavTarget.RoomPage(roomId, via))
                    }
                }
                deps.repository.refreshSocialRooms()
            }
        }
        override fun openUser(userId: UserId) = backstack.push(NavTarget.User(userId))
        override fun createRoom(kind: SocialRoomKind) = backstack.push(NavTarget.CreateRoom(kind))
        override fun openRoomDetails(roomId: RoomId) = callback.navigateToRoomDetails(roomId)
        override fun openRoomMembers(roomId: RoomId) = callback.navigateToRoomMembers(roomId)
        override fun openRoomTimeline(roomId: RoomId) = callback.navigateToRoom(roomId)
        override fun openRoomChat(roomId: RoomId) = callback.navigateToRoomChat(roomId)
        override fun openUserDetails(userId: UserId) = callback.navigateToUser(userId)
        override fun openImage(name: String, url: String, roomId: RoomId?) = backstack.push(NavTarget.Image(name, url, roomId))

        override fun openMedia(
            post: io.element.android.features.social.impl.data.FeedPost,
            media: io.element.android.features.social.impl.msc.PostMedia,
            embeddedIn: io.element.android.features.social.impl.msc.PostRelation?,
            onFailed: () -> Unit,
        ) {
            val item = media.toGalleryItem() ?: return onFailed()
            lifecycleScope.launch {
                // The viewer needs a room to run in. It shows just this media, with nothing that acts on the room, so for a
                // post in a room that isn't followed (a peeked post, or a repost's original) any joined room will do.
                val ownRoom = deps.timelineStore.joinedRoom(post.roomId)
                val room = ownRoom ?: deps.timelineStore.anyCachedJoinedRoom() ?: anyJoinedRoom()
                if (room == null) {
                    onFailed()
                    return@launch
                }
                // Only the post's own media in its own room: anything else isn't an event of the room the viewer is in, so
                // the viewer's event actions mustn't act on it there
                val eventId = if (embeddedIn == null && ownRoom != null) post.eventId else null
                val galleryInfo = if (embeddedIn == null) media.toGalleryInfo(post) else media.toGalleryInfo(embeddedIn)
                // Haven: with Picture-in-Picture automatic, a video goes straight there, without the viewer showing
                // first (and the page underneath being left)
                if (item.type == io.element.android.libraries.mediaviewer.api.GalleryItemData.Type.Video &&
                    havenVideoPipLauncher.playIfAutomatic(
                        video = pipVideo(room.roomId, eventId, galleryInfo, item),
                        aspectRatio = media.width?.takeIf { it > 0 }?.let { w -> media.height?.takeIf { it > 0 }?.let { h -> w.toFloat() / h } },
                    )
                ) {
                    return@launch
                }
                backstack.push(
                    NavTarget.Media(
                        roomId = room.roomId,
                        eventId = eventId,
                        galleryInfo = galleryInfo,
                        item = item,
                    )
                )
            }
        }
    }

    /** Haven: a post's video for Picture-in-Picture, as the media viewer would hand it over. */
    private fun pipVideo(
        roomId: RoomId,
        eventId: EventId?,
        galleryInfo: io.element.android.libraries.mediaviewer.api.GalleryInfo,
        item: io.element.android.libraries.mediaviewer.api.GalleryItemData,
    ) = io.element.android.libraries.mediaviewer.api.HavenVideoPip.Video(
        sessionId = deps.matrixClient.sessionId,
        roomId = roomId,
        eventId = eventId,
        mode = MediaViewerEntryPoint.MediaViewerMode.TimelineImagesAndVideos(
            io.element.android.libraries.matrix.api.timeline.Timeline.Mode.Live
        ),
        mediaInfo = io.element.android.libraries.mediaviewer.api.MediaInfo(
            filename = item.filename,
            caption = galleryInfo.caption,
            htmlCaption = galleryInfo.htmlCaption,
            mimeType = item.mimeType,
            fileSize = null,
            formattedFileSize = "",
            fileExtension = item.filename.substringAfterLast('.', ""),
            senderId = galleryInfo.senderId,
            senderName = galleryInfo.senderName,
            senderAvatar = galleryInfo.senderAvatar,
            dateSent = galleryInfo.dateSent,
            dateSentFull = galleryInfo.dateSentFull,
            waveform = null,
            duration = null,
        ),
        mediaSource = item.mediaSource,
        thumbnailSource = item.thumbnailSource,
        blurHash = item.blurHash,
    )

    override fun resolve(navTarget: NavTarget, buildContext: BuildContext): Node = when (navTarget) {
        NavTarget.Home -> run {
            // Haven: kept while other screens are open over it, so Back returns to the same spot
            val kept = io.element.android.features.social.impl.ui.SocialKept()
            node(buildContext) { modifier ->
                androidx.compose.runtime.CompositionLocalProvider(io.element.android.features.social.impl.ui.LocalSocialKept provides kept) {
                    SocialHomeScreen(deps = deps, navigator = navigator, onBack = ::navigateUp, modifier = modifier)
                }
            }
        }
        is NavTarget.RoomPage -> run {
            // Haven: kept while other screens are open over it, so Back returns to the same spot
            val kept = io.element.android.features.social.impl.ui.SocialKept()
            node(buildContext) { modifier ->
                androidx.compose.runtime.CompositionLocalProvider(io.element.android.features.social.impl.ui.LocalSocialKept provides kept) {
                    SocialRoomScreen(deps = deps, navigator = navigator, roomId = navTarget.roomId, via = navTarget.via, modifier = modifier)
                }
            }
        }
        is NavTarget.Thread -> run {
            // Haven: kept while other screens are open over it, so Back returns to the same spot
            val kept = io.element.android.features.social.impl.ui.SocialKept()
            node(buildContext) { modifier ->
                androidx.compose.runtime.CompositionLocalProvider(io.element.android.features.social.impl.ui.LocalSocialKept provides kept) {
                    SocialThreadScreen(deps = deps, navigator = navigator, roomId = navTarget.roomId, eventId = navTarget.eventId, via = navTarget.via, modifier = modifier)
                }
            }
        }
        is NavTarget.Media -> {
            val room = deps.timelineStore.cachedJoinedRoom(navTarget.roomId)
            if (room == null) {
                node(buildContext) { LaunchedEffect(Unit) { backstack.pop() } }
            } else {
                createNode<SocialMediaViewerNode>(
                    buildContext = buildContext,
                    plugins = listOf(
                        SocialMediaViewerNode.Inputs(
                            joinedRoom = room,
                            // Just this post's media: the room's media timeline doesn't have Social posts' media (or, for
                            // reposts, the original's), so the viewer would lose it
                            params = MediaViewerEntryPoint.Params.EventGallery(
                                eventId = navTarget.eventId,
                                galleryInfo = navTarget.galleryInfo,
                                galleryItems = listOf(navTarget.item),
                            ),
                            onDone = { backstack.pop() },
                        )
                    ),
                )
            }
        }
        is NavTarget.MediaGallery -> mediaGalleryNode(navTarget, buildContext)
        is NavTarget.PostActions -> postActionsNode(navTarget, buildContext)
        is NavTarget.Follow -> joinRoomEntryPoint.createNode(
            parentNode = this,
            buildContext = buildContext,
            inputs = JoinRoomEntryPoint.Inputs(
                roomId = navTarget.roomId,
                roomIdOrAlias = navTarget.roomId.toRoomIdOrAlias(),
                roomDescription = Optional.empty(),
                serverNames = navTarget.via,
                trigger = JoinedRoom.Trigger.MobilePermalink,
            ),
        )
        is NavTarget.Image -> roomlessImageViewer.createNode(
            parentNode = this,
            buildContext = buildContext,
            name = navTarget.name,
            url = navTarget.url,
            preferredRoomId = navTarget.roomId,
            onDone = { backstack.pop() },
        )
        is NavTarget.User -> run {
            // Haven: kept while other screens are open over it, so Back returns to the same spot
            val kept = io.element.android.features.social.impl.ui.SocialKept()
            node(buildContext) { modifier ->
                androidx.compose.runtime.CompositionLocalProvider(io.element.android.features.social.impl.ui.LocalSocialKept provides kept) {
                    SocialUserScreen(deps = deps, navigator = navigator, userId = navTarget.userId, modifier = modifier)
                }
            }
        }
        is NavTarget.Compose -> composerNode(navTarget, buildContext)
        NavTarget.Notifications -> node(buildContext) { modifier ->
            io.element.android.libraries.matrix.ui.notifications.NotificationsView(
                onBack = navigator::back,
                onOpen = ::openNotificationEvent,
                modifier = modifier,
            )
        }
        is NavTarget.Source -> node(buildContext) { modifier ->
            io.element.android.features.social.impl.ui.PostSourceScreen(
                deps = deps,
                roomId = navTarget.roomId,
                eventId = navTarget.eventId,
                onBack = navigator::back,
                modifier = modifier,
            )
        }
        is NavTarget.CreateRoom -> node(buildContext) { modifier ->
            CreateSocialRoomScreen(
                deps = deps,
                kind = navTarget.kind,
                onBack = navigator::back,
                onCreated = { roomId -> backstack.replace(NavTarget.RoomPage(roomId)) },
                modifier = modifier,
            )
        }
    }

    @Composable
    override fun View(modifier: Modifier) {
        // Haven: links tapped in Social (post bodies) that point to a profile or group room, or a post in one, open here,
        // like Haven Desktop; any other link opens as before.
        val platformUriHandler = LocalUriHandler.current
        val uriHandler = remember(platformUriHandler) {
            object : UriHandler {
                override fun openUri(uri: String) {
                    if (!openSocialLink(uri, platformUriHandler)) platformUriHandler.openUri(uri)
                }
            }
        }
        // Posts' user pills: avatars, and names from the users' profiles (posts aren't shown with a room's members)
        val mentionPillExtras = io.element.android.features.messages.impl.haven.rememberHavenMentionPillExtras(
            pillProfiles = mentionPillProfiles,
            roomId = null,
            membersFlow = null,
        )
        CompositionLocalProvider(
            LocalUriHandler provides uriHandler,
            io.element.android.libraries.htmlrenderer.api.LocalMentionPillExtras provides mentionPillExtras,
        ) {
            BackstackWithOverlayBox()
        }
    }

    /** One of the user's joined rooms (opened in [SocialTimelineStore]), for a screen that needs some room to run in. */
    private suspend fun anyJoinedRoom(): io.element.android.libraries.matrix.api.room.JoinedRoom? {
        for (id in deps.httpApi.joinedRooms().getOrNull().orEmpty().take(MAX_ROOMS_TRIED)) {
            val roomId = runCatching { RoomId(id) }.getOrNull() ?: continue
            deps.timelineStore.joinedRoom(roomId)?.let { return it }
        }
        return null
    }

    /** Takes a link to a room (true), opening it in Social when it's a profile or group room, else as before. */
    private fun openSocialLink(uri: String, fallback: UriHandler): Boolean {
        val parsed = deps.permalinkParser.parse(uri)
        // A user's link (or pill) opens their Social profile, or the placeholder page when they have none
        if (parsed is PermalinkData.UserLink) {
            backstack.push(NavTarget.User(parsed.userId))
            return true
        }
        val link = parsed as? PermalinkData.RoomLink ?: return false
        lifecycleScope.launch {
            val roomId = socialPermalinkResolver.socialRoomId(link.roomIdOrAlias, link.viaParameters)
            when {
                roomId == null -> runCatching { fallback.openUri(uri) }
                link.eventId != null -> backstack.push(NavTarget.Thread(roomId, link.eventId!!.value, link.viaParameters))
                else -> backstack.push(NavTarget.RoomPage(roomId, link.viaParameters))
            }
        }
        return true
    }

    sealed interface NavTarget : Parcelable {
        @Parcelize
        data object Home : NavTarget

        @Parcelize
        data class RoomPage(val roomId: RoomId, val via: List<String> = emptyList()) : NavTarget

        @Parcelize
        data class Thread(val roomId: RoomId, val eventId: String, val via: List<String> = emptyList()) : NavTarget

        @Parcelize
        data class Media(
            val roomId: RoomId,
            val eventId: EventId?,
            val galleryInfo: GalleryInfo,
            val item: GalleryItemData,
        ) : NavTarget

        /**
         * Haven: a page's Media tab in the media viewer ([viewerRoomId]: the joined room it runs in), at [initialIndex] of
         * [items], the media of the posts [postKeys] (FeedPost.listKey) of [roomId].
         */
        @Parcelize
        data class MediaGallery(
            val viewerRoomId: RoomId,
            val roomId: RoomId,
            val postKeys: List<String>,
            val items: List<GalleryItemData>,
            val initialIndex: Int,
        ) : NavTarget

        @Parcelize
        data class Follow(val roomId: RoomId, val eventId: String?, val via: List<String>) : NavTarget

        @Parcelize
        data class PostActions(val roomId: RoomId, val eventId: EventId) : NavTarget

        @Parcelize
        data class User(val userId: UserId) : NavTarget

        /** A profile picture or banner, in the stock viewer. */
        @Parcelize
        data class Image(val name: String, val url: String, val roomId: RoomId? = null) : NavTarget

        @Parcelize
        data class CreateRoom(val kind: SocialRoomKind) : NavTarget

        /** The post composer: [roomId] is the default room for a new post, else the replied-to / quoted post's room. */
        @Parcelize
        data class Source(val roomId: RoomId, val eventId: String) : NavTarget

        /** Haven: the user's notifications. */
        @Parcelize
        data object Notifications : NavTarget

        /**
         * The post composer, sending to [roomId]; [targetRoomId] / [targetEventId]: the post replied to or quoted.
         * [initialText]: kept when a new post's room is changed.
         */
        @Parcelize
        data class Compose(
            val kind: ComposeKind,
            val roomId: RoomId,
            val targetRoomId: RoomId?,
            val targetEventId: String?,
            val initialText: String? = null,
        ) : NavTarget
    }

    enum class ComposeKind { Post, Reply, Quote, Edit }

    /** Element X's message action sheet for a post (HavenEventActionsNode, in the post's room's scope). */
    private fun postActionsNode(target: NavTarget.PostActions, buildContext: BuildContext): Node {
        val handlers = postActionHandlers
        val item = postActionItem
        fun close() {
            overlay.hide()
            postActionHandlers = null
            postActionItem = null
        }
        // After a restore there's nothing to act on: nothing to show
        if (handlers == null) return node(buildContext) { LaunchedEffect(Unit) { close() } }
        val callback = object : io.element.android.features.messages.impl.haven.HavenEventActionsNode.Callback {
            override fun onDone() = close()
            override fun onReply() = handlers.onReply()
            override fun onEdit() = handlers.onEdit()
            override fun onRemove() = handlers.onRemove()
            override fun onPollEnded() = handlers.onPollEnded()
            override fun onToggleReaction(emoji: String) = handlers.onToggleReaction(emoji)
            override fun onCustomReaction() = handlers.onCustomReaction()
            override fun onViewInTimeline() = handlers.onViewInRoom()
        }
        return SocialRoomScopeNode(
            buildContext = buildContext,
            roomId = target.roomId,
            loadRoom = { deps.timelineStore.joinedRoom(it) },
            roomGraphFactory = roomGraphFactory,
            onUnavailable = { close() },
            child = { parent, childBuildContext ->
                parent.createNode<io.element.android.features.messages.impl.haven.HavenEventActionsNode>(
                    childBuildContext,
                    listOf(
                        io.element.android.features.messages.impl.haven.HavenEventActionsNode.Inputs(target.eventId, handlers.canEdit, item),
                        callback,
                    ),
                )
            },
            // Usually open already (the feed's rooms are): no loading step
            loadedRoom = deps.timelineStore.cachedJoinedRoom(target.roomId),
        )
    }

    /**
     * The post composer: Element X's message composer for [Compose.roomId] (HavenPostComposerNode, in that room's scope,
     * so it has everything a message has), with the replied-to / quoted post around it.
     */
    private fun composerNode(target: NavTarget.Compose, buildContext: BuildContext): Node {
        val targetRoomId = target.targetRoomId
        val targetEventId = target.targetEventId
        val known = if (targetRoomId != null && targetEventId != null) deps.timelineStore.openedPost(targetRoomId, targetEventId) else null
        val inputs = io.element.android.features.messages.impl.haven.HavenPostComposerNode.Inputs(
            title = context.getString(
                when (target.kind) {
                    ComposeKind.Post -> R.string.social_new_post
                    ComposeKind.Reply -> R.string.social_action_reply
                    ComposeKind.Quote -> R.string.social_quote_post
                    ComposeKind.Edit -> io.element.android.libraries.ui.strings.CommonStrings.action_edit
                }
            ),
            sendLabel = context.getString(
                when (target.kind) {
                    ComposeKind.Reply -> R.string.social_action_reply
                    ComposeKind.Edit -> io.element.android.libraries.ui.strings.CommonStrings.action_save
                    else -> R.string.social_post
                }
            ),
            placeholder = context.getString(
                when (target.kind) {
                    ComposeKind.Post, ComposeKind.Edit -> R.string.social_post_placeholder
                    ComposeKind.Reply -> R.string.social_reply_placeholder
                    ComposeKind.Quote -> R.string.social_quote_placeholder
                }
            ),
            // A reply goes in its post's thread (the thread's root, as the post may itself be a reply), answering the post.
            threadRootId = if (target.kind == ComposeKind.Reply && targetEventId != null) {
                io.element.android.libraries.matrix.api.core.ThreadId(known?.post?.threadRootId ?: targetEventId)
            } else {
                null
            },
            replyToEventId = if (target.kind == ComposeKind.Reply) targetEventId?.let(::EventId) else null,
            isQuote = target.kind == ComposeKind.Quote,
            initialText = target.initialText,
            // Edits: sent by Social (sendEdit), whatever the post's event type
            edit = if (target.kind == ComposeKind.Edit && targetEventId != null) {
                io.element.android.features.messages.impl.haven.HavenPostComposerNode.EditPost(
                    eventId = EventId(targetEventId),
                    text = target.initialText.orEmpty(),
                )
            } else {
                null
            },
        )
        val callback = object : io.element.android.features.messages.impl.haven.HavenPostComposerNode.Callback {
            override fun onClose() {
                navigator.back()
            }

            override fun onTextSent(markdown: String, html: String?) {
                // MSC4501 "Cross-posted reply": a copy of the reply on the user's profile, for their followers.
                if (target.kind != ComposeKind.Reply || targetRoomId == null || targetEventId == null) return
                sessionScope.launch {
                    val parent = known ?: deps.timelineStore.feedPost(targetRoomId, targetEventId)
                        ?: deps.peek.post(targetRoomId, targetEventId).getOrNull()
                        ?: return@launch
                    deps.actions.crossPostReply(parent, markdown, html)
                }
            }

            override suspend fun sendQuote(markdown: String, html: String?, attachment: Pair<android.net.Uri, String>?): Result<Unit> {
                if (targetRoomId == null || targetEventId == null) return Result.failure(IllegalStateException("No post to quote"))
                val original = known ?: deps.timelineStore.feedPost(targetRoomId, targetEventId)
                    ?: deps.peek.post(targetRoomId, targetEventId).getOrNull()
                    ?: return Result.failure(IllegalStateException("Couldn't load the quoted post"))
                return deps.actions.publishQuote(
                    original,
                    markdown,
                    html,
                    attachment?.let { (uri, mimeType) -> io.element.android.features.social.impl.data.PostAttachment(uri, mimeType) },
                    roomId = target.roomId,
                )
            }

            override suspend fun sendEdit(markdown: String, html: String?): Result<Unit> {
                val post = known ?: return Result.failure(IllegalStateException("Couldn't load the post"))
                return deps.actions.editPost(post, markdown, html)
            }

            @Composable
            override fun Header(currentText: () -> String) {
                when (target.kind) {
                    // New posts and quote posts: the room they go to (the user's profile, or a group), like Haven Desktop's
                    ComposeKind.Post, ComposeKind.Quote -> io.element.android.features.social.impl.ui.NewPostComposerHeader(deps, target.roomId) { roomId ->
                        // Another room: the composer is the room's own, so it opens again there, with the text so far.
                        backstack.replace(target.copy(roomId = roomId, initialText = currentText()))
                    }
                    ComposeKind.Reply -> if (targetRoomId != null && targetEventId != null) {
                        io.element.android.features.social.impl.ui.ReplyComposerHeader(deps, targetRoomId, targetEventId)
                    }
                    ComposeKind.Edit -> Unit
                }
            }

            @Composable
            override fun Footer() {
                if (target.kind == ComposeKind.Quote && targetRoomId != null && targetEventId != null) {
                    io.element.android.features.social.impl.ui.QuoteComposerFooter(deps, targetRoomId, targetEventId)
                }
            }
        }
        return SocialRoomScopeNode(
            buildContext = buildContext,
            roomId = target.roomId,
            loadRoom = { deps.timelineStore.joinedRoom(it) },
            roomGraphFactory = roomGraphFactory,
            onUnavailable = { navigator.back() },
            child = { parent, childBuildContext ->
                parent.createNode<io.element.android.features.messages.impl.haven.HavenPostComposerNode>(childBuildContext, listOf(inputs, callback))
            },
        )
    }
}
