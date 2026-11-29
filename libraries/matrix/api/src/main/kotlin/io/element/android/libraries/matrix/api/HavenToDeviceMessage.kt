/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.matrix.api

/**
 * Haven: a to-device message of a custom type (webxdc realtime packets), decrypted when it came encrypted.
 * See [MatrixClient.havenToDeviceMessages].
 */
class HavenToDeviceMessage(
    /** Who sent it: for an encrypted message, the sender its encryption vouches for. */
    val sender: String,
    val eventType: String,
    /** The message's content, as JSON. */
    val contentJson: String,
    /** Whether it came encrypted. */
    val encrypted: Boolean,
)
