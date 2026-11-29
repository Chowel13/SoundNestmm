package io.github.thake.soundnest.feature.lyrics.data

import io.github.thake.soundnest.feature.lyrics.translation.data.LyricsExtras

import android.util.Log
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Lyrics resolver, in the order of the spec (SPEC-V1 §5), with the provider map of
 * LiriQo / Syncanto (MIT, AlFarrizi-Studio / alfzcore) as reference:
 *
 * 1. Spotify's own color-lyrics, by track id: exactly what the official app shows,
 *    with its colours and credits.
 * 2. LRCLIB (lrclib.net, open API for third-party apps), line-synced or plain.
 * 3. Opt-in ("sources supplémentaires"): NetEase Cloud Music (line-synced LRC) and
 *    Genius (plain text). Off by default.
 *
 * Fallback results are only kept when title, artist and length match the track.
 * A provider failing in a row is set aside and a "no lyrics" answer is kept for a while
 * ([LyricsHealth]); [sources] and [fetchFrom] let the user pick one by hand.
 * LRCLIB asks clients to send a descriptive User-Agent; we oblige.
 */
object LyricsApi {
    private const val LRCLIB = "https://lrclib.net/api"
    private const val UA = "Myspoti (https://github.com/)"

    /** What the resolver needs to know about a track. */
    data class Track(
        val trackId: String,
        val title: String,
        val artist: String,
        val album: String,
        val durationMs: Long,
        val coverUrl: String = "",
    ) {
        val key: String get() = trackId.ifBlank { "${title.lowercase()}|${artist.substringBefore(",").trim().lowercase()}" }
    }

    // Cache by track: re-opening the lyrics (card + full screen ask for the same
    // track) is instant. A miss is cached too, but only for MISS_RETRY_MS — a
    // "not found" is often just a timeout, not a fact.
    private class Miss(val at: Long = System.currentTimeMillis())
    private const val MISS_RETRY_MS = 120_000L
    // Newest MEMORY_MAX tracks only; the older ones are on storage (LyricsDisk) or asked for again.
    private const val MEMORY_MAX = 100
    private val cache: MutableMap<String, Any> = java.util.Collections.synchronizedMap( // Lyrics | Miss
        object : LinkedHashMap<String, Any>(128, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Any>) = size > MEMORY_MAX
        }
    )
    private val inFlight = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Deferred<Lyrics?>>()
    private val health = LyricsHealth()
    // Set while one provider is asked by hand ([fetchFrom]): it is asked even when set aside.
    private val bypass = ThreadLocal<Boolean>()
    private val scope =
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    /** Set by the settings: also ask NetEase and Genius when nothing better is found. */
    @Volatile var extraSources: Boolean = false

    /**
     * Set by the settings: the user turned the extra sources off by hand. Until then Genius is still
     * asked as the last resort, when no other source has any lyrics.
     */
    @Volatile var extraSourcesOff: Boolean = false

    /** Genius on in the settings ([io.github.thake.soundnest.feature.lyrics.genius.settings.GeniusSettings]) and allowed by parental policy: off, it is never asked. */
    private val geniusOn get() = io.github.thake.soundnest.feature.lyrics.genius.settings.GeniusSettings.on && io.github.thake.soundnest.feature.parental.settings.FeatureGates.canUseGeniusMeanings()
    private val extraSourcesAllowed get() = extraSources && io.github.thake.soundnest.feature.parental.settings.FeatureGates.canUseExtraLyricSources()

    /** Set by the settings: lyrics timed word by word first (karaoke), line by line otherwise. */
    @Volatile var wordSync: Boolean = true

    /** How long a word-synced source is waited for before the line-synced ones answer instead. */
    private const val WORD_WAIT_MS = 4_000L

    /**
     * The last lyrics shown while better ones are looked for (track key → the app's own lines); read
     * a song's own with [earlyFor]: the next song's prefetch publishes its own a moment later.
     */
    val early = kotlinx.coroutines.flow.MutableStateFlow<Pair<String, Lyrics>?>(null)
    private val earlyByKey = java.util.concurrent.ConcurrentHashMap<String, Lyrics>()

    /** What [track] can show while its lyrics are still looked for, or null. */
    fun earlyFor(track: Track): Lyrics? = if (!io.github.thake.soundnest.feature.parental.settings.FeatureGates.canShowLyrics()) null else earlyByKey[track.key]

    /** Lyrics of song [key] updated with romanizations: [before] became [after]. */
    data class Romanized(val key: String, val before: Lyrics, val after: Lyrics)

    /** The last [Romanized]: an open lyrics view still showing [Romanized.before] swaps it for [Romanized.after]. */
    val romanized = kotlinx.coroutines.flow.MutableStateFlow<Romanized?>(null)

    private fun showEarly(track: Track, lyrics: Lyrics) {
        earlyByKey[track.key] = lyrics
        early.value = track.key to lyrics
    }

    fun cached(track: Track): Lyrics? = if (!io.github.thake.soundnest.feature.parental.settings.FeatureGates.canShowLyrics()) null else cache[track.key] as? Lyrics

    /** Whether [track]'s lyrics were found: nothing better is to come. */
    fun settled(track: Track): Boolean = cache[track.key] is Lyrics

    private fun wanted(track: Track): Boolean {
        if (!io.github.thake.soundnest.feature.parental.settings.FeatureGates.canShowLyrics()) return false
        if (track.title.isBlank() && track.trackId.isBlank()) return false
        return when (val c = cache[track.key]) {
            is Lyrics -> false
            is Miss -> System.currentTimeMillis() - c.at >= MISS_RETRY_MS
            else -> true
        }
    }

    // The song to warm once a song's lyrics are found ([prefetch]'s `then`), by that song's key.
    private val after = java.util.concurrent.ConcurrentHashMap<String, Track>()

    /**
     * Warm the cache in the background: [track] (the current one), then [then] (the next one) once
     * [track]'s are found.
     */
    fun prefetch(track: Track, then: Track? = null) {
        if (!io.github.thake.soundnest.feature.parental.settings.FeatureGates.canShowLyrics()) return
        if (!wanted(track)) { after.remove(track.key); then?.let { prefetch(it) }; return }
        if (then != null) after[track.key] = then
        if (inFlight.containsKey(track.key)) return
        scope.launch { runCatching { fetch(track) }; after.remove(track.key)?.let { prefetch(it) } }
    }

    fun forget(track: Track) { cache.remove(track.key); health.forgetTrack(track.key); scope.launch { diskStore.drop(track.key) } }

    /** A setting changed what is looked for: every song is read again when next shown. */
    fun forgetAll() { cache.clear(); health.forgetAll(); scope.launch { diskStore.clear() } }

    /** Bumped when the lyrics sources changed and the cache was dropped: an open lyrics view reads its song again. */
    val sourcesTick = kotlinx.coroutines.flow.MutableStateFlow(0L)

    /** What is already here for [track], from memory or storage, whole: asks no one. */
    fun known(track: Track): Lyrics? {
        if (!io.github.thake.soundnest.feature.parental.settings.FeatureGates.canShowLyrics()) return null
        val found = when (val c = cache[track.key]) {
            is Lyrics -> c
            is Miss -> null
            else -> diskStore.read(track.key)
        }
        return found?.takeIf { it.synced && it.uncapped && !it.isEmpty }
    }

    suspend fun fetch(track: Track): Lyrics? {
        if (!io.github.thake.soundnest.feature.parental.settings.FeatureGates.canShowLyrics()) return null
        when (val c = cache[track.key]) {
            is Lyrics -> return c
            is Miss -> if (System.currentTimeMillis() - c.at < MISS_RETRY_MS) return null
        }
        // One request per track even when the card and the full screen ask together.
        val job = synchronized(inFlight) {
            inFlight[track.key] ?: scope.async(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                diskStore.read(track.key)?.also { cache[track.key] = it } ?: resolve(track)
            }.also { created ->
                inFlight[track.key] = created
                created.invokeOnCompletion {
                    inFlight.remove(track.key, created)
                    after.remove(track.key)?.let { prefetch(it) }
                }
                created.start()
            }
        }
        // A cancelled card only stops waiting; the shared request owns cleanup.
        return job.await()
    }

    /**
     * A provider that can be asked for a song by hand ("Try another source"). [id] goes to
     * [fetchFrom]; [name] is shown as it is (a brand, not translated); [words]: it can time the
     * words; [setAside]: why it is not asked by itself for now (a run of failures), null when it is.
     */
    data class Source(val id: String, val name: String, val words: Boolean = false, val setAside: String? = null)

    private fun allSetAside(ids: List<String>): String? =
        ids.map { health.reason(it) }.takeIf { r -> r.isNotEmpty() && r.all { it != null } }?.first()

    private fun <T> byHand(block: () -> T): T {
        bypass.set(true)
        try {
            return block()
        } finally {
            bypass.remove()
        }
    }

    private val providerRegistry: LyricsProviderRegistry by lazy {
        LyricsProviderRegistry(
            listOf(
                DelegateLyricsProvider(
                    id = "spotify",
                    displayName = "Spotify",
                    supportsWordSync = true,
                    isExtraSource = false,
                    requiresTrackId = true,
                    healthIds = emptyList(),
                    labelMatcher = { p, hasColors -> p == "spotify" || hasColors },
                    manualFetcher = { track -> fromSpotify(track) },
                ),
                DelegateLyricsProvider(
                    id = "amll",
                    displayName = "AMLL TTML DB",
                    supportsWordSync = true,
                    isExtraSource = true,
                    requiresTrackId = true,
                    labelMatcher = { p, _ -> "amll" in p },
                    manualFetcher = { track -> byHand { fromAmll(track.trackId) } },
                ),
                DelegateLyricsProvider(
                    id = "lyricsplus",
                    displayName = "LyricsPlus",
                    supportsWordSync = true,
                    isExtraSource = true,
                    healthIds = LYRICS_PLUS,
                    labelMatcher = { p, _ -> "lyricsplus" in p },
                    manualFetcher = { track ->
                        byHand {
                            fromLyricsPlus(
                                track.title.trim(),
                                cleanTitle(track.title),
                                track.artist.substringBefore(",").trim(),
                                track.durationMs,
                            )
                        }
                    },
                ),
                DelegateLyricsProvider(
                    id = "lrcred",
                    displayName = "lrc.red",
                    supportsWordSync = true,
                    isExtraSource = true,
                    labelMatcher = { p, _ -> "lrc.red" in p },
                    manualFetcher = { track ->
                        byHand {
                            fromLrcRed(
                                track.title.trim(),
                                cleanTitle(track.title),
                                track.artist.substringBefore(",").trim(),
                                track.durationMs,
                            )
                        }
                    },
                ),
                DelegateLyricsProvider(
                    id = "kugou",
                    displayName = "Kugou",
                    supportsWordSync = true,
                    isExtraSource = true,
                    labelMatcher = { p, _ -> "kugou" in p },
                    manualFetcher = { track ->
                        byHand {
                            fromKugou(
                                cleanTitle(track.title),
                                track.artist.substringBefore(",").trim(),
                                track.durationMs,
                            )
                        }
                    },
                ),
                DelegateLyricsProvider(
                    id = "lrclib",
                    displayName = "LRCLIB",
                    supportsWordSync = false,
                    isExtraSource = false,
                    labelMatcher = { p, _ -> "lrclib" in p },
                    manualFetcher = { track ->
                        val title = cleanTitle(track.title)
                        val artist = track.artist.substringBefore(",").trim()
                        val durationSec = (track.durationMs / 1000).toInt()
                        byHand {
                            lrclibGet(title, artist, track.album, durationSec)
                                ?: lrclibSearch("$LRCLIB/search?track_name=${enc(title)}&artist_name=${enc(artist)}", title, artist, durationSec)
                                ?: lrclibSearch("$LRCLIB/search?track_name=${enc(title)}", title, artist, durationSec)
                        }
                    },
                ),
                DelegateLyricsProvider(
                    id = "netease",
                    displayName = "NetEase",
                    supportsWordSync = true,
                    isExtraSource = true,
                    labelMatcher = { p, _ -> "netease" in p },
                    manualFetcher = { track ->
                        val title = cleanTitle(track.title)
                        val artist = track.artist.substringBefore(",").trim()
                        val durationSec = (track.durationMs / 1000).toInt()
                        byHand { fromNetEaseWords(title, artist, track.durationMs) ?: fromNetEase(title, artist, durationSec) }
                    },
                ),
                DelegateLyricsProvider(
                    id = "genius",
                    displayName = "Genius",
                    supportsWordSync = false,
                    isExtraSource = false,
                    requiresGenius = true,
                    labelMatcher = { p, _ -> "genius" in p },
                    manualFetcher = { track ->
                        byHand { fromGenius(cleanTitle(track.title), track.artist.substringBefore(",").trim()) }
                    },
                ),
            ),
        )
    }

    /** The providers that can be tried for [track], in the order the resolver prefers them. */
    fun sources(track: Track): List<Source> = providerRegistry.availableSources(
        track = track,
        canShowLyrics = io.github.thake.soundnest.feature.parental.settings.FeatureGates.canShowLyrics(),
        canUseExtraSources = io.github.thake.soundnest.feature.parental.settings.FeatureGates.canUseExtraLyricSources(),
        geniusOn = geniusOn,
        setAsideReason = ::allSetAside,
    )

    /** The [Source.id] the shown [lyrics] came from, or null when unknown. */
    fun sourceOf(lyrics: Lyrics): String? = providerRegistry.sourceIdOf(lyrics)

    /**
     * The lyrics of [track] from the provider [sourceId] alone ([Source.id]), asked at once (a
     * set-aside provider, a cached "no lyrics" and the cache of the song do not count). What it gives
     * replaces the song's lyrics in memory and storage; null (nothing changes) when it has none.
     */
    suspend fun fetchFrom(track: Track, sourceId: String): Lyrics? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val provider = providerRegistry.find(sourceId) ?: return@withContext null
        val allowed = providerRegistry.isAllowed(
            provider = provider,
            canShowLyrics = io.github.thake.soundnest.feature.parental.settings.FeatureGates.canShowLyrics(),
            canUseExtraSources = io.github.thake.soundnest.feature.parental.settings.FeatureGates.canUseExtraLyricSources(),
            geniusOn = geniusOn,
        )
        if (!allowed) return@withContext null
        val spotify = if (provider.alignToSpotifyWhenManual) runCatching { fromSpotify(track) }.getOrNull() else null
        val found = try {
            provider.fetchManual(track)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d("LyricsApi", "$sourceId by hand: ${e.javaClass.simpleName}")
            null
        }
        val lyrics = found?.takeIf { !it.isEmpty } ?: return@withContext null
        // Words from another recording follow Spotify's own timing when that can be checked, and keep its colours.
        val chosen = if (lyrics.wordSynced && spotify != null) (alignTo(lyrics, spotify) ?: lyrics).copy(colors = spotify.colors) else lyrics
        cache[track.key] = chosen
        diskStore.write(track.key, chosen)
        Log.d("LyricsApi", "${track.title}: ${chosen.lines.size} lines from ${chosen.provider} (chosen: $sourceId)")
        chosen
    }

    private suspend fun resolve(track: Track): Lyrics? = try { coroutineScope {
        var result = if (wordSync) wordFirst(track) else fromSpotify(track) ?: lineFallbacks(track)
        // Nothing anywhere: Genius's plain text, unless the user turned the extra sources off.
        if (result == null && !extraSources && !extraSourcesOff && geniusOn)
            result = asking("genius", track) { fromGenius(cleanTitle(track.title), track.artist.substringBefore(",").trim()) }
        cache[track.key] = result ?: Miss()
        result?.let { diskStore.write(track.key, it) }
        Log.d("LyricsApi", "${track.title}: ${result?.let { "${it.lines.size} lines from ${it.provider}, synced=${it.synced}, words=${it.wordSynced}" } ?: "none"}")
        result
    } } finally {
        earlyByKey.remove(track.key)
    }

    private val diskStore = LyricsDiskStore(
        dirProvider = {
            val files = io.github.thake.soundnest.core.di.Graph.app.filesDir
            // lyrics_cache1 kept word timings moved by a wrong pairing (God's Plan off by 74 s): dropped once.
            java.io.File(files, "lyrics_cache1").takeIf { it.exists() }?.deleteRecursively()
            java.io.File(files, "lyrics_cache2").also { it.mkdirs() }
        },
        logWarn = { msg -> Log.w("LyricsApi", msg) },
    )

    /**
     * [block] (blocking requests) waited for [ms] at most: a request going on past it is left to end
     * on its own, its answer unused. A time limit around the request itself never cut it (nothing
     * in it suspends), so a slow source held the lines of the next ones for up to 20 s.
     */
    private suspend fun <T> within(ms: Long, block: () -> T?): T? =
        kotlinx.coroutines.withTimeoutOrNull(ms) { scope.async { block() }.await() }

    /**
     * [to] with the backing vocals (and the singers) of the first of [asked] that has them, put on
     * the same lines, when [to] has none: Spotify never times them apart, LyricsPlus and lrc.red
     * (Apple Music's) do, and they are asked anyway.
     */
    private suspend fun withBacks(to: Lyrics, vararg asked: kotlinx.coroutines.Deferred<Lyrics?>): Lyrics {
        if (LyricsExtras.hasBacks(to)) return to
        for (a in asked) {
            val from = a.await()?.takeIf { LyricsExtras.hasBacks(it) } ?: continue
            return LyricsExtras.carry(to, from)
        }
        return to
    }

    /**
     * "Word by word" (the setting): the sources with each word's time come first — Spotify's own
     * when it has them, then LyricsPlus, lrc.red and Kugou, asked together; the line-synced
     * chain after them. Spotify's colours are kept whoever gives the words.
     */
    private suspend fun wordFirst(track: Track): Lyrics? = coroutineScope {
        if (!io.github.thake.soundnest.feature.parental.settings.FeatureGates.canUseExtraLyricSources()) {
            val sp = fromSpotify(track)
            if (sp != null) {
                showEarly(track, sp)
                return@coroutineScope sp
            }
            return@coroutineScope lineFallbacks(track)
        }
        // The catalogues are asked with the full title: "Old Town Road - Remix" cut down to
        // "Old Town Road" found the original (1:53), refused for its length (reported: lyrics
        // not complete). The comparison still uses the title without its asides.
        val asked = track.title.trim()
        val title = cleanTitle(track.title)
        val artist = track.artist.substringBefore(",").trim()
        val durationMs = track.durationMs
        val spotify = async { fromSpotify(track) }
        val plus = async { within(WORD_WAIT_MS) { asking("lyricsplus", track) { fromLyricsPlus(asked, title, artist, durationMs) } } }
        val red = async { within(WORD_WAIT_MS) { asking("lrcred", track) { fromLrcRed(asked, title, artist, durationMs) } } }
        val kugou = async { within(WORD_WAIT_MS) { asking("kugou", track) { fromKugou(title, artist, durationMs) } } }
        // Hand-timed syllable by syllable by its community (CC0), found by the song's Spotify id.
        val amll = async { within(WORD_WAIT_MS) { asking("amll", track) { fromAmll(track.trackId) } } }
        val netease = async { within(WORD_WAIT_MS) { asking("netease", track) { fromNetEaseWords(title, artist, durationMs) } } }
        val sp = spotify.await()
        // Shown at once while the word timings or the backing vocals are looked for (reported: lyrics slow to come).
        if (sp != null) showEarly(track, sp)
        if (sp != null && sp.wordSynced && sp.uncapped) {
            kugou.cancel(); netease.cancel()
            return@coroutineScope withBacks(sp, amll, plus, red)
        }
        // Without Spotify's own (no account, or none for the song) every catalogue still answers.
        val words = (amll.await()?.takeIf { it.wordSynced } ?: plus.await()?.takeIf { it.wordSynced } ?: red.await()?.takeIf { it.wordSynced }
            ?: netease.await()?.takeIf { it.wordSynced } ?: kugou.await())?.takeIf { it.wordSynced }
        when {
            words != null -> alignTo(words, sp)?.copy(colors = sp?.colors)?.let { withBacks(it, amll, plus, red) } ?: sp
            sp != null -> sp
            else -> lineFallbacks(track)
        }
    }

    /**
     * Word timings come from another recording's catalogue (Apple Music, Kugou): its intro can be
     * a little longer or shorter than Spotify's (reported: "mal synchro"). When Spotify times the
     * same lines, the words are moved by the usual gap between the two (the median of the lines
     * found in both, in order), so they follow Spotify's own audio.
     *
     * Only lines that appear once on each side are paired: a chorus sung five times paired its
     * first copy with a later one (God's Plan was moved by 74 s on three such lines). The gaps
     * must agree and stay within an intro's length; otherwise the words are not trusted (null)
     * and Spotify's own lines are shown.
     */
    private fun alignTo(words: Lyrics, spotify: Lyrics?): Lyrics? =
        LyricsAlignment.alignTo(words, spotify) { msg -> Log.d("LyricsApi", msg) }

    /** Nothing from Spotify: LRCLIB, then (opt-in) NetEase and Genius, then Kugou. */
    private suspend fun lineFallbacks(track: Track): Lyrics? = coroutineScope {
            val title = cleanTitle(track.title)
            val artist = track.artist.substringBefore(",").trim()
            val durationSec = (track.durationMs / 1000).toInt()
            val allowExtra = extraSourcesAllowed
            val netease = if (allowExtra) async { asking("netease", track) { fromNetEase(title, artist, durationSec) } } else null
            val genius = if (allowExtra && geniusOn) async { asking("genius", track) { fromGenius(title, artist) } } else null
            val lrclib = asking("lrclib", track) {
                val exact = async { lrclibGet(title, artist, track.album, durationSec) }
                val fuzzy = async { lrclibSearch("$LRCLIB/search?track_name=${enc(title)}&artist_name=${enc(artist)}", title, artist, durationSec) }
                exact.await() ?: fuzzy.await()
                    ?: lrclibSearch("$LRCLIB/search?track_name=${enc(title)}", title, artist, durationSec)
            }
            val ne = netease?.await()
            // Synced beats plain; NetEase's translation and romanization follow the lines of LRCLIB when it wins.
            when {
                lrclib != null && lrclib.synced -> LyricsExtras.carry(lrclib, ne)
                ne != null && ne.synced -> ne
                else -> (if (allowExtra) asking("kugou", track) { fromKugou(title, artist, track.durationMs) } else null) ?: lrclib ?: ne ?: genius?.await()
            }
    }

    // ── 1. Spotify color-lyrics ──
    private suspend fun fromSpotify(track: Track): Lyrics? {
        if (track.trackId.isBlank()) return null
        val sp = runCatching { io.github.thake.soundnest.host.android.SoundNestRuntime.api.extras.lyrics("spotify:track:${track.trackId}") }
            .onFailure { Log.d("LyricsApi", "spotify lyrics miss for ${track.trackId}: ${it.message}") }
            .getOrNull() ?: return null
        if (sp.lines.isEmpty()) return null
        val bg = sp.background
        val text = sp.text
        val hi = sp.highlight
        return Lyrics(
            lines = sp.lines.map { l -> LyricLine(l.startMs, l.text, l.words?.map { w -> LyricWord(w.startMs, w.startMs, w.text) }) },
            synced = sp.synced,
            language = sp.language,
            provider = sp.provider ?: "Spotify",
            colors = if (bg != null && text != null && hi != null) LyricsColors(bg, text, hi) else null,
        )
    }

    // ── 4. NetEase Cloud Music (line-synced LRC) ──
    private fun fromNetEase(title: String, artist: String, durationSec: Int): Lyrics? {
        val search = httpGet("https://music.163.com/api/search/get?s=${enc("$title $artist")}&type=1&limit=6", timeoutMs = 6000, provider = "netease")
            ?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
        val songs = search.optJSONObject("result")?.optJSONArray("songs") ?: return null
        for (i in 0 until songs.length()) {
            val song = songs.optJSONObject(i) ?: continue
            val songArtist = song.optJSONArray("artists")?.optJSONObject(0)?.optString("name").orEmpty()
            if (!isPlausibleMatch(song.optString("name"), songArtist, (song.optLong("duration") / 1000).toInt(), title, artist, durationSec)) continue
            // tlyric: a translation (in Chinese), romalrc: the romanization, both timed like the lyrics (rv=-1 asks for the latter).
            val o = httpGet("https://music.163.com/api/song/lyric?id=${song.optLong("id")}&lv=1&kv=1&tv=-1&rv=-1", timeoutMs = 6000, provider = "netease")
                ?.let { runCatching { JSONObject(it) }.getOrNull() } ?: continue
            val lrc = o.optJSONObject("lrc")?.optString("lyric").orEmpty()
            // Credit lines ("作词 : …") come first in NetEase LRC.
            val plain = parseLrc(lrc).filter { it.text.isNotBlank() && !it.text.contains(" : ") }
            if (plain.isEmpty()) continue
            val lines = LyricsExtras.attach(plain,
                parseLrc(o.optJSONObject("tlyric")?.optString("lyric").orEmpty()),
                parseLrc(o.optJSONObject("romalrc")?.optString("lyric").orEmpty()))
            return Lyrics(lines = lines, synced = lines.any { it.timeMs > 0 }, provider = "NetEase Cloud Music",
                translationLanguage = if (lines.any { it.translation != null }) "zh" else null)
        }
        return null
    }

    // ── Word by word: AMLL TTML DB (community-made syllable timings, CC0, on GitHub) ──
    private const val AMLL = "https://raw.githubusercontent.com/amll-dev/amll-ttml-db/main"

    /** The song's TTML in the AMLL database, by its Spotify id ([folder] "spotify-lyrics") or its NetEase id ("ncm-lyrics"). */
    private fun fromAmll(id: String, folder: String = "spotify-lyrics"): Lyrics? {
        if (id.isBlank() || !id.all { it.isLetterOrDigit() }) return null
        val ttml = httpGet("$AMLL/$folder/$id.ttml", timeoutMs = 5000, provider = "amll") ?: return null
        return parseTtml(ttml)?.copy(provider = "AMLL TTML DB")
    }

    // ── Word by word: NetEase Cloud Music (its YRC, else the AMLL file of the same NetEase song) ──
    private fun fromNetEaseWords(title: String, artist: String, durationMs: Long): Lyrics? {
        val search = httpGet("https://music.163.com/api/search/get?s=${enc("$title $artist")}&type=1&limit=6", timeoutMs = 6000, provider = "netease")
            ?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
        val songs = search.optJSONObject("result")?.optJSONArray("songs") ?: return null
        for (i in 0 until songs.length()) {
            val song = songs.optJSONObject(i) ?: continue
            val songArtist = song.optJSONArray("artists")?.optJSONObject(0)?.optString("name").orEmpty()
            if (!isPlausibleMatch(song.optString("name"), songArtist, (song.optLong("duration") / 1000).toInt(), title, artist, (durationMs / 1000).toInt())) continue
            val id = song.optLong("id")
            val o = httpGet("https://music.163.com/api/song/lyric/v1?id=$id&lv=-1&yv=-1&tv=-1&rv=-1", timeoutMs = 6000, provider = "netease")
                ?.let { runCatching { JSONObject(it) }.getOrNull() }
            val lines = o?.optJSONObject("yrc")?.optString("lyric")?.let(::parseYrc).orEmpty()
            if (lines.isNotEmpty()) {
                val all = LyricsExtras.attach(lines,
                    parseLrc(o?.optJSONObject("tlyric")?.optString("lyric").orEmpty()),
                    parseLrc(o?.optJSONObject("romalrc")?.optString("lyric").orEmpty()))
                return Lyrics(lines = all, synced = true, provider = "NetEase Cloud Music",
                    translationLanguage = if (all.any { it.translation != null }) "zh" else null)
            }
            return fromAmll(id.toString(), "ncm-lyrics")
        }
        return null
    }

    /**
     * NetEase's word-timed lyrics (YRC): a line per row, `[start,length]` in ms then each word as
     * `(start,length,0)text`. Rows of credits are JSON objects (`{"t":…}`) and are left out, as are
     * the "作词 : …" credit lines.
     */
    internal fun parseYrc(yrc: String): List<LyricLine> = yrc.lineSequence().mapNotNull { row ->
        val head = yrcLine.find(row) ?: return@mapNotNull null
        val words = yrcWord.findAll(row, head.range.last + 1).map { m ->
            val start = m.groupValues[1].toLong()
            LyricWord(start, start + m.groupValues[2].toLong(), m.groupValues[3])
        }.filter { it.text.isNotEmpty() }.toList()
        val text = words.joinToString("") { it.text }.replace(spaces, " ").trim()
        if (text.isEmpty() || text.contains(" : ")) null
        else LyricLine(head.groupValues[1].toLong(), text, words)
    }.toList()

    private val yrcLine = Regex("""^\[(\d+),(\d+)]""")
    private val yrcWord = Regex("""\((\d+),(\d+),\d+\)([^(]*)""")

    // ── 5. Genius (plain text from the song page) ──
    private fun fromGenius(title: String, artist: String): Lyrics? {
        // Turned off in the settings (also asked by hand, from an older menu): no request at all.
        if (!geniusOn) return null
        // Translation and romanization pages take some of the first hits.
        val search = httpGet("https://genius.com/api/search/song?per_page=10&q=${enc("$title $artist")}", timeoutMs = 6000, provider = "genius")
            ?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
        val hits = search.optJSONObject("response")?.optJSONArray("sections")?.optJSONObject(0)?.optJSONArray("hits") ?: return null
        for (i in 0 until hits.length()) {
            val r = hits.optJSONObject(i)?.optJSONObject("result") ?: continue
            val primary = r.optJSONObject("primary_artist")?.optString("name").orEmpty()
            if (!geniusMatch(r.optString("title"), r.optString("artist_names"), primary, title, artist)) continue
            val html = httpGet(r.optString("url"), timeoutMs = 8000, provider = "genius") ?: continue
            val text = geniusText(html) ?: continue
            val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() && !(it.startsWith("[") && it.endsWith("]")) }
            if (lines.isEmpty()) continue
            return Lyrics(lines = lines.map { LyricLine(0, it) }, synced = false, provider = "Genius")
        }
        return null
    }

    /**
     * A Genius hit is the song: one of its artists is ours and its title is ours, either without
     * what Genius adds in brackets ("Kendrick Lamar (Ft. Rihanna)", "IU (아이유)", a romanized title
     * "夜に駆ける (Yoru Ni Kakeru)") or co-artists ("Stromae & Pomme"). The titles must still be the
     * same ("Hello Again" is not "Hello"): Genius gives no length to tell two songs apart.
     */
    internal fun geniusMatch(candTitle: String, artistNames: String, primaryArtist: String, title: String, artist: String): Boolean {
        val names = artistNames.replace(geniusAside, "")
        val artists = names.split(',', '&', '/') + names + primaryArtist.replace(geniusAside, "")
        if (matchKey(artist).isEmpty() || artists.none { it.isNotBlank() && LyricsMatch.sameArtist(it.trim(), artist) }) return false
        fun bare(t: String) = cleanTitle(t).let { c -> matchKey(c.replace(lastAside, "")).ifEmpty { matchKey(c) } }
        return overlaps(bare(candTitle), bare(title))
    }

    private val geniusAside = Regex("""\s*\([^)]*\)""")
    private val lastAside = Regex("""\s*\([^)]*\)\s*$""")

    private val geniusContainer = Regex("<div[^>]*data-lyrics-container=\"true\"[^>]*>", RegexOption.IGNORE_CASE)
    // Above the lyrics, in the first container: the contributors, the translations and the song's description.
    private val geniusHeader = Regex("<div[^>]*data-exclude-from-selection=\"true\"[^>]*>", RegexOption.IGNORE_CASE)
    // Built once: tidy() runs on every line of a parsed song and every word of a word-synced one.
    private val spaces = Regex("\\s+")
    private val htmlBreak = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)

    /** Where the div whose content starts at [from] closes (nested divs balanced), or -1. */
    private fun divEnd(html: String, from: Int): Int {
        var depth = 1
        var i = from
        while (i < html.length) {
            when {
                html.startsWith("<div", i, ignoreCase = true) -> depth++
                html.startsWith("</div", i, ignoreCase = true) -> { depth--; if (depth == 0) return i }
            }
            i++
        }
        return -1
    }

    /** [part] without Genius's header blocks (see [geniusHeader]). */
    internal fun withoutGeniusHeader(part: String): String {
        var out = part
        while (true) {
            val m = geniusHeader.find(out) ?: return out
            val end = divEnd(out, m.range.last + 1).takeIf { it >= 0 } ?: return out
            val close = out.indexOf('>', end).takeIf { it >= 0 } ?: return out
            out = out.removeRange(m.range.first, close + 1)
        }
    }

    /** The lyrics containers of a Genius song page, as plain text (nested divs balanced). */
    internal fun geniusText(html: String): String? {
        val parts = geniusContainer.findAll(html).mapNotNull { m ->
            val start = m.range.last + 1
            divEnd(html, start).takeIf { it >= 0 }?.let { html.substring(start, it) }
        }.toList()
        if (parts.isEmpty()) return null
        return parts.joinToString("\n") { part ->
            androidx.core.text.HtmlCompat.fromHtml(withoutGeniusHeader(part).replace(htmlBreak, "\n"), androidx.core.text.HtmlCompat.FROM_HTML_MODE_LEGACY)
                .toString()
        }.trim().takeIf { it.isNotEmpty() }
    }

    // ── 2. LRCLIB ──
    private fun lrclibGet(title: String, artist: String, album: String, durationSec: Int): Lyrics? {
        val url = buildString {
            append("$LRCLIB/get?track_name=").append(enc(title))
            append("&artist_name=").append(enc(artist))
            if (album.isNotBlank()) append("&album_name=").append(enc(album))
            if (durationSec > 0) append("&duration=").append(durationSec)
        }
        val o = httpGet(url, provider = "lrclib")?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
        if (!isPlausibleMatch(o.optString("trackName"), o.optString("artistName"), o.optInt("duration"), title, artist, durationSec)) return null
        return parseLrclib(o)
    }

    private fun lrclibSearch(url: String, title: String, artist: String, durationSec: Int): Lyrics? {
        val arr = httpGet(url, provider = "lrclib")?.let { runCatching { JSONArray(it) }.getOrNull() } ?: return null
        // Of the plausible candidates, prefer synced lyrics, then the closest duration.
        var best: JSONObject? = null
        var bestScore = Long.MAX_VALUE
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val dur = o.optInt("duration", 0)
            if (!isPlausibleMatch(o.optString("trackName"), o.optString("artistName"), dur, title, artist, durationSec)) continue
            val hasSynced = o.optString("syncedLyrics").isNotBlank() && !o.isNull("syncedLyrics")
            val diff = if (durationSec > 0 && dur > 0) kotlin.math.abs(dur - durationSec).toLong() else 0L
            val score = diff + (if (hasSynced) 0 else 100_000)
            if (score < bestScore) { bestScore = score; best = o }
        }
        return best?.let { parseLrclib(it) }
    }

    private fun parseLrclib(o: JSONObject): Lyrics? {
        val synced = o.optString("syncedLyrics").takeIf { it.isNotBlank() && !o.isNull("syncedLyrics") }
        if (synced != null) {
            val lines = parseLrc(synced)
            if (lines.isNotEmpty()) return Lyrics(lines, synced = true, provider = "LRCLIB")
        }
        val plain = o.optString("plainLyrics").takeIf { it.isNotBlank() && !o.isNull("plainLyrics") } ?: return null
        return Lyrics(plain.split("\n").map { LyricLine(0L, it) }, synced = false, provider = "LRCLIB")
    }

    // ── Word by word: LyricsPlus (Apple Music's timing, by title / artist / length) ──
    private const val LYRICS_PLUS_ORDER = "apple,lyricsplus,musixmatch-word,qq,deezer,musixmatch"
    private val LYRICS_PLUS = listOf("https://lyricsplus.binimum.org", "https://lyricsplus.prjktla.my.id")

    private fun fromLyricsPlus(asked: String, title: String, artist: String, durationMs: Long): Lyrics? {
        // Apple Music first (the source wanted most), then the index's own and the others, word-timed before line-timed.
        val q = "title=${enc(asked)}&artist=${enc(artist)}&source=$LYRICS_PLUS_ORDER" + if (durationMs > 0) "&duration=${durationMs / 1000}" else ""
        for (base in LYRICS_PLUS) {
            val body = httpGet("$base/v2/lyrics/get?$q", timeoutMs = 5000, provider = base) ?: continue
            val o = runCatching { JSONObject(body) }.getOrNull() ?: continue
            val meta = o.optJSONObject("metadata")
            if (meta != null && !sameSong(meta.optString("title"), meta.optString("artist"), parseClock(meta.optString("totalDuration")), title, artist, durationMs)) return null
            return lyricsPlusLines(o) ?: continue
        }
        return null
    }

    /**
     * LyricsPlus's answer as lyrics. A line's backing vocals (`isBackground` syllables) are kept
     * apart from its words, `element.singer` ("v1", "v2") says who sings, and `translation` /
     * `transliteration` (a text, or an object with a `text`) are taken when a line has them.
     */
    internal fun lyricsPlusLines(o: JSONObject): Lyrics? {
        val meta = o.optJSONObject("metadata")
        val arr = o.optJSONArray("lyrics") ?: return null
        var translationLanguage: String? = null
        val lines = ArrayList<LyricLine>()
        for (i in 0 until arr.length()) {
            val l = arr.optJSONObject(i) ?: continue
            val syl = l.optJSONArray("syllabus")
            val all = syl?.let { s -> (0 until s.length()).mapNotNull { j -> s.optJSONObject(j) } }.orEmpty()
            fun word(w: JSONObject): LyricWord { val t = w.optLong("time"); return LyricWord(t, t + w.optLong("duration"), w.optString("text")) }
            var words = all.filterNot { it.optBoolean("isBackground") }.map(::word).takeIf { it.isNotEmpty() }
            var back = all.filter { it.optBoolean("isBackground") }.map(::word).takeIf { it.isNotEmpty() }
            // A line of backing vocals only is a line of its own.
            if (words == null && back != null) { words = back; back = null }
            val text = words?.joinToString("") { it.text }?.trim() ?: l.optString("text").trim()
            if (text.isEmpty()) continue
            val tr = l.opt("translation")
            val translation = textOf(tr)?.takeIf { LyricsMatch.key(it) != LyricsMatch.key(text) }
            if (translation != null && translationLanguage == null) translationLanguage = (tr as? JSONObject)?.optString("lang")?.ifBlank { null }
            val roman = textOf(l.opt("transliteration"))?.takeIf { LyricsMatch.key(it) != LyricsMatch.key(text) }
            lines += LyricLine(l.optLong("time"), text, words, translation, roman,
                voice = voiceOf(l.optJSONObject("element")?.optString("singer")),
                background = back?.joinToString("") { it.text }?.let(::backingText), backgroundWords = back)
        }
        if (lines.isEmpty()) return null
        val source = meta?.optString("source").orEmpty()
        return Lyrics(lines, synced = true, language = meta?.optString("language")?.takeIf { it.isNotBlank() },
            provider = if (source.contains("apple", true)) "Apple Music · LyricsPlus" else "LyricsPlus",
            translationLanguage = translationLanguage.takeIf { lines.any { it.translation != null } })
    }

    /** A string, or the `text` of an object: what a source gives as a translation or a romanization. */
    private fun textOf(v: Any?): String? =
        when (v) { is String -> v; is JSONObject -> v.optString("text"); else -> null }?.trim()?.ifEmpty { null }

    /** "v1" → 1, "v2" → 2; Apple's "v1000" (everyone) → 0; anything else is unknown. */
    internal fun voiceOf(agent: String?): Int? = LyricsParsers.voiceOf(agent)

    /** Backing vocals as plain text: "(Woo-hoo)" → "Woo-hoo". */
    private fun backingText(s: String): String? = LyricsParsers.backingText(s)

    // ── Word by word: lrc.red (Apple Music TTML, found by ISRC) ──
    private fun fromLrcRed(asked: String, title: String, artist: String, durationMs: Long): Lyrics? {
        val search = httpGet("https://lrc.red/search.json?q=${enc("$asked $artist")}", timeoutMs = 5000, provider = "lrcred") ?: return null
        val hits = runCatching { JSONObject(search).optJSONArray("hits") }.getOrNull() ?: return null
        val hit = (0 until hits.length()).mapNotNull { hits.optJSONObject(it) }.firstOrNull {
            sameSong(it.optString("title"), it.optString("artist"), (it.optDouble("duration", 0.0) * 1000).toLong(), title, artist, durationMs)
        } ?: return null
        val isrc = hit.optString("isrc").takeIf { it.isNotBlank() } ?: return null
        val ttml = httpGet("https://lrc.red/s/${enc(isrc)}.ttml", timeoutMs = 6000, provider = "lrcred") ?: return null
        return parseTtml(ttml)?.copy(provider = "Apple Music · lrc.red")
    }

    internal fun parseTtml(xml: String, newParser: () -> org.xmlpull.v1.XmlPullParser = { android.util.Xml.newPullParser() }): Lyrics? =
        LyricsParsers.parseTtml(xml, newParser)

    private fun parseClock(v: String?): Long = LyricsParsers.parseClockMs(v)

    // ── Word by word: Kugou (its own catalogue, strong in Asian music; KRC, encrypted) ──
    private fun fromKugou(title: String, artist: String, durationMs: Long): Lyrics? {
        val search = httpGet("https://lyrics.kugou.com/search?ver=1&man=yes&client=pc&keyword=${enc("$artist - $title")}" +
            (if (durationMs > 0) "&duration=$durationMs" else ""), timeoutMs = 5000, provider = "kugou") ?: return null
        val cands = runCatching { JSONObject(search).optJSONArray("candidates") }.getOrNull() ?: return null
        val c = (0 until cands.length()).mapNotNull { cands.optJSONObject(it) }.firstOrNull {
            sameSong(it.optString("song"), it.optString("singer"), it.optLong("duration"), title, artist, durationMs)
        } ?: return null
        val dl = httpGet("https://lyrics.kugou.com/download?ver=1&client=pc&id=${c.optString("id")}&accesskey=${c.optString("accesskey")}&fmt=krc&charset=utf8", timeoutMs = 5000, provider = "kugou") ?: return null
        val content = runCatching { JSONObject(dl).optString("content") }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val krc = LyricsParsers.decodeKrc(content) { android.util.Base64.decode(it, android.util.Base64.DEFAULT) } ?: return null
        return LyricsParsers.parseKrc(krc)
    }

    /**
     * The same song for the word-timed sources: one of its artists is ours, the title is ours
     * (asides left out, either may be longer), and the length is within 4 s when both are known.
     */
    internal fun sameSong(candTitle: String, candArtist: String, candDurationMs: Long, title: String, artist: String, durationMs: Long): Boolean {
        if (matchKey(artist).isEmpty() || (candArtist.split(',', '&', '、', '/') + candArtist).none { LyricsMatch.sameArtist(it, artist) }) return false
        val t = matchKey(title); val ct = matchKey(cleanTitle(candTitle))
        if (t.isEmpty() || !(ct == t || ct.startsWith(t) || t.startsWith(ct))) return false
        return durationMs <= 0 || candDurationMs <= 0 || kotlin.math.abs(candDurationMs - durationMs) <= 4_000
    }

    // ── Matching ──
    // Strip the noise Spotify puts in titles that other catalogues don't have:
    // "Song - 2011 Remaster", "Song (feat. X)", "Song [Bonus Track]".
    private val featTag = Regex("""\s*[(\[][^)\]]*(feat\.?|ft\.?|with )[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)
    private val bracketTag = Regex("""\s*[(\[][^)\]]*(remaster|remastered|live|version|edit|mono|stereo|deluxe|bonus)[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)
    private fun cleanTitle(title: String) =
        title.substringBefore(" - ").replace(featTag, "").replace(bracketTag, "").trim()

    // Letters and digits only, accents and case folded away ("Rosalía" is "rosalia").
    internal fun matchKey(s: String) = LyricsMatch.key(s)
    // Exact normalized identity is conservative: ambiguous fallbacks are rejected.
    private fun overlaps(a: String, b: String) = a.isNotEmpty() && a == b

    /**
     * Fallback hits are only used when they are the same song: same artist (accents and the
     * order of its words aside), same title (either may carry extras), and a similar length
     * when both are known.
     */
    internal fun isPlausibleMatch(
        candTitle: String, candArtist: String, candDurationSec: Int,
        title: String, artist: String, durationSec: Int,
    ): Boolean {
        if (!LyricsMatch.sameArtist(candArtist, artist)) return false
        if (!overlaps(matchKey(cleanTitle(candTitle)), matchKey(title))) return false
        return durationSec <= 0 || candDurationSec <= 0 || kotlin.math.abs(candDurationSec - durationSec) <= 3
    }

    private fun parseLrc(lrc: String): List<LyricLine> = LyricsParsers.parseLrc(lrc)

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /**
     * A GET, its body on a 200, else null. [provider] (the health id, see [LyricsHealth]): a 5xx, a
     * 429 or an exception counts against it, any other answer (a 404 too) is an answer; a provider
     * set aside is not asked at all, unless asked for by hand ([fetchFrom]).
     */
    private fun httpGet(spec: String, timeoutMs: Int = 5000, provider: String? = null): String? {
        if (provider != null && bypass.get() != true) health.reason(provider)?.let {
            Log.d("LyricsApi", "$provider set aside ($it)")
            health.skipped()
            return null
        }
        return runCatching {
            io.github.thake.soundnest.feature.system.settings.DataSaver.check()
            val conn = (URL(spec).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Accept", "application/json, text/html;q=0.9, */*;q=0.8")
            }
            try {
                val code = conn.responseCode
                if (code != 200) {
                    Log.d("LyricsApi", "HTTP $code for $spec")
                    if (provider == null) health.skipped()
                    else if (code >= 500 || code == 429 || code == 408) health.failed(provider)
                    else health.answered(provider)
                    return null
                }
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                provider?.let(health::answered)
                body
            } finally {
                conn.disconnect()
            }
        }.getOrElse {
            Log.d("LyricsApi", "request failed: ${it.message}")
            if (provider == null || it is io.github.thake.soundnest.feature.system.settings.DataSaver.Blocked) health.skipped() else health.failed(provider)
            null
        }
    }

    /**
     * [provider]'s answer for [track]: not asked again for [LyricsHealth.MISSING_MS] after it had
     * no lyrics (a failed or skipped request is not "no lyrics": it is asked again).
     */
    private inline fun asking(provider: String, track: Track, block: () -> Lyrics?): Lyrics? {
        if (health.isMissing(track.key, provider)) return null
        val lostBefore = health.lostCount()
        val found = block()
        if (found == null && health.lostCount() == lostBefore) health.noteMissing(track.key, provider)
        return found
    }
}
