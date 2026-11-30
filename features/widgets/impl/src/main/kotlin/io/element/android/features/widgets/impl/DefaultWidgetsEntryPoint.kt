/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl

import com.bumble.appyx.core.modality.BuildContext
import com.bumble.appyx.core.node.Node
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import io.element.android.features.widgets.api.PopoutHost
import io.element.android.features.widgets.api.PopoutTarget
import io.element.android.features.widgets.api.WidgetsEntryPoint
import io.element.android.libraries.architecture.createNode
import io.element.android.features.widgets.impl.webxdc.WebxdcNode
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId

@ContributesBinding(AppScope::class)
class DefaultWidgetsEntryPoint : WidgetsEntryPoint {
    override fun createExtensionsNode(parentNode: Node, buildContext: BuildContext, roomId: RoomId, callback: WidgetsEntryPoint.Callback): Node {
        return parentNode.createNode<ExtensionsNode>(buildContext, listOf(ExtensionsNode.Inputs(roomId), callback))
    }

    override fun createWidgetNode(
        parentNode: Node,
        buildContext: BuildContext,
        roomId: RoomId,
        widgetId: String,
        callback: WidgetsEntryPoint.Callback,
    ): Node {
        return parentNode.createNode<WidgetNode>(buildContext, listOf(WidgetNode.Inputs.RoomWidget(roomId, widgetId), callback))
    }

    override fun createAppNode(
        parentNode: Node,
        buildContext: BuildContext,
        appId: String,
        isGame: Boolean,
        callback: WidgetsEntryPoint.Callback,
    ): Node = if (isGame) {
        parentNode.createNode<WebxdcNode>(buildContext, listOf(WebxdcNode.Inputs.App(appId), callback))
    } else {
        parentNode.createNode<WidgetNode>(buildContext, listOf(WidgetNode.Inputs.App(appId), callback))
    }

    override fun createPopoutNode(
        parentNode: Node,
        buildContext: BuildContext,
        target: PopoutTarget,
        callback: WidgetsEntryPoint.Callback,
        host: PopoutHost,
    ): Node = when (target) {
        is PopoutTarget.App -> if (target.isGame) {
            parentNode.createNode<WebxdcNode>(buildContext, listOf(WebxdcNode.Inputs.App(target.appId), callback, host))
        } else {
            parentNode.createNode<WidgetNode>(buildContext, listOf(WidgetNode.Inputs.App(target.appId), callback, host))
        }
        is PopoutTarget.GameMessage -> parentNode.createNode<WebxdcNode>(
            buildContext,
            listOf(WebxdcNode.Inputs.Message(target.roomId, target.eventId), callback, host),
        )
        is PopoutTarget.RoomWidget -> parentNode.createNode<WidgetNode>(
            buildContext,
            listOf(WidgetNode.Inputs.RoomWidget(target.roomId, target.widgetId), callback, host),
        )
    }

    override fun createWebxdcNode(
        parentNode: Node,
        buildContext: BuildContext,
        roomId: RoomId,
        eventId: EventId,
        callback: WidgetsEntryPoint.Callback,
    ): Node {
        return parentNode.createNode<WebxdcNode>(buildContext, listOf(WebxdcNode.Inputs.Message(roomId, eventId), callback))
    }
}
