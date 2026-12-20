package com.amstudio.app

import android.graphics.Bitmap
import android.graphics.Color

data class KeyframeSpec(val t: Float, val values: FloatArray, val easing: EasingSpec)

data class AnimProp(
    val defaultValues: FloatArray,
    val keys: List<KeyframeSpec> = emptyList(),
) {
    fun sample(t: Float): FloatArray {
        if (keys.isEmpty()) return defaultValues
        if (keys.size == 1 || t <= keys.first().t) return keys.first().values
        if (t >= keys.last().t) return keys.last().values
        for (i in 0 until keys.size - 1) {
            val a = keys[i]
            val b = keys[i + 1]
            if (t in a.t..b.t) {
                val span = b.t - a.t
                val u = if (span > 0f) ((t - a.t) / span).toDouble() else 0.0
                val k = Easing.eval(b.easing, u).toFloat()
                val len = minOf(a.values.size, b.values.size)
                return FloatArray(len) { idx -> a.values[idx] + (b.values[idx] - a.values[idx]) * k }
            }
        }
        return keys.last().values
    }

    fun scalar(t: Float, fallback: Float = 0f): Float = sample(t).firstOrNull() ?: fallback
}

data class EffectItem(
    val id: String,
    val rawId: String,
    var enabled: Boolean,
    val params: MutableMap<String, AnimProp>,
)

data class MediaEntry(
    val uri: String,
    val filename: String,
    val type: String,
    val width: Int,
    val height: Int,
)

data class LayerItem(
    val id: String,
    var kind: String,
    val shape: String,
    var label: String,
    var visible: Boolean,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val blend: String,
    val mediaUri: String,
    var mediaFilename: String,
    val mediaFillMode: String,
    var width: Float,
    var height: Float,
    var fillColor: Int = Color.parseColor("#FF3B7BF6"),
    var text: String = "",
    var userScale: Float = 1f,
    var userRotation: Float = 0f,
    var userOpacity: Float = 1f,
    val location: AnimProp,
    val scale: AnimProp,
    val rotation: AnimProp,
    val opacity: AnimProp,
    val effects: MutableList<EffectItem>,
    var overrideBitmapKey: String? = null,
    var overrideName: String? = null,
)

data class SceneDoc(
    val title: String,
    val width: Int,
    val height: Int,
    val fps: Int,
    val totalTimeMs: Long,
    val bgColor: Int,
    val layers: MutableList<LayerItem>,
    val mediaMap: Map<String, MediaEntry>,
    val bitmaps: MutableMap<String, Bitmap> = mutableMapOf(),
    val sourceXml: String = "",
)
