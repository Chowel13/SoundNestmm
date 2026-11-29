/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.thake.soundnest.host.android

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Resolves, downloads, downsamples, and caches album cover bitmaps for [PlaybackService].
 *
 * Extracted from [PlaybackService] for SRP and DIP (injectable [OkHttpClient]).
 */
internal class CoverArtLoader(
    private val http: OkHttpClient,
    private val contentResolver: ContentResolver,
    private val maxPx: Int = DEFAULT_MAX_PX,
    cacheBytes: Int = DEFAULT_CACHE_BYTES,
) {
    private val cache = object : LruCache<String, Bitmap>(cacheBytes) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun cached(url: String?): Bitmap? = url?.let { cache.get(it) }?.takeIf { !it.isRecycled }

    fun put(url: String, bitmap: Bitmap) {
        cache.put(url, bitmap)
    }

    /** The cover as a bitmap of at most [maxPx], from a Spotify image id, a URL or a local content URI; null on failure. */
    fun fetch(url: String): Bitmap? {
        for (candidate in candidateUrls(url)) {
            val bytes = runCatching {
                if (candidate.startsWith("http")) {
                    http.newCall(Request.Builder().url(candidate).build()).execute().use { r ->
                        if (r.isSuccessful) r.body.bytes()
                        else null.also { android.util.Log.w("Myspoti", "cover http ${r.code} $candidate") }
                    }
                } else {
                    contentResolver.openInputStream(Uri.parse(candidate))?.use { it.readBytes() }
                }
            }.onFailure { android.util.Log.w("Myspoti", "cover $candidate: $it") }.getOrNull() ?: continue
            decode(bytes)?.let { return it }
        }
        return null
    }

    /** Never decodes more pixels than needed, never keeps more than [maxPx] a side. */
    private fun decode(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxPx) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= maxPx) return bitmap
        val scale = maxPx.toFloat() / longest
        return Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * scale).toInt().coerceAtLeast(1),
            (bitmap.height * scale).toInt().coerceAtLeast(1),
            true,
        ).also { if (it !== bitmap) bitmap.recycle() }
    }

    companion object {
        const val DEFAULT_MAX_PX = 640
        const val DEFAULT_CACHE_BYTES = 8 * 1024 * 1024

        /** Resolves Spotify image/mosaic URIs and orders the 640px variant before the original URL. */
        internal fun candidateUrls(url: String): List<String> {
            val resolved = when {
                url.startsWith("spotify:image:") -> "https://i.scdn.co/image/" + url.removePrefix("spotify:image:")
                url.startsWith("spotify:mosaic:") -> "https://mosaic.scdn.co/640/" + url.removePrefix("spotify:mosaic:").split(':').joinToString("")
                else -> url
            }
            return listOfNotNull(
                Covers.large(resolved).takeIf { it != resolved },
                resolved,
            ).distinct()
        }
    }
}
