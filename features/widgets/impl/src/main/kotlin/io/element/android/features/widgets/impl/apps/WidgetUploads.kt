/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.apps

import android.util.Base64
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Haven: files a bundled bridge widget uploads (MSC4039). Its messages come to the app as text, which a file can't be in, so
 * the page Haven puts the widget in sends it ahead in parts, put together here.
 */
internal class WidgetUploads(private val folder: File) {
    private val files = HashMap<String, File>()

    /** Adds a part of the file the page calls [id]. False when it can't be, and the file is dropped. */
    @Synchronized
    fun add(id: String, base64: String): Boolean = try {
        val bytes = Base64.decode(base64, Base64.DEFAULT)
        val file = files.getOrPut(id) {
            folder.mkdirs()
            File(folder, UUID.randomUUID().toString())
        }
        if (file.length() + bytes.size > MAX_SIZE) throw IOException("The file is too big")
        file.appendBytes(bytes)
        true
    } catch (e: Exception) {
        Timber.w(e, "Couldn't take a widget's file")
        files.remove(id)?.delete()
        false
    }

    /** The file, whole, for the caller to delete. */
    @Synchronized
    fun take(id: String): File? = files.remove(id)

    @Synchronized
    fun clear() {
        files.clear()
        folder.deleteRecursively()
    }

    private companion object {
        const val MAX_SIZE = 500L * 1024 * 1024
    }
}
