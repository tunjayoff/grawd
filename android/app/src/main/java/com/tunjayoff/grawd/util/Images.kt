package com.tunjayoff.grawd.util

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/** The size that fits into a square of [maxDim] without changing the aspect ratio; never larger than the original. */
internal fun fitInto(width: Int, height: Int, maxDim: Int): Pair<Int, Int> {
    val longest = maxOf(width, height)
    if (longest <= maxDim) return width to height
    val scale = maxDim.toDouble() / longest
    return (width * scale).toInt().coerceAtLeast(1) to (height * scale).toInt().coerceAtLeast(1)
}

/**
 * Decodes straight to the wanted size. Decoding a 50 MP photo first and scaling it afterwards would need
 * 200 MB for a moment. Returns null when the image cannot be read.
 */
suspend fun decodeScaled(source: ImageDecoder.Source, maxDim: Int): Bitmap? = withContext(Dispatchers.IO) {
    try {
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val (width, height) = fitInto(info.size.width, info.size.height, maxDim)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSize(width, height)
        }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null // The permission to read the shared image has expired
    }
}
