/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.thake.soundnest.feature.lyrics.data

/**
 * Strategy contract for an individual lyrics source (OCP).
 *
 * Adding a new lyrics provider only requires registering a [LyricsProvider] implementation
 * in [LyricsProviderRegistry], eliminating duplicated provider switches in [LyricsApi].
 */
internal interface LyricsProvider {
    val id: String
    val displayName: String
    val supportsWordSync: Boolean
    val isExtraSource: Boolean
    val requiresGenius: Boolean get() = false
    val requiresTrackId: Boolean get() = false
    /** Health-tracker keys checked for set-aside status (empty = never set aside). */
    val healthIds: List<String> get() = listOf(id)
    /** Whether manual selection should align word timings against Spotify's lines. */
    val alignToSpotifyWhenManual: Boolean get() = supportsWordSync && id != "spotify"

    fun matchesProviderLabel(providerLabelLower: String, hasColors: Boolean): Boolean

    suspend fun fetchManual(track: LyricsApi.Track): Lyrics?
}

/**
 * Registry of ordered [LyricsProvider]s handling source discovery, label matching,
 * policy gating, and manual fetch dispatch.
 */
internal class LyricsProviderRegistry(
    private val providers: List<LyricsProvider>,
) {
    private val byId: Map<String, LyricsProvider> = providers.associateBy { it.id }

    fun find(id: String): LyricsProvider? = byId[id]

    fun isAllowed(
        provider: LyricsProvider,
        canShowLyrics: Boolean,
        canUseExtraSources: Boolean,
        geniusOn: Boolean,
    ): Boolean {
        if (!canShowLyrics) return false
        if (provider.isExtraSource && !canUseExtraSources) return false
        if (provider.requiresGenius && !geniusOn) return false
        return true
    }

    fun availableSources(
        track: LyricsApi.Track,
        canShowLyrics: Boolean,
        canUseExtraSources: Boolean,
        geniusOn: Boolean,
        setAsideReason: (List<String>) -> String?,
    ): List<LyricsApi.Source> {
        if (!canShowLyrics) return emptyList()
        return providers.mapNotNull { p ->
            if (!isAllowed(p, canShowLyrics, canUseExtraSources, geniusOn)) return@mapNotNull null
            if (p.requiresTrackId && track.trackId.isBlank()) return@mapNotNull null
            val reason = if (p.healthIds.isEmpty()) null else setAsideReason(p.healthIds)
            LyricsApi.Source(p.id, p.displayName, p.supportsWordSync, reason)
        }
    }

    fun sourceIdOf(lyrics: Lyrics): String? {
        val label = lyrics.provider.orEmpty().lowercase()
        val hasColors = lyrics.colors != null
        return providers.firstOrNull { it.matchesProviderLabel(label, false) }?.id
            ?: providers.firstOrNull { it.matchesProviderLabel(label, hasColors) }?.id
    }
}

/** Convenience adapter for registering provider lambdas without boilerplate subclasses. */
internal class DelegateLyricsProvider(
    override val id: String,
    override val displayName: String,
    override val supportsWordSync: Boolean,
    override val isExtraSource: Boolean,
    override val requiresGenius: Boolean = false,
    override val requiresTrackId: Boolean = false,
    override val healthIds: List<String> = listOf(id),
    private val labelMatcher: (providerLabelLower: String, hasColors: Boolean) -> Boolean,
    private val manualFetcher: suspend (LyricsApi.Track) -> Lyrics?,
) : LyricsProvider {
    override fun matchesProviderLabel(providerLabelLower: String, hasColors: Boolean): Boolean =
        labelMatcher(providerLabelLower, hasColors)

    override suspend fun fetchManual(track: LyricsApi.Track): Lyrics? = manualFetcher(track)
}
