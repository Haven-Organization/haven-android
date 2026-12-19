/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.apps

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import android.webkit.ValueCallback
import android.webkit.WebChromeClient.FileChooserParams
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import timber.log.Timber

/** Haven: has the user pick files for a widget's file field, with the system's picker. The widget gets only those. */
internal class WidgetFileChooser(private val context: Context) {
    var launch: (Intent) -> Unit = {}
    private var waiting: ValueCallback<Array<Uri>>? = null

    fun open(callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
        answer(null)
        waiting = callback
        val types = mimeTypes(params.acceptTypes.orEmpty().toList())
        val intent = Intent(Intent.ACTION_GET_CONTENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(types.singleOrNull() ?: "*/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, params.mode == FileChooserParams.MODE_OPEN_MULTIPLE)
        if (types.size > 1) intent.putExtra(Intent.EXTRA_MIME_TYPES, types.toTypedArray())
        try {
            launch(intent)
        } catch (e: ActivityNotFoundException) {
            Timber.w(e, "No app to pick a file with")
            answer(null)
        }
        return true
    }

    fun onResult(resultCode: Int, data: Intent?) {
        val clip = data?.clipData
        val picked = when {
            resultCode != Activity.RESULT_OK -> emptyList()
            clip != null && clip.itemCount > 0 -> (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
            else -> listOfNotNull(data?.data)
        }
        // The app that was picked with says what was: it mustn't name Haven's own files
        answer(picked.filter { it.scheme == "content" && it.authority?.startsWith(context.packageName) == false }.takeIf { it.isNotEmpty() })
    }

    fun answer(files: List<Uri>?) {
        // It has to be answered, or the field never opens again
        waiting?.onReceiveValue(files?.toTypedArray())
        waiting = null
    }
}

/** A file field's accept, whose entries can be extensions, as MIME types. Empty for any file. */
private fun mimeTypes(accept: List<String>): List<String> {
    val entries = accept.flatMap { it.split(',') }.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
    val types = entries.map { if (it.startsWith(".")) MimeTypeMap.getSingleton().getMimeTypeFromExtension(it.drop(1)) else it }
    // One Android doesn't know: anything can be picked, rather than not that
    return if (null in types) emptyList() else types.filterNotNull().distinct()
}

@Composable
internal fun rememberWidgetFileChooser(): WidgetFileChooser {
    val context = LocalContext.current
    val chooser = remember { WidgetFileChooser(context.applicationContext) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { chooser.onResult(it.resultCode, it.data) }
    chooser.launch = launcher::launch
    DisposableEffect(Unit) {
        onDispose { chooser.answer(null) }
    }
    return chooser
}
