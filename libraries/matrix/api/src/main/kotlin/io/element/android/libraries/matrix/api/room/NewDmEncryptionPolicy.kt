/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.matrix.api.room

/**
 * Haven: what the homeserver says about encrypting a new DM.
 *
 * @param defaultOn the `default` of the well-known `io.element.e2ee`: false when the server turns encryption off by default.
 * @param forceDisabled the well-known `io.element.e2ee.force_disable`: encryption can't be turned on.
 * @param forcedOnForPrivate the server encrypts every room made with `preset: private_chat` (`io.element.e2ee_forced.private`).
 * @param forcedOnForTrustedPrivate the same for `preset: trusted_private_chat` (`io.element.e2ee_forced.trusted_private`).
 */
data class NewDmEncryptionPolicy(
    val defaultOn: Boolean = true,
    val forceDisabled: Boolean = false,
    val forcedOnForPrivate: Boolean = false,
    val forcedOnForTrustedPrivate: Boolean = false,
) {
    /** True when the server will encrypt the room whatever is asked; [onlyOwner] picks the preset. */
    fun isForcedOn(onlyOwner: Boolean): Boolean = if (onlyOwner) forcedOnForPrivate else forcedOnForTrustedPrivate

    /** The value the toggle is locked to, or null when the user can choose. */
    fun lockedValue(onlyOwner: Boolean): Boolean? = when {
        isForcedOn(onlyOwner) -> true
        forceDisabled -> false
        else -> null
    }

    /** What the toggle starts at. */
    fun initialValue(onlyOwner: Boolean): Boolean = lockedValue(onlyOwner) ?: defaultOn
}
