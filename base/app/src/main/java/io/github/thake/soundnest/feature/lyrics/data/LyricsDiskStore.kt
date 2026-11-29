/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.thake.soundnest.feature.lyrics.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * Persistent LRU disk cache for synced lyrics (one JSON file per track key).
 *
 * Extracted from [LyricsApi] with injectable directory and clock seams for SRP & DIP.
 */
internal class LyricsDiskStore(
    private val dirProvider: () -> File?,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val logWarn: (String) -> Unit = {},
    private val maxFiles: Int = DEFAULT_MAX_FILES,
    private val maxAgeMs: Long = DEFAULT_MAX_AGE_MS,
) {
    private val dir: File? by lazy { runCatching { dirProvider() }.getOrNull() }
    private var writes = 0

    private fun file(key: String): File? {
        val sha = MessageDigest.getInstance("SHA-1").digest(key.toByteArray())
        return dir?.let { File(it, sha.joinToString("") { b -> "%02x".format(b) } + ".json") }
    }

    fun read(key: String): Lyrics? = runCatching {
        val f = file(key)?.takeIf { it.exists() } ?: return null
        val o = JSONObject(f.readText())
        if (o.getString("key") != key) return null
        val now = clockMs()
        if (now - o.getLong("at") > maxAgeMs) {
            f.delete()
            return null
        }
        f.setLastModified(now) // used just now: it stays
        decode(o)
    }.onFailure { logWarn("unreadable lyrics file: ${it.javaClass.simpleName}") }.getOrNull()

    fun write(key: String, lyrics: Lyrics) {
        if (!lyrics.synced || !lyrics.uncapped || lyrics.isEmpty) return
        runCatching {
            val f = file(key) ?: return
            val o = encode(lyrics).put("key", key).put("at", clockMs())
            io.github.thake.soundnest.core.util.writeTextSafely(f, o.toString(), sync = false)
            if (++writes % 20 == 0) prune()
        }.onFailure { logWarn("could not keep lyrics: ${it.javaClass.simpleName}") }
    }

    fun drop(key: String) {
        runCatching { file(key)?.delete() }
    }

    fun clear() {
        runCatching { dir?.listFiles()?.forEach { it.delete() } }
    }

    internal fun prune() {
        dir?.listFiles { f -> f.name.endsWith(".json") }
            ?.sortedByDescending { it.lastModified() }
            ?.drop(maxFiles)
            ?.forEach { it.delete() }
    }

    companion object {
        const val DEFAULT_MAX_FILES = 300
        const val DEFAULT_MAX_AGE_MS = 14 * 24 * 3_600_000L

        fun encode(l: Lyrics): JSONObject = JSONObject()
            .put("synced", l.synced)
            .put("language", l.language)
            .put("provider", l.provider)
            .put("trl", l.translationLanguage)
            .put("colors", l.colors?.let { JSONArray(listOf(it.background, it.text, it.highlight)) })
            .put(
                "lines",
                JSONArray().also { arr ->
                    l.lines.forEach { line ->
                        arr.put(
                            JSONObject().put("t", line.timeMs).put("x", line.text).also { lo ->
                                line.words?.let { ws -> lo.put("w", wordsJson(ws)) }
                                line.translation?.let { lo.put("tr", it) }
                                line.romanization?.let { lo.put("ro", it) }
                                line.voice?.let { lo.put("v", it) }
                                line.background?.let { lo.put("bg", it) }
                                line.backgroundWords?.let { lo.put("bw", wordsJson(it)) }
                            },
                        )
                    }
                },
            )

        private fun wordsJson(ws: List<LyricWord>): JSONArray = JSONArray().also { wa ->
            ws.forEach { w -> wa.put(JSONArray(listOf(w.startMs, w.endMs, w.text))) }
        }

        private fun wordsOf(wa: JSONArray?): List<LyricWord>? = wa?.let {
            List(it.length()) { j ->
                it.getJSONArray(j).let { w -> LyricWord(w.getLong(0), w.getLong(1), w.getString(2)) }
            }
        }

        // Entries written before translations, voices and backing vocals existed lack their keys: they read as none.
        fun decode(o: JSONObject): Lyrics {
            val colors = o.optJSONArray("colors")?.let { LyricsColors(it.getInt(0), it.getInt(1), it.getInt(2)) }
            val lines = o.getJSONArray("lines").let { arr ->
                List(arr.length()) { i ->
                    val lo = arr.getJSONObject(i)
                    LyricLine(
                        timeMs = lo.getLong("t"),
                        text = lo.getString("x"),
                        words = wordsOf(lo.optJSONArray("w")),
                        translation = lo.optString("tr").ifEmpty { null },
                        romanization = lo.optString("ro").ifEmpty { null },
                        voice = if (lo.has("v")) lo.optInt("v") else null,
                        background = lo.optString("bg").ifEmpty { null },
                        backgroundWords = wordsOf(lo.optJSONArray("bw")),
                    )
                }
            }
            return Lyrics(
                lines = lines,
                synced = o.getBoolean("synced"),
                language = o.optString("language").takeIf { it.isNotEmpty() && it != "null" },
                provider = o.optString("provider").takeIf { it.isNotEmpty() && it != "null" },
                colors = colors,
                translationLanguage = o.optString("trl").takeIf { it.isNotEmpty() && it != "null" },
            )
        }
    }
}
