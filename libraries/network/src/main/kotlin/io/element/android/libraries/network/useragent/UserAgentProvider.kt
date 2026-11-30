/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2023-2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.libraries.network.useragent

interface UserAgentProvider {
    /**
     * Haven: for a web view, which can't go without one: it would use one that names the device. Says nothing of the device or
     * app when they're hidden from a server.
     */
    fun provideForWebView(): String = provide()

    fun provide(): String
}
