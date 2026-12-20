package com.amstudio.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class MediaRepository {
    private val bitmaps = ConcurrentHashMap<String, Bitmap>()
    private val videoFiles = ConcurrentHashMap<String, File>()
    private val fontFiles = ConcurrentHashMap<String, File>()
    val revision = AtomicInteger(1)

    @Volatile
    var audioFile: File? = null

    fun putBitmap(rawKey: String, bitmap: Bitmap) {
        val norm = normalizeKey(rawKey)
        val safe = ensureArgb8888(bitmap)
        bitmaps[norm] = safe
        val stem = norm.substringBeforeLast('.')
        if (stem.isNotBlank() && stem != norm) {
            bitmaps.putIfAbsent(stem, safe)
        }
        revision.incrementAndGet()
    }

    fun putVideoFile(rawKey: String, file: File) {
        videoFiles[normalizeKey(rawKey)] = file
    }

    fun putFontFile(rawKey: String, file: File) {
        fontFiles[normalizeKey(rawKey)] = file
        val stem = normalizeKey(rawKey).substringBeforeLast('.')
        if (stem.isNotBlank()) fontFiles.putIfAbsent(stem, file)
    }

    fun findFontFile(rawName: String?): File? {
        if (rawName.isNullOrBlank()) return null
        val norm = normalizeKey(rawName)
        fontFiles[norm]?.let { return it }
        val stem = norm.substringBeforeLast('.')
        if (stem.isNotBlank()) fontFiles[stem]?.let { return it }
        val compact = stem.replace(Regex("[^a-z0-9]"), "")
        if (compact.length >= 3) {
            for ((k, f) in fontFiles) {
                val kc = k.substringBeforeLast('.').replace(Regex("[^a-z0-9]"), "")
                if (kc.contains(compact) || compact.contains(kc)) return f
            }
        }
        return null
    }

    fun findBitmapByRawKey(rawKey: String): Bitmap? {
        val norm = normalizeKey(rawKey)
        if (norm.isBlank()) return null
        bitmaps[norm]?.let { return it }
        val stem = norm.substringBeforeLast('.')
        if (stem.isNotBlank()) bitmaps[stem]?.let { return it }
        return null
    }

    fun findBitmap(layer: LayerItem): Bitmap? {
        layer.overrideMediaKey?.let { key ->
            bitmaps[normalizeKey(key)]?.let { return it }
        }
        val candidates = listOf(layer.mediaUri, layer.mediaFilename)
            .map { normalizeKey(it) }
            .filter { it.isNotBlank() }
        for (c in candidates) {
            bitmaps[c]?.let { return it }
            val stem = c.substringBeforeLast('.')
            if (stem.isNotBlank()) {
                bitmaps[stem]?.let { return it }
            }
        }
        for (c in candidates) {
            val base = c.substringAfterLast('/')
            if (base.length < 6) continue
            for ((k, bmp) in bitmaps) {
                if (k == base || k.endsWith("/$base") || k.contains(base) || (k.length >= 8 && base.contains(k))) {
                    return bmp
                }
            }
        }
        return null
    }

    fun findBitmapForSlot(slot: MediaSlot, scene: SceneDoc): Bitmap? {
        val first = scene.allLayersFlattened().firstOrNull { it.id in slot.layerIds }
        if (first != null) return findBitmap(first)
        val norm = normalizeKey(slot.sampleFilename.ifBlank { slot.sampleUri })
        return bitmaps[norm] ?: bitmaps[norm.substringBeforeLast('.')]
    }

    fun bitmapCount(): Int = bitmaps.values.toSet().size

    fun clear() {
        bitmaps.clear()
        videoFiles.clear()
        fontFiles.clear()
        audioFile = null
        revision.incrementAndGet()
    }

    fun normalizeKey(raw: String): String {
        return raw.trim().removePrefix("am:").substringAfterLast('/').substringAfterLast('\\').lowercase()
    }

    companion object {
        fun ensureArgb8888(bitmap: Bitmap): Bitmap {
            return if (bitmap.config == Bitmap.Config.ARGB_8888) {
                bitmap
            } else {
                bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: bitmap
            }
        }

        private fun applyExifMatrix(bitmap: Bitmap, orientation: Int): Bitmap {
            val matrix = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                    matrix.setRotate(180f)
                    matrix.postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_TRANSPOSE -> {
                    matrix.setRotate(90f)
                    matrix.postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
                ExifInterface.ORIENTATION_TRANSVERSE -> {
                    matrix.setRotate(-90f)
                    matrix.postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
                else -> return bitmap
            }
            return runCatching {
                val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
                if (rotated !== bitmap) bitmap.recycle()
                ensureArgb8888(rotated)
            }.getOrDefault(bitmap)
        }

        fun decodeUprightFile(file: File, maxSide: Int = 2048): Bitmap? {
            return runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
                var sample = 1
                while (bounds.outWidth / sample > maxSide || bounds.outHeight / sample > maxSide) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val decoded = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return@runCatching null
                val orientation = runCatching {
                    ExifInterface(file.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
                applyExifMatrix(ensureArgb8888(decoded), orientation)
            }.getOrNull()
        }

        fun decodeUprightBitmap(context: Context, uri: Uri, maxSide: Int = 2048): Bitmap? {
            return runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
                var sample = 1
                while (bounds.outWidth / sample > maxSide || bounds.outHeight / sample > maxSide) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val decoded = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                    ?: return@runCatching null
                val orientation = runCatching {
                    context.contentResolver.openInputStream(uri)?.use {
                        ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                    } ?: ExifInterface.ORIENTATION_NORMAL
                }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
                applyExifMatrix(ensureArgb8888(decoded), orientation)
            }.getOrNull()
        }
    }
}
