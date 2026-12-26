package com.pambayun.nbawidget.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File

/**
 * Decodes logos/headshots near their on-screen size so list binds and caches
 * cannot inflate full-resolution network bitmaps into the process heap.
 */
internal object BitmapSampler {

    fun decodeBytes(bytes: ByteArray, targetPx: Int): Bitmap? {
        if (bytes.isEmpty() || targetPx <= 0) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val opts = BitmapFactory.Options().apply {
            inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, targetPx, targetPx)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        return scaleDownIfNeeded(decoded, targetPx)
    }

    fun decodeFile(file: File, targetPx: Int): Bitmap? {
        if (!file.exists() || file.length() == 0L || targetPx <= 0) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val opts = BitmapFactory.Options().apply {
            inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, targetPx, targetPx)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
        return scaleDownIfNeeded(decoded, targetPx)
    }

    fun scaleDownIfNeeded(src: Bitmap, targetPx: Int): Bitmap {
        if (src.width <= targetPx && src.height <= targetPx) return src
        val scaled = Bitmap.createScaledBitmap(src, targetPx, targetPx, true)
        if (scaled !== src && !src.isRecycled) {
            src.recycle()
        }
        return scaled
    }

    fun calculateInSampleSize(width: Int, height: Int, reqWidth: Int, reqHeight: Int): Int {
        var inSampleSize = 1
        if (height > reqHeight || width > reqWidth) {
            var halfHeight = height / 2
            var halfWidth = width / 2
            while (halfHeight / inSampleSize >= reqHeight && halfWidth / inSampleSize >= reqWidth) {
                inSampleSize *= 2
            }
        }
        return inSampleSize.coerceAtLeast(1)
    }

    fun cacheSizeKb(bitmap: Bitmap): Int = (bitmap.byteCount / 1024).coerceAtLeast(1)
}
