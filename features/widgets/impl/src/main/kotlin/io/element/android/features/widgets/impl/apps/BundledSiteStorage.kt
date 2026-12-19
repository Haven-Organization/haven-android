/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.apps

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.element.android.features.enterprise.api.AppStartupHook
import io.element.android.features.social.api.bundledSiteHost
import io.element.android.libraries.di.annotations.AppCoroutineScope
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.sessionstorage.api.SessionStore
import io.element.android.libraries.sessionstorage.api.observer.SessionListener
import io.element.android.libraries.sessionstorage.api.observer.SessionObserver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import kotlin.time.Duration.Companion.seconds

/** The origin of Haven's page that has a widget in a frame (never fetched: the page is loaded from a string). */
internal const val WIDGET_HOST_PAGE_URL = "https://widgets.haven-android.invalid/"

/**
 * Haven: keeps what bundled widgets with their site in the app store (sign-ins to other networks, for example) apart for
 * each Matrix account, and deletes it once the account is signed out. Each account's are served at hosts of their own (see
 * [SiteSlots]), as a web view keeps storage by origin.
 */
@SingleIn(AppScope::class)
@Inject
class BundledSiteStorage(
    @ApplicationContext private val context: Context,
    private val sessionStore: SessionStore,
    sessionObserver: SessionObserver,
    @AppCoroutineScope private val scope: CoroutineScope,
) {
    private val preferences = context.getSharedPreferences("haven_bundled_sites", Context.MODE_PRIVATE)
    private val slotsMutex = Mutex()
    private val emptyingMutex = Mutex()

    init {
        sessionObserver.addListener(object : SessionListener {
            override suspend fun onSessionDeleted(userId: String, wasLastSession: Boolean) {
                // Noted now; emptied once its widgets have had the time to close
                noteSignedOut()
                scope.launch {
                    delay(CLOSING)
                    emptySignedOut()
                }
            }
        })
    }

    /** The host [siteId]'s site is served at for [userId]. */
    suspend fun hostFor(siteId: String, userId: String): String = withSlots { slots ->
        if (siteId !in sites()) preferences.edit().putStringSet(SITES, sites() + siteId).apply()
        bundledSiteHost(siteId, slots.slotFor(userId))
    }

    /** Deletes what accounts that were signed out left, at the app's start too, for when it was closed before it was done. */
    suspend fun emptySignedOut() = emptyingMutex.withLock {
        try {
            noteSignedOut()
            for (slot in withSlots { it.toEmpty }) {
                if (empty(sites().map { bundledSiteHost(it, slot) })) {
                    withSlots { it.emptied(slot) }
                } else {
                    Timber.w("Couldn't delete a signed out account's widget storage: trying again at the next start")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "Couldn't delete signed out accounts' widget storage")
        }
    }

    private suspend fun noteSignedOut() {
        withSlots { slots -> slots.keepOnly(sessionStore.getAllSessions().map { it.userId }.toSet()) }
    }

    private fun sites(): Set<String> = preferences.getStringSet(SITES, null).orEmpty() + FIRST_SITES

    private suspend fun <T> withSlots(block: suspend (SiteSlots) -> T): T = slotsMutex.withLock {
        val kept = preferences.getString(SLOTS, null)
        val slots = SiteSlots.from(kept)
        val result = block(slots)
        val changed = slots.toJson()
        if (changed != kept) {
            // Right away: a place mustn't be forgotten to be someone's
            withContext(Dispatchers.IO) { preferences.edit().putString(SLOTS, changed).commit() }
        }
        result
    }

    /**
     * Empties the storage of [hosts]. There's no call for one origin's alone that has all of it, so a page at each does,
     * in a frame of the page widgets are in, as a frame's storage can depend on the page around it. Whether it all was.
     */
    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun empty(hosts: List<String>): Boolean = withContext(Dispatchers.Main) {
        val done = CompletableDeferred<Boolean>()
        val webView = WebView(context)
        try {
            webView.settings.javaScriptEnabled = true
            webView.settings.domStorageEnabled = true
            webView.webChromeClient = object : WebChromeClient() {
                override fun onReceivedTitle(view: WebView?, title: String?) {
                    if (title == DONE) done.complete(true)
                }
            }
            webView.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                    val page = if (request.url.host in hosts) EMPTYING_PAGE else ""
                    return WebResourceResponse("text/html", "utf-8", page.byteInputStream())
                }

                override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                    done.complete(false)
                    return true
                }
            }
            val frames = hosts.joinToString("") { """<iframe src="https://$it/empty" sandbox="allow-same-origin allow-scripts"></iframe>""" }
            val page = """
                <!doctype html><html><body><script>
                    var left = ${hosts.size};
                    window.addEventListener('message', function(event) {
                        if (event.data === 'emptied' && --left === 0) document.title = '$DONE';
                    });
                </script>$frames</body></html>
            """.trimIndent()
            webView.loadDataWithBaseURL(WIDGET_HOST_PAGE_URL, page, "text/html", "utf-8", null)
            withTimeoutOrNull(EMPTYING) { done.await() } ?: false
        } finally {
            webView.destroy()
        }
    }

    private companion object {
        const val SLOTS = "slots"
        const val SITES = "sites"
        const val DONE = "haven-emptied"

        /** Those that were there before the sites were kept. */
        val FIRST_SITES = setOf("fediverse", "bluesky", "nostr")
        val CLOSING = 5.seconds
        val EMPTYING = 30.seconds

        /** Only says it's done when it is: anything left is tried again. */
        val EMPTYING_PAGE = """
            <!doctype html><html><body><script>
                (async function() {
                    localStorage.clear();
                    sessionStorage.clear();
                    for (const db of await indexedDB.databases()) {
                        await new Promise(function(resolve, reject) {
                            const request = indexedDB.deleteDatabase(db.name);
                            request.onsuccess = resolve;
                            request.onerror = reject;
                        });
                    }
                    for (const name of await caches.keys()) await caches.delete(name);
                    parent.postMessage('emptied', '*');
                })();
            </script></body></html>
        """.trimIndent()
    }
}

/** Has [BundledSiteStorage] there from the app's start, for sign-outs, and finish what it was doing when the app closed. */
@ContributesIntoSet(AppScope::class)
class BundledSiteStorageStartup(private val storage: BundledSiteStorage) : AppStartupHook {
    override suspend fun onAppStartup(activity: Activity) = storage.emptySignedOut()
}
