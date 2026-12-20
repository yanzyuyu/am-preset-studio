package com.amstudio.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

object SceneRenderer {
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val dstRect = RectF()
    private val srcRect = Rect()

    private fun resolveBitmap(scene: SceneDoc, layer: LayerItem): Bitmap? {
        layer.overrideBitmapKey?.let { key ->
            scene.bitmaps[key]?.let { return it }
        }
        val fname = layer.mediaFilename.lowercase()
        if (fname.isNotBlank()) {
            scene.bitmaps[fname]?.let { return it }
            for ((k, bmp) in scene.bitmaps) {
                if (k.contains(fname) || fname.contains(k)) return bmp
            }
        }
        return null
    }

    private fun applyColorFilter(layer: LayerItem, tNorm: Float, paint: Paint) {
        var brightness = 0f
        var contrast = 1f
        var saturation = 1f
        var hasFilter = false
        for (fx in layer.effects) {
            if (!fx.enabled) continue
            when (fx.id) {
                "exposure" -> {
                    val exp = fx.params["exposure"]?.scalar(tNorm, 0f) ?: 0f
                    val gain = 2.0.pow(exp.toDouble()).toFloat()
                    contrast *= gain
                    brightness += (fx.params["offset"]?.scalar(tNorm, 0f) ?: 0f) * 255f
                    hasFilter = true
                }
                "brightcont" -> {
                    brightness += (fx.params["brightness"]?.scalar(tNorm, 0f) ?: 0f) * 255f
                    contrast *= 1f + (fx.params["contrast"]?.scalar(tNorm, 0f) ?: 0f)
                    hasFilter = true
                }
                "satvib" -> {
                    saturation = (1f + (fx.params["saturation"]?.scalar(tNorm, 0f) ?: 0f)).coerceIn(0f, 3f)
                    hasFilter = true
                }
            }
        }
        if (!hasFilter) {
            paint.colorFilter = null
            return
        }
        val cm = ColorMatrix().apply { setSaturation(saturation) }
        val t = (1f - contrast) * 128f + brightness
        val bc = ColorMatrix(
            floatArrayOf(
                contrast, 0f, 0f, 0f, t,
                0f, contrast, 0f, 0f, t,
                0f, 0f, contrast, 0f, t,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
        cm.postConcat(bc)
        paint.colorFilter = ColorMatrixColorFilter(cm)
    }

    private fun blendMode(name: String): PorterDuff.Mode? = when (name) {
        "screen" -> PorterDuff.Mode.SCREEN
        "multiply" -> PorterDuff.Mode.MULTIPLY
        "overlay" -> PorterDuff.Mode.OVERLAY
        "darken" -> PorterDuff.Mode.DARKEN
        "lighten" -> PorterDuff.Mode.LIGHTEN
        "add", "linear-dodge" -> PorterDuff.Mode.ADD
        else -> null
    }

    fun render(canvas: Canvas, outWidth: Int, outHeight: Int, scene: SceneDoc, timeMs: Long) {
        canvas.drawColor(Color.parseColor("#FF0B0D12"))
        val scale = min(outWidth.toFloat() / scene.width, outHeight.toFloat() / scene.height)
        val ox = (outWidth - scene.width * scale) * 0.5f
        val oy = (outHeight - scene.height * scale) * 0.5f

        canvas.save()
        canvas.translate(ox, oy)
        canvas.scale(scale, scale)
        canvas.clipRect(0f, 0f, scene.width.toFloat(), scene.height.toFloat())
        canvas.drawColor(scene.bgColor)

        for (layer in scene.layers) {
            if (!layer.visible || layer.kind == "audio" || layer.kind == "null") continue
            if (timeMs < layer.startTimeMs || timeMs > layer.endTimeMs) continue
            val span = max(1L, layer.endTimeMs - layer.startTimeMs)
            val tNorm = ((timeMs - layer.startTimeMs).toFloat() / span.toFloat()).coerceIn(0f, 1f)
            drawLayer(canvas, scene, layer, timeMs, tNorm, span)
        }
        canvas.restore()
    }

    private fun drawLayer(canvas: Canvas, scene: SceneDoc, layer: LayerItem, timeMs: Long, tNorm: Float, spanMs: Long) {
        val loc = layer.location.sample(tNorm)
        val scl = layer.scale.sample(tNorm)
        var tx = loc.getOrElse(0) { scene.width * 0.5f }
        var ty = loc.getOrElse(1) { scene.height * 0.5f }
        val sx = (scl.getOrElse(0) { 1f }) * layer.userScale
        val sy = (scl.getOrElse(1) { scl.getOrElse(0) { 1f } }) * layer.userScale
        var rot = layer.rotation.scalar(tNorm, 0f) + layer.userRotation
        var op = (layer.opacity.scalar(tNorm, 1f) * layer.userOpacity).coerceIn(0f, 1f)
        val elapsedSec = (timeMs - layer.startTimeMs) / 1000.0

        for (fx in layer.effects) {
            if (!fx.enabled) continue
            when (fx.id) {
                "oscillate" -> {
                    val angle = Math.toRadians((fx.params["angle"]?.scalar(tNorm, 45f) ?: 45f).toDouble())
                    val freq = (fx.params["freq"]?.scalar(tNorm, 2f) ?: 2f).toDouble()
                    val mag = (fx.params["mag"]?.scalar(tNorm, 24f) ?: 24f).toDouble()
                    val shift = sin(elapsedSec * freq * PI * 2.0) * mag
                    tx += (cos(angle) * shift).toFloat()
                    ty += (sin(angle) * shift).toFloat()
                }
                "swing" -> {
                    val freq = (fx.params["freq"]?.scalar(tNorm, 1.5f) ?: 1.5f).toDouble()
                    val a1 = fx.params["a1"]?.scalar(tNorm, -8f) ?: -8f
                    val a2 = fx.params["a2"]?.scalar(tNorm, 8f) ?: 8f
                    val wave = (sin(elapsedSec * freq * PI * 2.0) * 0.5 + 0.5).toFloat()
                    rot += a1 + (a2 - a1) * wave
                }
                "spin" -> {
                    val rpm = fx.params["rpm"]?.scalar(tNorm, 0.5f) ?: 0.5f
                    rot += (elapsedSec * rpm * 360.0).toFloat()
                }
                "fade" -> {
                    val inMs = ((fx.params["inTime"]?.scalar(tNorm, 0.25f) ?: 0.25f) * 1000f)
                    val outMs = ((fx.params["outTime"]?.scalar(tNorm, 0.25f) ?: 0.25f) * 1000f)
                    val local = (timeMs - layer.startTimeMs).toFloat()
                    if (inMs > 0f && local < inMs) op *= (local / inMs).coerceIn(0f, 1f)
                    if (outMs > 0f && spanMs - local < outMs) op *= ((spanMs - local) / outMs).coerceIn(0f, 1f)
                }
            }
        }

        val w = max(16f, layer.width)
        val h = max(16f, layer.height)
        dstRect.set(-w * 0.5f, -h * 0.5f, w * 0.5f, h * 0.5f)

        fillPaint.reset()
        fillPaint.isAntiAlias = true
        fillPaint.isFilterBitmap = true
        fillPaint.alpha = (op * 255f).toInt().coerceIn(0, 255)
        applyColorFilter(layer, tNorm, fillPaint)
        val mode = blendMode(layer.blend)
        fillPaint.xfermode = mode?.let { PorterDuffXfermode(it) }

        canvas.save()
        canvas.translate(tx, ty)
        canvas.rotate(rot)
        canvas.scale(sx, sy)

        when (layer.kind) {
            "image", "video" -> {
                val bmp = resolveBitmap(scene, layer)
                if (bmp != null) {
                    val iw = bmp.width.toFloat()
                    val ih = bmp.height.toFloat()
                    srcRect.set(0, 0, bmp.width, bmp.height)
                    if (layer.mediaFillMode == "stretch") {
                        canvas.drawBitmap(bmp, srcRect, dstRect, fillPaint)
                    } else {
                        val s = if (layer.mediaFillMode == "fit") min(w / iw, h / ih) else max(w / iw, h / ih)
                        val dw = iw * s
                        val dh = ih * s
                        canvas.save()
                        canvas.clipRect(dstRect)
                        canvas.drawBitmap(bmp, srcRect, RectF(-dw * 0.5f, -dh * 0.5f, dw * 0.5f, dh * 0.5f), fillPaint)
                        canvas.restore()
                    }
                } else {
                    fillPaint.color = Color.parseColor("#FF1C212E")
                    fillPaint.alpha = (op * 235f).toInt().coerceIn(0, 255)
                    canvas.drawRect(dstRect, fillPaint)
                    strokePaint.color = Color.parseColor("#FF3C465C")
                    canvas.drawRect(dstRect, strokePaint)
                    textPaint.color = Color.parseColor("#FFC5CDE0")
                    textPaint.textSize = 36f
                    canvas.drawText(layer.kind.uppercase(), 0f, -14f, textPaint)
                    textPaint.textSize = 26f
                    canvas.drawText(layer.label.take(24), 0f, 28f, textPaint)
                }
            }
            "text" -> {
                textPaint.color = layer.fillColor
                textPaint.alpha = (op * 255f).toInt().coerceIn(0, 255)
                textPaint.textSize = (h * 0.44f).coerceIn(28f, 128f)
                canvas.drawText(layer.text.ifBlank { layer.label }, 0f, textPaint.textSize * 0.34f, textPaint)
            }
            "circle" -> {
                fillPaint.color = layer.fillColor
                fillPaint.alpha = (op * 255f).toInt().coerceIn(0, 255)
                canvas.drawOval(dstRect, fillPaint)
            }
            else -> {
                fillPaint.color = layer.fillColor
                fillPaint.alpha = (op * 255f).toInt().coerceIn(0, 255)
                if (layer.shape == ".roundrect") {
                    val r = min(w, h) * 0.14f
                    canvas.drawRoundRect(dstRect, r, r, fillPaint)
                } else {
                    canvas.drawRect(dstRect, fillPaint)
                }
            }
        }
        fillPaint.xfermode = null
        fillPaint.colorFilter = null
        canvas.restore()
    }
}
