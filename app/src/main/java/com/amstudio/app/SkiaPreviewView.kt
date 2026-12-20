package com.amstudio.app

import android.content.Context
import android.util.AttributeSet
import android.view.Choreographer
import android.view.SurfaceHolder
import android.view.SurfaceView
import com.amstudio.engine.AmEngineController

class SkiaPreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : SurfaceView(context, attrs), SurfaceHolder.Callback, Choreographer.FrameCallback {

    val mediaRepo = MediaRepository()
    val engineController = AmEngineController(context.applicationContext, mediaRepo)

    @Volatile
    var currentScene: SceneDoc? = null
        private set

    @Volatile
    var playing: Boolean = true
        private set

    var onTimeTick: ((Long) -> Unit)? = null

    private var playheadMs = 0L
    private var lastFrameNs = 0L
    private var lastUiTickMs = -100L
    private var surfaceReady = false
    private val choreographer = Choreographer.getInstance()

    init {
        holder.addCallback(this)
    }

    fun setScene(scene: SceneDoc) {
        currentScene = scene
        playheadMs = 0L
        lastFrameNs = 0L
        engineController.setScene(scene, 0L)
        onTimeTick?.invoke(0L)
    }

    fun refreshSceneEdits() {
        engineController.refreshSceneEdits(playheadMs)
    }

    fun refreshFrame() {
        engineController.requestRender(playheadMs)
    }

    fun setPlayingState(play: Boolean) {
        playing = play
        lastFrameNs = 0L
        if (play && surfaceReady) {
            choreographer.removeFrameCallback(this)
            choreographer.postFrameCallback(this)
        } else {
            choreographer.removeFrameCallback(this)
            refreshFrame()
        }
    }

    fun seekToMs(ms: Long) {
        val total = currentScene?.totalTimeMs ?: 4000L
        playheadMs = ms.coerceIn(0L, total)
        lastFrameNs = 0L
        refreshFrame()
    }

    fun release() {
        choreographer.removeFrameCallback(this)
        engineController.release()
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceReady = true
        val frame = holder.surfaceFrame
        engineController.attachSurface(holder.surface, frame.width(), frame.height())
        if (playing) {
            lastFrameNs = 0L
            choreographer.removeFrameCallback(this)
            choreographer.postFrameCallback(this)
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        engineController.updateSurfaceSize(width, height)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
        choreographer.removeFrameCallback(this)
        engineController.detachSurface(holder.surface)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!surfaceReady || !playing) return
        val scene = currentScene
        if (scene != null && !engineController.exporting) {
            if (lastFrameNs == 0L) {
                lastFrameNs = frameTimeNanos
            } else {
                val deltaMs = ((frameTimeNanos - lastFrameNs) / 1_000_000L).coerceIn(0L, 120L)
                lastFrameNs = frameTimeNanos
                val total = scene.totalTimeMs.coerceAtLeast(500L)
                playheadMs = (playheadMs + deltaMs) % total
            }
            engineController.requestRender(playheadMs)
            if (kotlin.math.abs(playheadMs - lastUiTickMs) >= 66L || playheadMs < lastUiTickMs) {
                lastUiTickMs = playheadMs
                onTimeTick?.invoke(playheadMs)
            }
        }
        if (surfaceReady && playing) {
            choreographer.postFrameCallback(this)
        }
    }
}
