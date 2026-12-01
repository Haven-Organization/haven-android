/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.apps

import android.webkit.WebView
import androidx.annotation.UiThread
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import timber.log.Timber

/**
 * Haven: shared memory (SharedArrayBuffer) for the sites of bundled widgets that need it. Web views don't have it by
 * default, as all their pages are in one process, where a page with it could read others' memory (Spectre): it's only for
 * sites named in the app itself, which also have to send a Document-Isolation-Policy header.
 */
internal object SharedMemory {
    val isSupported: Boolean
        get() = WebViewFeature.isFeatureSupported(WebViewFeature.CROSS_ORIGIN_ISOLATED_ALLOWLIST) &&
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)

    /** Lets pages of [origin] have it, in every web view of [webView]'s profile. */
    @UiThread
    fun allow(webView: WebView, origin: String) {
        if (!isSupported) return
        runCatching {
            val profile = WebViewCompat.getProfile(webView)
            profile.setCrossOriginIsolatedAllowlist(profile.getCrossOriginIsolatedAllowlist() + origin)
        }.onFailure { Timber.w(it, "Couldn't allow shared memory for a widget") }
    }
}
