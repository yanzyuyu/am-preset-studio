package com.amstudio.app

import com.amstudio.engine.AmXmlNode
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

fun parseArgbColor(raw: String?, fallback: Int): Int {
    if (raw.isNullOrBlank()) return fallback
    val hex = raw.trim().removePrefix("#")
    return when (hex.length) {
        6 -> hex.toLongOrNull(16)?.let { (0xFF000000L or it).toInt() } ?: fallback
        8 -> hex.toLongOrNull(16)?.toInt() ?: fallback
        else -> fallback
    }
}

fun argbToFloatArray(color: Int): FloatArray {
    val a = ((color ushr 24) and 0xFF) / 255f
    val r = ((color ushr 16) and 0xFF) / 255f
    val g = ((color ushr 8) and 0xFF) / 255f
    val b = (color and 0xFF) / 255f
    return floatArrayOf(r, g, b, a)
}

fun floatArrayToArgb(values: FloatArray, fallback: Int): Int {
    if (values.size < 3) return fallback
    val r = (values[0].coerceIn(0f, 1f) * 255f).toInt()
    val g = (values[1].coerceIn(0f, 1f) * 255f).toInt()
    val b = (values[2].coerceIn(0f, 1f) * 255f).toInt()
    val a = ((values.getOrElse(3) { 1f }).coerceIn(0f, 1f) * 255f).toInt()
    return (a shl 24) or (r shl 16) or (g shl 8) or b
}

fun formatArgbColor(color: Int): String {
    return String.format("#%08X", color)
}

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
                val u = if (span > 1e-6f) ((t - a.t) / span).toDouble() else 0.0
                val k = Easing.eval(b.easing, u).toFloat()
                val len = minOf(a.values.size, b.values.size)
                return FloatArray(len) { idx ->
                    val v = a.values[idx] + (b.values[idx] - a.values[idx]) * k
                    if (v.isFinite()) v else a.values[idx]
                }
            }
        }
        return keys.last().values
    }

    fun scalar(t: Float, fallback: Float = 0f): Float {
        val v = sample(t).firstOrNull() ?: fallback
        return if (v.isFinite()) v else fallback
    }
}

data class EffectItem(
    val id: String,
    val rawId: String,
    var enabled: Boolean,
    val params: MutableMap<String, AnimProp>,
    val label: String = id,
    val userParamOverrides: MutableMap<String, Float> = mutableMapOf(),
) {
    fun param(name: String, t: Float, fallback: Float = 0f): Float {
        return userParamOverrides[name] ?: params[name]?.scalar(t, fallback) ?: fallback
    }
}

data class MediaEntry(
    val uri: String,
    val filename: String,
    val title: String,
    val type: String,
    val width: Int,
    val height: Int,
)

data class MediaSlot(
    val slotKey: String,
    val label: String,
    val kind: String,
    val layerIds: List<String>,
    val sampleUri: String,
    val sampleFilename: String,
    val isOverlayBlend: Boolean,
)

data class Placement(
    val x: Float,
    val y: Float,
    val scaleX: Float,
    val scaleY: Float,
    val rotationDeg: Float,
    val pivotX: Float,
    val pivotY: Float,
    val opacity: Float,
)

data class LayerItem(
    val id: String,
    val parentId: String?,
    var kind: String,
    val shape: String,
    var label: String,
    var visible: Boolean,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val blend: String,
    val fillType: String,
    val mediaUri: String,
    var mediaFilename: String,
    val mediaFillMode: String,
    val mediaCrop: FloatArray?,
    val sizeAnim: AnimProp,
    val cornerRadiusAnim: AnimProp,
    val fillColorAnim: AnimProp,
    var fillColorInt: Int,
    var text: String = "",
    var textSizePx: Float = 54f,
    var textWrapWidth: Float = 512f,
    var textAlign: String = "center",
    val location: AnimProp,
    val pivot: AnimProp,
    val scale: AnimProp,
    val rotation: AnimProp,
    val opacity: AnimProp,
    var userOffsetX: Float = 0f,
    var userOffsetY: Float = 0f,
    var userScale: Float = 1f,
    var userRotation: Float = 0f,
    var userOpacity: Float = 1f,
    val effects: MutableList<EffectItem>,
    val groupChildren: MutableList<LayerItem> = mutableListOf(),
    val groupWidth: Int = 1080,
    val groupHeight: Int = 1920,
    val groupInTimeMs: Long = 0L,
    val groupSpeed: Float = 1f,
    var overrideMediaKey: String? = null,
    var overrideLabel: String? = null,
    var textEdited: Boolean = false,
    var textSizeEdited: Boolean = false,
    var colorEdited: Boolean = false,
) {
    fun hasLiftEffect(): Boolean = effects.any {
        it.enabled && (it.id == "lift" || it.id == "backdrop" || it.rawId == "absent.backdrop" || it.rawId == "com.alightcreative.effects.lift")
    }

    fun isOverlayBlend(): Boolean = blend == "screen" || blend == "add" || blend == "linear-dodge" || blend == "lighten"

    fun localTimeNorm(timeMs: Long): Float {
        val span = (endTimeMs - startTimeMs).coerceAtLeast(1L)
        return ((timeMs - startTimeMs).toFloat() / span.toFloat()).coerceIn(0f, 1f)
    }

    fun slotKey(): String {
        val raw = mediaUri.ifBlank { mediaFilename }.trim()
        return raw.removePrefix("am:").lowercase()
    }
}

data class SceneDoc(
    val docId: Long,
    val title: String,
    val width: Int,
    val height: Int,
    val fps: Int,
    val totalTimeMs: Long,
    val bgColor: Int,
    val layers: MutableList<LayerItem>,
    val mediaMap: Map<String, MediaEntry>,
    val audioUri: String = "",
    val sourceXml: String = "",
    val migratedRoot: AmXmlNode? = null,
) {
    fun allLayersFlattened(): List<LayerItem> {
        val out = mutableListOf<LayerItem>()
        fun walk(list: List<LayerItem>) {
            for (layer in list) {
                out.add(layer)
                if (layer.groupChildren.isNotEmpty()) walk(layer.groupChildren)
            }
        }
        walk(layers)
        return out
    }

    fun collectMediaSlots(): List<MediaSlot> {
        val grouped = linkedMapOf<String, MutableList<LayerItem>>()
        for (layer in allLayersFlattened()) {
            if (layer.kind != "image" && layer.kind != "video") continue
            val key = layer.slotKey().ifBlank { "layer:${layer.id}" }
            grouped.getOrPut(key) { mutableListOf() }.add(layer)
        }
        val slots = mutableListOf<MediaSlot>()
        var fotoIndex = 1
        for ((key, items) in grouped) {
            val first = items.first()
            val allOverlay = items.all { it.isOverlayBlend() }
            val title = first.overrideLabel
                ?: if (first.kind == "video" && allOverlay) "Overlay ${fotoIndex}"
                else "Foto ${fotoIndex}"
            fotoIndex += 1
            slots.add(
                MediaSlot(
                    slotKey = key,
                    label = title,
                    kind = first.kind,
                    layerIds = items.map { it.id },
                    sampleUri = first.mediaUri,
                    sampleFilename = first.mediaFilename,
                    isOverlayBlend = allOverlay,
                ),
            )
        }
        return slots
    }

    fun resolveWorldPlacement(siblings: List<LayerItem>, layer: LayerItem, timeMs: Long, depth: Int = 0): Placement {
        val own = resolveOwnPlacement(layer, timeMs)
        if (depth >= 16 || layer.parentId.isNullOrBlank()) return own
        val parent = siblings.firstOrNull { it.id == layer.parentId && it !== layer } ?: return own
        val pp = resolveWorldPlacement(siblings, parent, timeMs, depth + 1)
        val rad = pp.rotationDeg * (PI / 180.0)
        val cosR = cos(rad).toFloat()
        val sinR = sin(rad).toFloat()
        val lx = own.x * pp.scaleX
        val ly = own.y * pp.scaleY
        val rx = lx * cosR - ly * sinR
        val ry = lx * sinR + ly * cosR
        val wx = pp.x + rx
        val wy = pp.y + ry
        return Placement(
            x = if (wx.isFinite()) wx else own.x,
            y = if (wy.isFinite()) wy else own.y,
            scaleX = if ((own.scaleX * pp.scaleX).isFinite()) own.scaleX * pp.scaleX else own.scaleX,
            scaleY = if ((own.scaleY * pp.scaleY).isFinite()) own.scaleY * pp.scaleY else own.scaleY,
            rotationDeg = if ((own.rotationDeg + pp.rotationDeg).isFinite()) own.rotationDeg + pp.rotationDeg else own.rotationDeg,
            pivotX = own.pivotX,
            pivotY = own.pivotY,
            opacity = (own.opacity * pp.opacity).coerceIn(0f, 1f),
        )
    }

    private fun resolveOwnPlacement(layer: LayerItem, timeMs: Long): Placement {
        val tNorm = layer.localTimeNorm(timeMs)
        val spanMs = (layer.endTimeMs - layer.startTimeMs).coerceAtLeast(1L)
        val loc = layer.location.sample(tNorm)
        val piv = layer.pivot.sample(tNorm)
        val scl = layer.scale.sample(tNorm)
        var x = loc.getOrElse(0) { 0f } + layer.userOffsetX
        var y = loc.getOrElse(1) { 0f } + layer.userOffsetY
        val px = piv.getOrElse(0) { 0f }
        val py = piv.getOrElse(1) { 0f }
        var sx = scl.getOrElse(0) { 1f } * layer.userScale
        var sy = scl.getOrElse(1) { scl.getOrElse(0) { 1f } } * layer.userScale
        var rot = layer.rotation.scalar(tNorm, 0f) + layer.userRotation
        var op = (layer.opacity.scalar(tNorm, 1f) * layer.userOpacity).coerceIn(0f, 1f)
        val elapsedSec = (timeMs - layer.startTimeMs) / 1000.0
        val localMs = (timeMs - layer.startTimeMs).toFloat()

        for (fx in layer.effects) {
            if (!fx.enabled) continue
            when (fx.id) {
                "oscillate" -> {
                    val angle = fx.param("angle", tNorm, 45f) * (PI / 180.0)
                    val freq = fx.param("freq", tNorm, 2f).toDouble()
                    val mag = fx.param("mag", tNorm, 25f).toDouble()
                    val phase = fx.param("phase", tNorm, 0f).toDouble()
                    val shift = sin((elapsedSec * freq + phase) * PI * 2.0) * mag
                    x += (cos(angle) * shift).toFloat()
                    y += (sin(angle) * shift).toFloat()
                }
                "swing" -> {
                    val freq = fx.param("freq", tNorm, 1.5f).toDouble()
                    val a1 = fx.param("a1", tNorm, -8f)
                    val a2 = fx.param("a2", tNorm, 8f)
                    val phase = fx.param("phase", tNorm, 0f).toDouble()
                    val wave = (sin((elapsedSec * freq + phase) * PI * 2.0) * 0.5 + 0.5).toFloat()
                    rot += a1 + (a2 - a1) * wave
                }
                "spin" -> {
                    val rpm = fx.param("rpm", tNorm, 0.5f).toDouble()
                    rot += (elapsedSec * rpm * 360.0).toFloat()
                }
                "shake" -> {
                    val speed = fx.param("speed", tNorm, 12f).toDouble()
                    val mag = fx.param("mag", tNorm, 20f).toDouble()
                    val angle = fx.param("angle", tNorm, 0f) * (PI / 180.0)
                    val seed = (layer.id.hashCode() and 0xFF) * 0.13
                    val n1 = sin(elapsedSec * speed * 6.283 + seed) * cos(elapsedSec * speed * 3.17 + seed)
                    val n2 = cos(elapsedSec * speed * 5.13 + seed * 1.7) * sin(elapsedSec * speed * 2.41)
                    val dx = n1 * mag
                    val dy = n2 * mag * 0.7
                    x += (dx * cos(angle) - dy * sin(angle)).toFloat()
                    y += (dx * sin(angle) + dy * cos(angle)).toFloat()
                }
                "transform" -> {
                    val offset = fx.params["offset"]?.sample(tNorm)
                    if (offset != null) {
                        x += offset.getOrElse(0) { 0f }
                        y += offset.getOrElse(1) { 0f }
                    }
                    val scaleVal = fx.param("scale", tNorm, 1f)
                    if (scaleVal.isFinite() && scaleVal != 0f) {
                        sx *= scaleVal
                        sy *= scaleVal
                    }
                    rot += fx.param("angle", tNorm, 0f)
                }
                "fade" -> {
                    val inMs = fx.param("inTime", tNorm, 0f) * 1000f
                    val outMs = fx.param("outTime", tNorm, 0f) * 1000f
                    if (inMs > 1f && localMs < inMs) op *= (localMs / inMs).coerceIn(0f, 1f)
                    if (outMs > 1f && spanMs - localMs < outMs) op *= ((spanMs - localMs) / outMs).coerceIn(0f, 1f)
                }
                "blink" -> {
                    val freq = fx.param("freq", tNorm, 2f).toDouble().coerceAtLeast(0.1)
                    val v = sin(elapsedSec * freq * PI * 2.0)
                    if (v < 0.0) op = 0f
                }
            }
        }

        return Placement(
            x = if (x.isFinite()) x else 0f,
            y = if (y.isFinite()) y else 0f,
            scaleX = if (sx.isFinite()) sx else 1f,
            scaleY = if (sy.isFinite()) sy else 1f,
            rotationDeg = if (rot.isFinite()) rot else 0f,
            pivotX = if (px.isFinite()) px else 0f,
            pivotY = if (py.isFinite()) py else 0f,
            opacity = if (op.isFinite()) op.coerceIn(0f, 1f) else 1f,
        )
    }
}
