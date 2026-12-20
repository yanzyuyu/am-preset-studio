package com.amstudio.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import app.absentmotion.engine.NativeEngine
import com.amstudio.app.MediaRepository
import com.amstudio.app.SceneDoc
import com.amstudio.app.XmlSceneParser
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.min

class AmEngineController(
    context: Context,
    val mediaRepo: MediaRepository,
) {
    private val appContext = context.applicationContext
    private val thread = HandlerThread("am-skia-engine").apply { start() }
    private val handler = Handler(thread.looper)

    private var engine: NativeEngine? = null
    private var brain: AmMigrationBrain? = null
    private val loadedEffects = HashSet<String>()
    private val uploadedPictures = HashMap<String, Int>()
    private var previewTarget = 0L
    private var previewSurface: Surface? = null
    private var previewWidth = 0
    private var previewHeight = 0
    private var currentScene: SceneDoc? = null
    private var lastSceneXml: String? = null
    private var allEffectsLoaded = false
    private var effectsIndex = 0
    private var pendingEffectsBatch = false

    @Volatile
    var exporting = false
        private set

    @Volatile
    var lastError: String? = null
        private set

    @Volatile
    var closed = false
        private set

    private val loadNextEffectsRunnable = object : Runnable {
        override fun run() {
            pendingEffectsBatch = false
            if (closed || exporting) return
            val activeBrain = brain ?: return
            val activeEngine = engine ?: return
            val defs = activeBrain.catalog.definitions
            var loadedInBatch = 0
            while (effectsIndex < defs.size && loadedInBatch < 8) {
                val def = defs[effectsIndex++]
                if (loadedEffects.add(def.id)) {
                    runCatching { activeEngine.loadEffect(def.runtimeXml()) }
                    loadedInBatch++
                }
            }
            if (effectsIndex < defs.size) {
                pendingEffectsBatch = true
                handler.postDelayed(this, 16L)
            } else {
                allEffectsLoaded = true
                val doc = currentScene
                if (doc != null) {
                    applySceneInternal(doc)
                    renderPreviewInternal(lastTimeMs)
                }
            }
        }
    }

    @Volatile
    private var lastTimeMs = 0L

    private fun ensureBrain(): AmMigrationBrain {
        return brain ?: AmMigrationBrain.get(appContext).also { brain = it }
    }

    private fun ensureEngine(): NativeEngine? {
        if (closed) return null
        val existing = engine
        if (existing != null && !existing.failed) return existing
        if (existing != null) {
            runCatching { existing.close() }
            engine = null
            previewTarget = 0L
            loadedEffects.clear()
            uploadedPictures.clear()
            allEffectsLoaded = false
            effectsIndex = 0
        }
        if (!NativeEngine.isLoaded) {
            lastError = "Library libamengine.so belum termuat"
            return null
        }
        runCatching { NativeEngine.usePipelineCache(appContext.cacheDir, 3) }
        val gl = runCatching { NativeEngine(NativeEngine.Backend.GL) }.getOrNull()
        val chosen = if (gl != null && !gl.failed) {
            gl
        } else {
            runCatching { gl?.close() }
            runCatching { NativeEngine(NativeEngine.Backend.GRAPHITE) }.getOrNull()
        }
        if (chosen == null || chosen.failed) {
            runCatching { chosen?.close() }
            lastError = "Engine GPU Skia tidak dapat dijalankan di perangkat ini"
            return null
        }
        lastError = null
        engine = chosen
        return chosen
    }

    private fun loadSceneEffects(activeEngine: NativeEngine, xml: String) {
        val activeBrain = ensureBrain()
        val usedIds = Regex("""id="(absent\.[a-zA-Z0-9_]+)"""").findAll(xml).map { it.groupValues[1] }.toSet()
        for (id in usedIds) {
            if (loadedEffects.contains(id)) continue
            val def = activeBrain.catalog.find(id) ?: continue
            loadedEffects.add(id)
            runCatching { activeEngine.loadEffect(def.runtimeXml()) }
        }
        if (!allEffectsLoaded && !pendingEffectsBatch) {
            pendingEffectsBatch = true
            handler.postDelayed(loadNextEffectsRunnable, 80L)
        }
    }

    private fun syncPicturesInternal(activeEngine: NativeEngine, scene: SceneDoc) {
        val slots = scene.collectMediaSlots()
        val desired = LinkedHashMap<String, Bitmap>()
        val rev = mediaRepo.revision.get()

        for ((index, slot) in slots.withIndex()) {
            val userBmp = mediaRepo.findBitmapForSlot(slot, scene)
            val bmp = userBmp ?: createPlaceholderBitmap(slot.label.ifBlank { "Foto ${index + 1}" }, index)
            val slotKey = XmlSceneParser.slotEngineUri(slot.slotKey)
            desired[slotKey] = bmp
            val sampleUri = slot.sampleUri.trim()
            if (sampleUri.isNotBlank()) {
                desired[sampleUri] = bmp
            }
        }

        for ((uri, bmp) in desired) {
            val safeBmp = if (bmp.config == Bitmap.Config.ARGB_8888) bmp else bmp.copy(Bitmap.Config.ARGB_8888, false)
            val token = rev * 31 + System.identityHashCode(bmp)
            if (uploadedPictures[uri] != token) {
                if (activeEngine.setPicture(uri, safeBmp)) {
                    uploadedPictures[uri] = token
                }
            }
            if (safeBmp !== bmp) {
                safeBmp.recycle()
            }
        }

        val stale = uploadedPictures.keys - desired.keys
        for (uri in stale) {
            activeEngine.setPicture(uri, null)
            uploadedPictures.remove(uri)
        }
    }

    private fun createPlaceholderBitmap(label: String, index: Int): Bitmap {
        val w = 720
        val h = 960
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val palette = intArrayOf(
            0xFF232A38.toInt(),
            0xFF263238.toInt(),
            0xFF2E293A.toInt(),
            0xFF2A2E35.toInt(),
        )
        canvas.drawColor(palette[index % palette.size])
        val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4f
            color = 0x33FFFFFF
        }
        canvas.drawRoundRect(RectF(40f, 40f, w - 40f, h - 40f), 28f, 28f, framePaint)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFDCE3EE.toInt()
            textSize = 52f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val shortLabel = if (label.length > 20) label.take(17) + "..." else label
        canvas.drawText(shortLabel, w * 0.5f, h * 0.5f, textPaint)
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x99DCE3EE.toInt()
            textSize = 28f
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText("Ganti di Bahan Foto", w * 0.5f, h * 0.5f + 56f, subPaint)
        return bmp
    }

    private fun applySceneInternal(scene: SceneDoc) {
        val activeEngine = ensureEngine() ?: return
        val xml = XmlSceneParser.buildEngineXml(scene, mediaRepo)
        loadSceneEffects(activeEngine, xml)
        syncPicturesInternal(activeEngine, scene)
        if (xml != lastSceneXml) {
            runCatching {
                activeEngine.setScene(xml, keepHeld = false)
                lastSceneXml = xml
            }.onFailure { err ->
                lastError = err.message ?: "Gagal memuat scene ke Skia"
            }
        }
    }

    private fun renderPreviewInternal(timeMs: Long) {
        if (closed || exporting) return
        val target = previewTarget
        val activeEngine = engine ?: return
        val scene = currentScene ?: return
        if (target == 0L || previewWidth <= 0 || previewHeight <= 0) return
        val sceneW = scene.width.toFloat().coerceAtLeast(1f)
        val sceneH = scene.height.toFloat().coerceAtLeast(1f)
        val scale = min(previewWidth.toFloat() / sceneW, previewHeight.toFloat() / sceneH)
        val dx = (previewWidth.toFloat() - sceneW * scale) * 0.5f
        val dy = (previewHeight.toFloat() - sceneH * scale) * 0.5f
        activeEngine.setCameraView(true)
        activeEngine.renderScene(target, timeMs.toDouble(), scale, dx, dy, 0xFF0B0D12.toInt(), 0L, 0)
    }

    fun attachSurface(surface: Surface, width: Int, height: Int) {
        handler.post {
            if (closed) return@post
            val activeEngine = ensureEngine() ?: return@post
            if (previewTarget != 0L && previewSurface !== surface) {
                runCatching { activeEngine.detach(previewTarget) }
                previewTarget = 0L
            }
            previewSurface = surface
            previewWidth = width
            previewHeight = height
            if (previewTarget == 0L && surface.isValid) {
                previewTarget = runCatching { activeEngine.attach(surface, false) }.getOrDefault(0L)
            }
            currentScene?.let { applySceneInternal(it) }
            renderPreviewInternal(lastTimeMs)
        }
    }

    fun updateSurfaceSize(width: Int, height: Int) {
        handler.post {
            previewWidth = width
            previewHeight = height
            renderPreviewInternal(lastTimeMs)
        }
    }

    fun detachSurface(surface: Surface) {
        val latch = CountDownLatch(1)
        handler.postAtFrontOfQueue {
            try {
                if (previewSurface === surface) {
                    val prev = previewTarget
                    previewTarget = 0L
                    previewSurface = null
                    if (prev != 0L) {
                        runCatching { engine?.detach(prev) }
                    }
                }
            } finally {
                latch.countDown()
            }
        }
        runCatching { latch.await(2, TimeUnit.SECONDS) }
    }

    fun setScene(scene: SceneDoc, timeMs: Long) {
        currentScene = scene
        lastTimeMs = timeMs
        handler.post {
            if (closed || exporting) return@post
            lastSceneXml = null
            applySceneInternal(scene)
            renderPreviewInternal(lastTimeMs)
        }
    }

    fun refreshSceneEdits(timeMs: Long) {
        lastTimeMs = timeMs
        handler.post {
            if (closed || exporting) return@post
            val doc = currentScene ?: return@post
            lastSceneXml = null
            applySceneInternal(doc)
            renderPreviewInternal(lastTimeMs)
        }
    }

    fun requestRender(timeMs: Long) {
        lastTimeMs = timeMs
        if (exporting || closed) return
        handler.removeCallbacks(renderPendingRunnable)
        handler.post(renderPendingRunnable)
    }

    private val renderPendingRunnable = Runnable {
        renderPreviewInternal(lastTimeMs)
    }

    fun renderExportSession(
        scene: SceneDoc,
        encoderSurface: Surface,
        fps: Int,
        onProgress: (Float) -> Unit,
        onAfterFrame: (Boolean) -> Unit,
    ) {
        val errorRef = AtomicReference<Throwable?>(null)
        val completed = AtomicBoolean(false)
        val latch = CountDownLatch(1)
        exporting = true

        handler.post {
            var encTarget = 0L
            try {
                val activeEngine = ensureEngine() ?: error(lastError ?: "Engine Skia tidak tersedia")
                lastSceneXml = null
                applySceneInternal(scene)
                activeEngine.setAccurateBlur(true)
                activeEngine.setCameraView(true)
                encTarget = activeEngine.attach(encoderSurface, true)

                val totalFrames = ((scene.totalTimeMs / 1000.0) * fps).toInt().coerceAtLeast(1)
                val baseNs = 1_000_000_000L

                for (frame in 0 until totalFrames) {
                    if (closed) break
                    val timeMs = (frame * 1000.0) / fps.toDouble()
                    val presentNs = baseNs + (frame * 1_000_000_000L) / fps.toLong()
                    val rc = activeEngine.renderFrame(encTarget, timeMs, 0xFF0B0D12.toInt(), presentNs)
                    if (rc != 0) {
                        error("Gagal merender frame $frame (kode $rc)")
                    }
                    onAfterFrame(false)
                    if (frame % 3 == 0 || frame == totalFrames - 1) {
                        onProgress((frame + 1).toFloat() / totalFrames.toFloat())
                    }
                }
                onAfterFrame(true)
                completed.set(true)
            } catch (t: Throwable) {
                errorRef.set(t)
            } finally {
                if (encTarget != 0L) {
                    runCatching { engine?.detach(encTarget) }
                }
                runCatching { engine?.setAccurateBlur(false) }
                exporting = false
                renderPreviewInternal(lastTimeMs)
                latch.countDown()
            }
        }

        latch.await()
        errorRef.get()?.let { throw it }
        if (!completed.get()) error("Export dibatalkan")
    }

    fun release() {
        closed = true
        handler.removeCallbacksAndMessages(null)
        val latch = CountDownLatch(1)
        handler.post {
            try {
                if (previewTarget != 0L) {
                    runCatching { engine?.detach(previewTarget) }
                    previewTarget = 0L
                }
                runCatching { engine?.trim() }
                runCatching { engine?.close() }
                engine = null
            } finally {
                latch.countDown()
            }
        }
        runCatching { latch.await(2, TimeUnit.SECONDS) }
        thread.quitSafely()
    }
}
