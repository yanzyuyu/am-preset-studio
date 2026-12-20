package com.amstudio.app

import android.graphics.Bitmap
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class MediaRepository {
    private val bitmaps = ConcurrentHashMap<String, Bitmap>()
    private val videoFiles = ConcurrentHashMap<String, File>()
    val revision = AtomicInteger(1)

    @Volatile
    var audioFile: File? = null

    fun putBitmap(rawKey: String, bitmap: Bitmap) {
        val norm = normalizeKey(rawKey)
        bitmaps[norm] = bitmap
        val stem = norm.substringBeforeLast('.')
        if (stem.isNotBlank() && stem != norm) {
            bitmaps.putIfAbsent(stem, bitmap)
        }
        revision.incrementAndGet()
    }

    fun putVideoFile(rawKey: String, file: File) {
        videoFiles[normalizeKey(rawKey)] = file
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
        audioFile = null
        revision.incrementAndGet()
    }

    fun normalizeKey(raw: String): String {
        return raw.trim().removePrefix("am:").substringAfterLast('/').substringAfterLast('\\').lowercase()
    }
}
