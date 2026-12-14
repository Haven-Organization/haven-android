/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl

import android.os.Parcelable
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import com.bumble.appyx.core.composable.Children
import com.bumble.appyx.core.modality.BuildContext
import com.bumble.appyx.core.node.Node
import com.bumble.appyx.core.node.ParentNode
import com.bumble.appyx.core.node.node
import com.bumble.appyx.core.plugin.Plugin
import com.bumble.appyx.navmodel.backstack.BackStack
import com.bumble.appyx.navmodel.backstack.operation.replace
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import io.element.android.annotations.ContributesNode
import io.element.android.features.social.api.RoomlessImageViewer
import io.element.android.features.social.impl.data.OwnProfileState
import io.element.android.features.social.impl.data.SocialHttpApi
import io.element.android.features.social.impl.data.SocialRepository
import io.element.android.features.social.impl.data.SocialTimelineStore
import io.element.android.libraries.architecture.NodeInputs
import io.element.android.libraries.architecture.createNode
import io.element.android.libraries.architecture.inputs
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.room.JoinedRoom
import io.element.android.libraries.mediaviewer.api.MediaViewerEntryPoint
import kotlinx.coroutines.launch
import kotlinx.parcelize.Parcelize

@ContributesBinding(SessionScope::class)
@Inject
class DefaultRoomlessImageViewer : RoomlessImageViewer {
    override fun createNode(
        parentNode: Node,
        buildContext: BuildContext,
        name: String,
        url: String,
        preferredRoomId: RoomId?,
        onDone: () -> Unit,
    ): Node = parentNode.createNode<RoomlessImageViewerNode>(
        buildContext = buildContext,
        plugins = listOf(RoomlessImageViewerNode.Inputs(name, url, preferredRoomId, onDone)),
    )
}

/** See [RoomlessImageViewer]: finds a room the user is in, then shows the image within it ([SocialMediaViewerNode]). */
@ContributesNode(SessionScope::class)
@AssistedInject
class RoomlessImageViewerNode(
    @Assisted buildContext: BuildContext,
    @Assisted plugins: List<Plugin>,
    private val timelineStore: SocialTimelineStore,
    private val repository: SocialRepository,
    private val httpApi: SocialHttpApi,
    private val mediaViewerEntryPoint: MediaViewerEntryPoint,
) : ParentNode<RoomlessImageViewerNode.NavTarget>(
    navModel = BackStack(initialElement = NavTarget.Finding, savedStateMap = buildContext.savedStateMap),
    buildContext = buildContext,
    plugins = plugins,
) {
    sealed interface NavTarget : Parcelable {
        @Parcelize data object Finding : NavTarget

        @Parcelize data class Viewer(val roomId: RoomId) : NavTarget
    }

    data class Inputs(val name: String, val url: String, val preferredRoomId: RoomId?, val onDone: () -> Unit) : NodeInputs

    private val inputs = inputs<Inputs>()
    private val backstack get() = navModel as BackStack<NavTarget>

    override fun onBuilt() {
        super.onBuilt()
        lifecycleScope.launch {
            val room = findRoom()
            if (room == null) inputs.onDone() else backstack.replace(NavTarget.Viewer(room.roomId))
        }
    }

    /** The preferred room, else one open already, else the user's own profile room, else any room they're in. */
    private suspend fun findRoom(): JoinedRoom? {
        inputs.preferredRoomId?.let { timelineStore.joinedRoom(it) }?.let { return it }
        timelineStore.anyCachedJoinedRoom()?.let { return it }
        (repository.ownProfile.value as? OwnProfileState.Linked)?.link?.roomId?.let { timelineStore.joinedRoom(it) }?.let { return it }
        // As SocialFlowNode does for a post's media: the first few the SDK has synced
        for (id in httpApi.joinedRooms().getOrNull().orEmpty().take(MAX_ROOMS_TRIED)) {
            val roomId = runCatching { RoomId(id) }.getOrNull() ?: continue
            timelineStore.joinedRoom(roomId)?.let { return it }
        }
        return null
    }

    override fun resolve(navTarget: NavTarget, buildContext: BuildContext): Node = when (navTarget) {
        NavTarget.Finding -> node(buildContext) {}
        is NavTarget.Viewer -> {
            val room = timelineStore.cachedJoinedRoom(navTarget.roomId)
            if (room == null) {
                node(buildContext) {}.also { inputs.onDone() }
            } else {
                createNode<SocialMediaViewerNode>(
                    buildContext = buildContext,
                    plugins = listOf(
                        SocialMediaViewerNode.Inputs(
                            joinedRoom = room,
                            params = mediaViewerEntryPoint.createParamsForAvatar(filename = inputs.name, avatarUrl = inputs.url),
                            onDone = inputs.onDone,
                        )
                    ),
                )
            }
        }
    }

    @Composable
    override fun View(modifier: Modifier) {
        Children(modifier = modifier, navModel = navModel)
    }
}

/** How many of the user's rooms [RoomlessImageViewerNode] tries, at most, to find one to open the viewer in. */
private const val MAX_ROOMS_TRIED = 10
