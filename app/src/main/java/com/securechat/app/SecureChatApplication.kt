package com.securechat.app

import android.app.Application
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.core.graphics.drawable.toDrawable
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.DataSource
import coil.disk.DiskCache
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.key.Keyer
import coil.memory.MemoryCache
import coil.request.Options
import com.securechat.app.crypto.KeyManager
import com.securechat.app.update.UpdateWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest

class SecureChatApplication : Application(), ImageLoaderFactory {

    override fun onCreate() {
        super.onCreate()
        KeyManager.init(this)
        UpdateWorker.schedule(this)
    }

    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .components {
                add(DataUriKeyer())
                add(DataUriFetcher.Factory())
            }
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.20)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizeBytes(100L * 1024L * 1024L)
                    .build()
            }
            .respectCacheHeaders(false)
            .crossfade(true)
            .build()
    }
}

private class DataUriKeyer : Keyer<Uri> {
    override fun key(data: Uri, options: Options): String? {
        val raw = data.toString()
        if (!raw.startsWith("data:image/", ignoreCase = true)) return null
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
        return "data_uri:" + digest.joinToString("") { "%02x".format(it) }
    }
}

/**
 * Decodes `data:image/...;base64,...` URIs for Coil on [Dispatchers.IO]
 * so inline image attachments decode off the main thread and cache cleanly.
 */
private class DataUriFetcher(
    private val dataUri: String,
    private val options: Options
) : Fetcher {

    override suspend fun fetch(): FetchResult = withContext(Dispatchers.IO) {
        val commaIndex = dataUri.indexOf(',')
        require(commaIndex > 0) { "Invalid data URI" }
        val header = dataUri.substring(0, commaIndex)
        require(header.contains(";base64", ignoreCase = true)) { "Unsupported data URI encoding" }

        val payload = dataUri.substring(commaIndex + 1)
        val bytes = Base64.decode(payload, Base64.DEFAULT)

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)

        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxDim = 1600)
        }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOptions)
            ?: error("Failed to decode base64 image")

        DrawableResult(
            drawable = bitmap.toDrawable(options.context.resources),
            isSampled = decodeOptions.inSampleSize > 1,
            dataSource = DataSource.MEMORY
        )
    }

    private fun calculateInSampleSize(width: Int, height: Int, maxDim: Int): Int {
        var sampleSize = 1
        var w = width
        var h = height
        while (w > maxDim || h > maxDim) {
            w /= 2
            h /= 2
            sampleSize *= 2
        }
        return sampleSize.coerceAtLeast(1)
    }

    class Factory : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            val raw = data.toString()
            if (!raw.startsWith("data:image/", ignoreCase = true)) return null
            return DataUriFetcher(raw, options)
        }
    }
}
