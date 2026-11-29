/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.thake.soundnest.automix

import java.security.MessageDigest

/**
 * Core acoustic constants and hashing helpers owned by [io.github.thake.soundnest.automix],
 * keeping `automix` free of reverse dependencies on `automix.segue`.
 */
object AutomixConstants {
    /** The band where two bass lines mask each other. Fixed at analysis time. */
    const val BASS_LOW_HZ = 20.0
    const val BASS_HIGH_HZ = 150.0

    /** Lowercase hex-encoded SHA-256 digest of [bytes]. */
    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
