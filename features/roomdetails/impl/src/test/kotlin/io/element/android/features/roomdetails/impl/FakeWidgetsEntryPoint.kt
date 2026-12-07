/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.roomdetails.impl

import com.bumble.appyx.core.modality.BuildContext
import com.bumble.appyx.core.node.Node
import io.element.android.features.widgets.api.PopoutHost
import io.element.android.features.widgets.api.PopoutTarget
import io.element.android.features.widgets.api.WidgetsEntryPoint
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.tests.testutils.lambda.lambdaError

class FakeWidgetsEntryPoint : WidgetsEntryPoint {
    override fun createExtensionsNode(
        parentNode: Node,
        buildContext: BuildContext,
        roomId: RoomId,
        callback: WidgetsEntryPoint.Callback,
    ): Node = lambdaError()

    override fun createWidgetNode(
        parentNode: Node,
        buildContext: BuildContext,
        roomId: RoomId,
        widgetId: String,
        callback: WidgetsEntryPoint.Callback,
    ): Node = lambdaError()

    override fun createAppNode(
        parentNode: Node,
        buildContext: BuildContext,
        appId: String,
        isGame: Boolean,
        callback: WidgetsEntryPoint.Callback,
    ): Node = lambdaError()

    override fun createPopoutNode(
        parentNode: Node,
        buildContext: BuildContext,
        target: PopoutTarget,
        callback: WidgetsEntryPoint.Callback,
        host: PopoutHost,
    ): Node = lambdaError()

    override fun createWebxdcNode(
        parentNode: Node,
        buildContext: BuildContext,
        roomId: RoomId,
        eventId: EventId,
        callback: WidgetsEntryPoint.Callback,
    ): Node = lambdaError()
}
