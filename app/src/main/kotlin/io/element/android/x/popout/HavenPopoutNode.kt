/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

@file:OptIn(DelicateCoilApi::class)

package io.element.android.x.popout

import android.os.Parcelable
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import com.bumble.appyx.core.composable.Children
import com.bumble.appyx.core.lifecycle.subscribe
import com.bumble.appyx.core.modality.BuildContext
import com.bumble.appyx.core.navigation.model.permanent.PermanentNavModel
import com.bumble.appyx.core.node.Node
import com.bumble.appyx.core.node.ParentNode
import io.element.android.features.widgets.api.PopoutHost
import io.element.android.features.widgets.api.PopoutTarget
import io.element.android.features.widgets.api.WidgetsEntryPoint
import io.element.android.libraries.di.DependencyInjectionGraphOwner
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrixmedia.api.ImageLoaderHolder
import kotlinx.parcelize.Parcelize

/** The root of a popped out app's window: gives it the session's graph. */
class HavenPopoutNode(
    buildContext: BuildContext,
    override val graph: Any,
    private val target: PopoutTarget,
    private val matrixClient: MatrixClient,
    private val imageLoaderHolder: ImageLoaderHolder,
    private val widgetsEntryPoint: WidgetsEntryPoint,
    private val callback: WidgetsEntryPoint.Callback,
    private val host: PopoutHost,
) : ParentNode<HavenPopoutNode.RootNavTarget>(
    navModel = PermanentNavModel(
        navTargets = setOf(RootNavTarget),
        savedStateMap = buildContext.savedStateMap,
    ),
    buildContext = buildContext,
),
    DependencyInjectionGraphOwner {
    override fun onBuilt() {
        super.onBuilt()
        // Like the main window's: the account's, whichever window is in front
        lifecycle.subscribe(onResume = { SingletonImageLoader.setUnsafe(imageLoaderHolder.get(matrixClient)) })
    }

    override fun resolve(navTarget: RootNavTarget, buildContext: BuildContext): Node =
        widgetsEntryPoint.createPopoutNode(this, buildContext, target, callback, host)

    @Composable
    override fun View(modifier: Modifier) {
        Children(navModel = navModel, modifier = modifier)
    }

    @Parcelize
    object RootNavTarget : Parcelable
}
