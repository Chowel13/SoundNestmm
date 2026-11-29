/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.thake.soundnest.feature.spokenword.audible.playback

import io.github.thake.soundnest.core.playback.PlaybackBackend

/**
 * [PlaybackBackend] adapter for [AudiblePlayer], living in the Audible feature package
 * so `core.playback` has no upward dependency on `feature.spokenword.audible` (DIP).
 */
object AudiblePlaybackBackend : PlaybackBackend {
    override val id: String = "audible"
    override val isActive: Boolean get() = AudiblePlayer.active.value
    override val holdsFocus: Boolean get() = AudiblePlayer.holdsFocus

    override fun isPlaying(): Boolean = AudiblePlayer.isPlaying()
    override fun isPositionMoving(): Boolean = AudiblePlayer.isPlaying() && !AudiblePlayer.isBuffering()
    override fun durationMs(): Long = AudiblePlayer.duration()
    override fun positionMs(): Long = AudiblePlayer.position()

    override fun resume() = AudiblePlayer.resume()
    override fun pause() = AudiblePlayer.pause()
    override fun next() = AudiblePlayer.next()
    override fun previous() = AudiblePlayer.previous()
    override fun seekTo(ms: Long) = AudiblePlayer.seekTo(ms)
    override fun stop() = AudiblePlayer.stop()
    override fun setSpeed(speed: Double): Boolean {
        AudiblePlayer.setSpeed(speed)
        return true
    }

    override fun skipBy(deltaMs: Long): Boolean {
        AudiblePlayer.skipBy(deltaMs)
        return true
    }
}
