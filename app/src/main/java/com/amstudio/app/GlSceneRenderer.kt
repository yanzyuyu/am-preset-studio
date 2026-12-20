package com.amstudio.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.opengl.Matrix
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

class GlSceneRenderer(private val mediaRepo: MediaRepository) {
    private class Fbo(val width: Int, val height: Int) {
        val fboId: Int
        val texId: Int

        init {
            val fbos = IntArray(1)
            val texs = IntArray(1)
            GLES20.glGenFramebuffers(1, fbos, 0)
            GLES20.glGenTextures(1, texs, 0)
            fboId = fbos[0]
            texId = texs[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA,
                width, height, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null,
            )
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboId)
            GLES20.glFramebufferTexture2D(
                GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D, texId, 0,
            )
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        }

        fun release() {
            GLES20.glDeleteTextures(1, intArrayOf(texId), 0)
            GLES20.glDeleteFramebuffers(1, intArrayOf(fboId), 0)
        }
    }

    private data class CachedTex(val texId: Int, val width: Int, val height: Int, val signature: String)

    private val quadPosBuf: FloatBuffer = makeFloatBuf(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
    private val quadUvBuf: FloatBuffer = makeFloatBuf(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f))
    private val flipUvBuf: FloatBuffer = makeFloatBuf(floatArrayOf(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f))

    private var progTex = 0
    private var progScreenTex = 0
    private var progShape = 0
    private var progTiles = 0
    private var progWave = 0
    private var progRipple = 0
    private var progSwirl = 0
    private var progMirror = 0
    private var progColor = 0
    private var progBlur = 0
    private var progZoomBlur = 0
    private var progSharpen = 0
    private var progVignette = 0
    private var progRgbSep = 0
    private var progLumaKey = 0

    private var sceneFbo: Fbo? = null
    private var passFboA: Fbo? = null
    private var passFboB: Fbo? = null
    private var groupFbo: Fbo? = null

    private var lastMediaRev = -1
    private var lastDocId = -1L
    private val bitmapTexCache = mutableMapOf<Bitmap, Int>()
    private val textTexCache = mutableMapOf<String, CachedTex>()
    private val placeholderTexCache = mutableMapOf<String, CachedTex>()

    private val projMatrix = FloatArray(16)
    private val modelMatrix = FloatArray(16)
    private val mvpMatrix = FloatArray(16)

    private var initialized = false

    private fun makeFloatBuf(values: FloatArray): FloatBuffer {
        return ByteBuffer.allocateDirect(values.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(values)
                position(0)
            }
    }

    fun init() {
        if (initialized) return
        progTex = GlShaders.compileProgram(GlShaders.TRANSFORM_VERT, GlShaders.TEXTURE_FRAG)
        progScreenTex = GlShaders.compileProgram(GlShaders.QUAD_VERT, GlShaders.TEXTURE_FRAG)
        progShape = GlShaders.compileProgram(GlShaders.TRANSFORM_VERT, GlShaders.SHAPE_FRAG)
        progTiles = GlShaders.compileProgram(GlShaders.QUAD_VERT, GlShaders.TILES_FRAG)
        progWave = GlShaders.compileProgram(GlShaders.QUAD_VERT, GlShaders.WAVE_FRAG)
        progRipple = GlShaders.compileProgram(GlShaders.QUAD_VERT, GlShaders.RIPPLE_FRAG)
        progSwirl = GlShaders.compileProgram(GlShaders.QUAD_VERT, GlShaders.SWIRL_FRAG)
        progMirror = GlShaders.compileProgram(GlShaders.QUAD_VERT, GlShaders.MIRROR_FRAG)
        progColor = GlShaders.compileProgram(GlShaders.QUAD_VERT, GlShaders.COLOR_GRADE_FRAG)
        progBlur = GlShaders.compileProgram(GlShaders.QUAD_VERT, GlShaders.BLUR_FRAG)
        progZoomBlur = GlShaders.compileProgram(GlShaders.QUAD_VERT, GlShaders.ZOOM_BLUR_FRAG)
        progSharpen = GlShaders.compileProgram(GlShaders.QUAD_VERT, GlShaders.SHARPEN_FRAG)
        progVignette = GlShaders.compileProgram(GlShaders.QUAD_VERT, GlShaders.VIGNETTE_FRAG)
        progRgbSep = GlShaders.compileProgram(GlShaders.QUAD_VERT, GlShaders.RGB_SEP_FRAG)
        progLumaKey = GlShaders.compileProgram(GlShaders.QUAD_VERT, GlShaders.LUMA_KEY_FRAG)
        initialized = true
    }

    private fun ensureFbos(w: Int, h: Int) {
        val safeW = max(64, w)
        val safeH = max(64, h)
        if (sceneFbo?.width != safeW || sceneFbo?.height != safeH) {
            sceneFbo?.release()
            passFboA?.release()
            passFboB?.release()
            groupFbo?.release()
            sceneFbo = Fbo(safeW, safeH)
            passFboA = Fbo(safeW, safeH)
            passFboB = Fbo(safeW, safeH)
            groupFbo = Fbo(safeW, safeH)
        }
    }

    private fun syncCaches(doc: SceneDoc) {
        val rev = mediaRepo.revision.get()
        if (rev != lastMediaRev) {
            lastMediaRev = rev
            for (tex in bitmapTexCache.values) {
                GLES20.glDeleteTextures(1, intArrayOf(tex), 0)
            }
            bitmapTexCache.clear()
        }
        if (doc.docId != lastDocId) {
            lastDocId = doc.docId
            for (entry in textTexCache.values) {
                GLES20.glDeleteTextures(1, intArrayOf(entry.texId), 0)
            }
            textTexCache.clear()
            for (entry in placeholderTexCache.values) {
                GLES20.glDeleteTextures(1, intArrayOf(entry.texId), 0)
            }
            placeholderTexCache.clear()
        }
    }

    fun render(scene: SceneDoc, timeMs: Long, viewWidth: Int, viewHeight: Int) {
        if (!initialized) init()
        if (viewWidth <= 0 || viewHeight <= 0) return
        syncCaches(scene)

        val renderW = min(viewWidth, 1080)
        val renderH = max(64, ((renderW.toFloat() * scene.height.toFloat()) / scene.width.toFloat()).toInt().coerceAtMost(1920))
        ensureFbos(renderW, renderH)
        val target = sceneFbo ?: return

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, target.fboId)
        GLES20.glViewport(0, 0, target.width, target.height)
        clearColor(scene.bgColor)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)

        Matrix.orthoM(projMatrix, 0, 0f, scene.width.toFloat(), scene.height.toFloat(), 0f, -10f, 10f)
        drawLayerList(scene, scene.layers, timeMs, target)

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, viewWidth, viewHeight)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glClearColor(0.066f, 0.075f, 0.094f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        val fitScale = min(viewWidth.toFloat() / scene.width, viewHeight.toFloat() / scene.height)
        val dw = scene.width * fitScale
        val dh = scene.height * fitScale
        val dx = ((viewWidth - dw) * 0.5f).toInt()
        val dy = ((viewHeight - dh) * 0.5f).toInt()
        GLES20.glViewport(dx, dy, max(1, dw.toInt()), max(1, dh.toInt()))
        drawFullscreenTex(progScreenTex, target.texId, 1f, false)
    }

    private fun drawLayerList(scene: SceneDoc, layers: List<LayerItem>, timeMs: Long, targetFbo: Fbo) {
        for (layer in layers) {
            if (!layer.visible || layer.kind == "audio" || layer.kind == "null") continue
            if (timeMs < layer.startTimeMs || timeMs > layer.endTimeMs) continue
            drawSingleLayer(scene, layers, layer, timeMs, targetFbo)
        }
    }

    private fun drawSingleLayer(
        scene: SceneDoc,
        siblings: List<LayerItem>,
        layer: LayerItem,
        timeMs: Long,
        targetFbo: Fbo,
    ) {
        val placement = scene.resolveWorldPlacement(siblings, layer, timeMs)
        if (placement.opacity <= 0.002f) return
        val tNorm = layer.localTimeNorm(timeMs)
        val sz = layer.sizeAnim.sample(tNorm)
        val halfW = max(2f, abs(sz.getOrElse(0) { 100f }))
        val halfH = max(2f, abs(sz.getOrElse(1) { 100f }))
        val fullW = halfW * 2f
        val fullH = halfH * 2f

        val isLift = layer.hasLiftEffect()
        val activeFx = layer.effects.filter { it.enabled && it.id != "lift" && isShaderEffect(it.id) }

        if (isLift) {
            val fboA = passFboA ?: return
            val fboB = passFboB ?: return
            var currentTex = copyFbo(targetFbo, fboA)
            var currentFbo = fboA
            var nextFbo = fboB
            for (fx in activeFx) {
                runShaderPass(fx, layer, tNorm, currentTex, nextFbo)
                currentTex = nextFbo.texId
                val tmp = currentFbo
                currentFbo = nextFbo
                nextFbo = tmp
            }
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, targetFbo.fboId)
            GLES20.glViewport(0, 0, targetFbo.width, targetFbo.height)
            applyBlendMode(layer.blend)
            drawFullscreenTex(progScreenTex, currentTex, placement.opacity, true)
            resetBlendMode()
            return
        }

        if (layer.kind == "group" && layer.groupChildren.isNotEmpty()) {
            val gFbo = groupFbo ?: return
            val innerTime = layer.groupInTimeMs + ((timeMs - layer.startTimeMs) * layer.groupSpeed).toLong()
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, gFbo.fboId)
            GLES20.glViewport(0, 0, gFbo.width, gFbo.height)
            GLES20.glClearColor(0f, 0f, 0f, 0f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            val savedProj = projMatrix.copyOf()
            Matrix.orthoM(projMatrix, 0, 0f, layer.groupWidth.toFloat(), layer.groupHeight.toFloat(), 0f, -10f, 10f)
            applyBlendMode("normal")
            drawLayerList(scene, layer.groupChildren, innerTime, gFbo)
            System.arraycopy(savedProj, 0, projMatrix, 0, 16)

            var outTex = gFbo.texId
            if (activeFx.isNotEmpty()) {
                val fboA = passFboA ?: return
                val fboB = passFboB ?: return
                var curr = fboA
                var next = fboB
                outTex = runEffectChain(activeFx, layer, tNorm, outTex, curr, next)
            }
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, targetFbo.fboId)
            GLES20.glViewport(0, 0, targetFbo.width, targetFbo.height)
            applyBlendMode(layer.blend)
            drawTransformedTex(outTex, placement, layer.groupWidth.toFloat(), layer.groupHeight.toFloat(), placement.opacity, true)
            resetBlendMode()
            return
        }

        val texAndSize: Pair<Int, Pair<Float, Float>>? = when (layer.kind) {
            "image", "video" -> {
                val bmp = mediaRepo.findBitmap(layer)
                if (bmp != null && !bmp.isRecycled) {
                    uploadBitmap(bmp) to (fullW to fullH)
                } else if (layer.isOverlayBlend()) {
                    null
                } else {
                    val ph = getPlaceholderTexture(layer)
                    ph.texId to (fullW to fullH)
                }
            }
            "text" -> {
                val txt = getTextTexture(layer)
                txt.texId to (txt.width.toFloat() to txt.height.toFloat())
            }
            else -> null
        }

        if (texAndSize == null && (layer.kind == "image" || layer.kind == "video" || layer.kind == "text")) {
            return
        }

        if (activeFx.isNotEmpty()) {
            val fboA = passFboA ?: return
            val fboB = passFboB ?: return
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboA.fboId)
            GLES20.glViewport(0, 0, fboA.width, fboA.height)
            GLES20.glClearColor(0f, 0f, 0f, 0f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            applyBlendMode("normal")
            if (texAndSize != null) {
                drawTransformedTex(texAndSize.first, placement, texAndSize.second.first, texAndSize.second.second, 1f, false)
            } else {
                drawTransformedShape(layer, placement, fullW, fullH, tNorm, 1f)
            }
            val resultTex = runEffectChain(activeFx, layer, tNorm, fboA.texId, fboA, fboB)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, targetFbo.fboId)
            GLES20.glViewport(0, 0, targetFbo.width, targetFbo.height)
            applyBlendMode(layer.blend)
            drawFullscreenTex(progScreenTex, resultTex, placement.opacity, true)
            resetBlendMode()
            return
        }

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, targetFbo.fboId)
        GLES20.glViewport(0, 0, targetFbo.width, targetFbo.height)
        applyBlendMode(layer.blend)
        if (texAndSize != null) {
            drawTransformedTex(texAndSize.first, placement, texAndSize.second.first, texAndSize.second.second, placement.opacity, false)
        } else {
            drawTransformedShape(layer, placement, fullW, fullH, tNorm, placement.opacity)
        }
        resetBlendMode()
    }

    private fun runEffectChain(
        effects: List<EffectItem>,
        layer: LayerItem,
        tNorm: Float,
        inputTex: Int,
        firstFbo: Fbo,
        secondFbo: Fbo,
    ): Int {
        var currentTex = inputTex
        var dest = secondFbo
        var other = firstFbo
        for (fx in effects) {
            runShaderPass(fx, layer, tNorm, currentTex, dest)
            currentTex = dest.texId
            val tmp = dest
            dest = other
            other = tmp
        }
        return currentTex
    }

    private fun copyFbo(src: Fbo, dst: Fbo): Int {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, dst.fboId)
        GLES20.glViewport(0, 0, dst.width, dst.height)
        GLES20.glDisable(GLES20.GL_BLEND)
        drawFullscreenTex(progScreenTex, src.texId, 1f, false)
        GLES20.glEnable(GLES20.GL_BLEND)
        return dst.texId
    }

    private fun isShaderEffect(id: String): Boolean {
        return id in setOf(
            "tiles", "wavewarp", "circularripple", "swirl", "mirror",
            "exposure", "brightcont", "satvib", "hueshift", "colorhot",
            "blur", "boxblur", "motionblur", "zoomblur", "sharpen",
            "vignette", "rgbsep", "lumakey",
        )
    }

    private fun runShaderPass(fx: EffectItem, layer: LayerItem, tNorm: Float, inTex: Int, outFbo: Fbo) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, outFbo.fboId)
        GLES20.glViewport(0, 0, outFbo.width, outFbo.height)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glClearColor(0f, 0f, 0f, 0f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        val w = outFbo.width.toFloat()
        val h = outFbo.height.toFloat()

        when (fx.id) {
            "tiles" -> {
                useQuadProgram(progTiles, inTex, false)
                GLES20.glUniform1f(GLES20.glGetUniformLocation(progTiles, "uScale"), fx.param("scale", tNorm, 1f).coerceIn(0.15f, 4f))
                val mirror = if (fx.param("mirror", tNorm, 1f) > 0.5f) 1f else 0f
                GLES20.glUniform1f(GLES20.glGetUniformLocation(progTiles, "uMirror"), mirror)
                val off = fx.params["offset"]?.sample(tNorm) ?: floatArrayOf(0f, 0f)
                GLES20.glUniform2f(GLES20.glGetUniformLocation(progTiles, "uOffset"), off.getOrElse(0) { 0f }, off.getOrElse(1) { 0f })
            }
            "wavewarp" -> {
                useQuadProgram(progWave, inTex, false)
                GLES20.glUniform1f(GLES20.glGetUniformLocation(progWave, "uPhase"), fx.param("phase", tNorm, 0f))
                GLES20.glUniform1f(GLES20.glGetUniformLocation(progWave, "uSpacing"), fx.param("spacing", tNorm, 12f).coerceIn(1f, 80f))
                val mag = (fx.param("magnitude", tNorm, 4f) / 400f).coerceIn(-0.25f, 0.25f)
                GLES20.glUniform1f(GLES20.glGetUniformLocation(progWave, "uMagnitude"), mag)
                val ang = fx.param("direction", tNorm, 0f) * (PI / 180.0).toFloat()
                GLES20.glUniform1f(GLES20.glGetUniformLocation(progWave, "uAngle"), ang)
            }
            "circularripple" -> {
                useQuadProgram(progRipple, inTex, false)
                GLES20.glUniform1f(GLES20.glGetUniformLocation(progRipple, "uFreq"), fx.param("frequency", tNorm, 18f))
                GLES20.glUniform1f(GLES20.glGetUniformLocation(progRipple, "uStrength"), fx.param("strength", tNorm, 0.02f).coerceIn(-0.2f, 0.2f))
                GLES20.glUniform1f(GLES20.glGetUniformLocation(progRipple, "uPhase"), fx.param("phase", tNorm, 0f))
                GLES20.glUniform1f(GLES20.glGetUniformLocation(progRipple, "uRadius"), fx.param("radius", tNorm, 0.6f))
            }
            "swirl" -> {
                useQuadProgram(progSwirl, inTex, false)
                GLES20.glUniform1f(GLES20.glGetUniformLocation(progSwirl, "uStrength"), fx.param("strength", tNorm, 0.1f))
                GLES20.glUniform1f(GLES20.glGetUniformLocation(progSwirl, "uRadius"), fx.param("radius", tNorm, 0.5f))
            }
            "mirror" -> {
                useQuadProgram(progMirror, inTex, false)
            }
            "exposure", "brightcont", "satvib", "hueshift", "colorhot" -> {
                useQuadProgram(progColor, inTex, false)
                GLES20.glUniform1f(GLES20.glGetUniformLocation(progColor, "uExposure"), if (fx.id == "exposure") fx.param("exposure", tNorm, 0f) else 0f)
                GLES20.glUniform1f(GLES20.glGetUniformLocation(progColor, "uGamma"), if (fx.id == "exposure") fx.param("gamma", tNorm, 1f) else 1f)
                GLES20.glUniform1f(GLES20.glGetUniformLocation(progColor, "uOffset"), if (fx.id == "exposure") fx.param("offset", tNorm, 0f) else 0f)
                GLES20.glUniform1f(GLES20.glGetUniformLocation(progColor, "uBrightness"), if (fx.id == "brightcont") fx.param("brightness", tNorm, 0f) else 0f)
                GLES20.glUniform1f(GLES20.glGetUniformLocation(progColor, "uContrast"), if (fx.id == "brightcont") fx.param("contrast", tNorm, 0f) else 0f)
                GLES20.glUniform1f(GLES20.glGetUniformLocation(progColor, "uSaturation"), if (fx.id == "satvib") fx.param("saturation", tNorm, 0f) else 0f)
                val hueRaw = if (fx.id == "hueshift") fx.param("shift", tNorm, fx.param("hue", tNorm, 0f)) else 0f
                val hueNorm = if (abs(hueRaw) > 1f) hueRaw / 360f else hueRaw
                GLES20.glUniform1f(GLES20.glGetUniformLocation(progColor, "uHueShift"), hueNorm)
                GLES20.glUniform1f(GLES20.glGetUniformLocation(progColor, "uHot"), if (fx.id == "colorhot") fx.param("amount", tNorm, 0.5f) else 0f)
            }
            "blur", "boxblur", "motionblur" -> {
                useQuadProgram(progBlur, inTex, false)
                val s = (fx.param("strength", tNorm, 0.15f) / 100f).coerceIn(0f, 0.02f)
                GLES20.glUniform2f(GLES20.glGetUniformLocation(progBlur, "uDir"), 1f, 0f)
                GLES20.glUniform1f(GLES20.glGetUniformLocation(progBlur, "uStrength"), if (s > 0.0001f) s else 0.003f)
            }
            "zoomblur" -> {
                useQuadProgram(progZoomBlur, inTex, false)
                GLES20.glUniform1f(GLES20.glGetUniformLocation(progZoomBlur, "uStrength"), fx.param("strength", tNorm, 0.12f).coerceIn(0f, 0.5f))
            }
            "sharpen" -> {
                useQuadProgram(progSharpen, inTex, false)
                GLES20.glUniform2f(GLES20.glGetUniformLocation(progSharpen, "uTexel"), 1f / max(1f, w), 1f / max(1f, h))
                GLES20.glUniform1f(GLES20.glGetUniformLocation(progSharpen, "uStrength"), fx.param("strength", tNorm, 0.4f))
            }
            "vignette" -> {
                useQuadProgram(progVignette, inTex, false)
                GLES20.glUniform1f(GLES20.glGetUniformLocation(progVignette, "uSize"), fx.param("size", tNorm, 0.9f))
                GLES20.glUniform1f(GLES20.glGetUniformLocation(progVignette, "uFeather"), fx.param("feather", tNorm, 0.65f))
                GLES20.glUniform1f(GLES20.glGetUniformLocation(progVignette, "uStrength"), fx.param("strength", tNorm, 0.5f))
            }
            "rgbsep" -> {
                useQuadProgram(progRgbSep, inTex, false)
                GLES20.glUniform1f(GLES20.glGetUniformLocation(progRgbSep, "uAmount"), (fx.param("strength", tNorm, 0.04f) * 0.15f).coerceIn(0f, 0.05f))
            }
            "lumakey" -> {
                useQuadProgram(progLumaKey, inTex, false)
                GLES20.glUniform1f(GLES20.glGetUniformLocation(progLumaKey, "uLow"), fx.param("low", tNorm, 0.05f))
                GLES20.glUniform1f(GLES20.glGetUniformLocation(progLumaKey, "uHigh"), fx.param("high", tNorm, 0.35f))
            }
            else -> {
                useQuadProgram(progScreenTex, inTex, false)
                GLES20.glUniform1f(GLES20.glGetUniformLocation(progScreenTex, "uOpacity"), 1f)
            }
        }
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glEnable(GLES20.GL_BLEND)
    }

    private fun useQuadProgram(prog: Int, texId: Int, flipY: Boolean) {
        GLES20.glUseProgram(prog)
        val posLoc = GLES20.glGetAttribLocation(prog, "aPos")
        val uvLoc = GLES20.glGetAttribLocation(prog, "aUv")
        quadPosBuf.position(0)
        GLES20.glEnableVertexAttribArray(posLoc)
        GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 0, quadPosBuf)
        val uv = if (flipY) flipUvBuf else quadUvBuf
        uv.position(0)
        GLES20.glEnableVertexAttribArray(uvLoc)
        GLES20.glVertexAttribPointer(uvLoc, 2, GLES20.GL_FLOAT, false, 0, uv)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "uTex"), 0)
    }

    private fun drawFullscreenTex(prog: Int, texId: Int, opacity: Float, flipY: Boolean) {
        useQuadProgram(prog, texId, flipY)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uOpacity"), opacity)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun buildMvp(p: Placement, width: Float, height: Float): FloatArray {
        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.translateM(modelMatrix, 0, p.x, p.y, 0f)
        Matrix.rotateM(modelMatrix, 0, p.rotationDeg, 0f, 0f, 1f)
        Matrix.scaleM(modelMatrix, 0, p.scaleX, p.scaleY, 1f)
        Matrix.translateM(modelMatrix, 0, -p.pivotX, -p.pivotY, 0f)
        Matrix.scaleM(modelMatrix, 0, width * 0.5f, height * 0.5f, 1f)
        Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, modelMatrix, 0)
        return mvpMatrix
    }

    private fun drawTransformedTex(texId: Int, p: Placement, w: Float, h: Float, opacity: Float, flipY: Boolean) {
        GLES20.glUseProgram(progTex)
        val posLoc = GLES20.glGetAttribLocation(progTex, "aPos")
        val uvLoc = GLES20.glGetAttribLocation(progTex, "aUv")
        quadPosBuf.position(0)
        GLES20.glEnableVertexAttribArray(posLoc)
        GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 0, quadPosBuf)
        val uv = if (flipY) flipUvBuf else quadUvBuf
        uv.position(0)
        GLES20.glEnableVertexAttribArray(uvLoc)
        GLES20.glVertexAttribPointer(uvLoc, 2, GLES20.GL_FLOAT, false, 0, uv)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(progTex, "uMvp"), 1, false, buildMvp(p, w, h), 0)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(progTex, "uOpacity"), opacity)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(progTex, "uTex"), 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun drawTransformedShape(layer: LayerItem, p: Placement, w: Float, h: Float, tNorm: Float, opacity: Float) {
        val rgba = layer.fillColorAnim.sample(tNorm)
        val r = rgba.getOrElse(0) { 0.3f }
        val g = rgba.getOrElse(1) { 0.49f }
        val b = rgba.getOrElse(2) { 0.95f }
        val a = rgba.getOrElse(3) { 1f } * opacity

        GLES20.glUseProgram(progShape)
        val posLoc = GLES20.glGetAttribLocation(progShape, "aPos")
        val uvLoc = GLES20.glGetAttribLocation(progShape, "aUv")
        quadPosBuf.position(0)
        GLES20.glEnableVertexAttribArray(posLoc)
        GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 0, quadPosBuf)
        quadUvBuf.position(0)
        GLES20.glEnableVertexAttribArray(uvLoc)
        GLES20.glVertexAttribPointer(uvLoc, 2, GLES20.GL_FLOAT, false, 0, uvLoc.let { quadUvBuf })
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(progShape, "uMvp"), 1, false, buildMvp(p, w, h), 0)
        GLES20.glUniform4f(GLES20.glGetUniformLocation(progShape, "uColor"), r, g, b, a)
        val shapeType = when {
            layer.kind == "circle" -> 1
            layer.shape == ".roundrect" -> 2
            else -> 0
        }
        GLES20.glUniform1i(GLES20.glGetUniformLocation(progShape, "uShape"), shapeType)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(progShape, "uCorner"), layer.cornerRadiusAnim.scalar(tNorm, 25f))
        GLES20.glUniform2f(GLES20.glGetUniformLocation(progShape, "uSize"), w, h)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun applyBlendMode(blend: String) {
        GLES20.glEnable(GLES20.GL_BLEND)
        when (blend) {
            "screen" -> GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_COLOR)
            "add", "linear-dodge", "lighten" -> GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE)
            "multiply" -> GLES20.glBlendFunc(GLES20.GL_DST_COLOR, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            else -> GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        }
    }

    private fun resetBlendMode() {
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
    }

    private fun clearColor(argb: Int) {
        val a = ((argb ushr 24) and 0xFF) / 255f
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        GLES20.glClearColor(r, g, b, a)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
    }

    private fun uploadBitmap(bmp: Bitmap): Int {
        bitmapTexCache[bmp]?.let { return it }
        val tex = IntArray(1)
        GLES20.glGenTextures(1, tex, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
        bitmapTexCache[bmp] = tex[0]
        return tex[0]
    }

    private fun getTextTexture(layer: LayerItem): CachedTex {
        val content = layer.text.ifBlank { layer.label }
        val sig = "$content|${layer.fillColorInt}|${layer.textSizePx}|${layer.textAlign}"
        textTexCache[layer.id]?.takeIf { it.signature == sig }?.let { return it }
        textTexCache[layer.id]?.let { GLES20.glDeleteTextures(1, intArrayOf(it.texId), 0) }

        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = layer.fillColorInt
            textSize = layer.textSizePx
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val wrapW = layer.textWrapWidth.toInt().coerceIn(120, 1280)
        val align = when (layer.textAlign) {
            "left" -> Layout.Alignment.ALIGN_NORMAL
            "right" -> Layout.Alignment.ALIGN_OPPOSITE
            else -> Layout.Alignment.ALIGN_CENTER
        }
        val layout = StaticLayout.Builder.obtain(content, 0, content.length, paint, wrapW)
            .setAlignment(align)
            .setIncludePad(true)
            .build()
        val bw = max(16, layout.width + 24)
        val bh = max(16, layout.height + 24)
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.translate(12f, 12f)
        layout.draw(canvas)
        val texId = uploadBitmapOnce(bmp)
        bmp.recycle()
        val cached = CachedTex(texId, bw, bh, sig)
        textTexCache[layer.id] = cached
        return cached
    }

    private fun getPlaceholderTexture(layer: LayerItem): CachedTex {
        val key = layer.slotKey().ifBlank { layer.id }
        placeholderTexCache[key]?.let { return it }

        val w = 360
        val h = 640
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FF191D26") }
        canvas.drawRoundRect(RectF(6f, 6f, w - 6f, h - 6f), 16f, 16f, bg)
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = Color.parseColor("#FF343C50")
        }
        canvas.drawRoundRect(RectF(6f, 6f, w - 6f, h - 6f), 16f, 16f, stroke)
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FFB9C2D4")
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = 26f
        }
        canvas.drawText(layer.kind.uppercase(), w * 0.5f, h * 0.5f - 14f, tp)
        tp.textSize = 18f
        tp.typeface = Typeface.DEFAULT
        tp.color = Color.parseColor("#FF7E889E")
        canvas.drawText(layer.label.take(22), w * 0.5f, h * 0.5f + 22f, tp)

        val texId = uploadBitmapOnce(bmp)
        bmp.recycle()
        val cached = CachedTex(texId, w, h, key)
        placeholderTexCache[key] = cached
        return cached
    }

    private fun uploadBitmapOnce(bmp: Bitmap): Int {
        val tex = IntArray(1)
        GLES20.glGenTextures(1, tex, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
        return tex[0]
    }

    fun release() {
        sceneFbo?.release()
        passFboA?.release()
        passFboB?.release()
        groupFbo?.release()
        sceneFbo = null
        passFboA = null
        passFboB = null
        groupFbo = null
        for (tex in bitmapTexCache.values) GLES20.glDeleteTextures(1, intArrayOf(tex), 0)
        bitmapTexCache.clear()
        for (entry in textTexCache.values) GLES20.glDeleteTextures(1, intArrayOf(entry.texId), 0)
        textTexCache.clear()
        for (entry in placeholderTexCache.values) GLES20.glDeleteTextures(1, intArrayOf(entry.texId), 0)
        placeholderTexCache.clear()
        intArrayOf(
            progTex, progScreenTex, progShape, progTiles, progWave, progRipple,
            progSwirl, progMirror, progColor, progBlur, progZoomBlur, progSharpen,
            progVignette, progRgbSep, progLumaKey,
        ).forEach { if (it != 0) GLES20.glDeleteProgram(it) }
        initialized = false
    }
}
