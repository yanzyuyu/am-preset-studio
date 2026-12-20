package com.amstudio.app

import android.content.Context
import android.opengl.GLSurfaceView
import android.util.AttributeSet
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

class GlPreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : GLSurfaceView(context, attrs) {
    val mediaRepo = MediaRepository()
    private val glRenderer = GlSceneRenderer(mediaRepo)

    @Volatile
    var scene: SceneDoc? = null
        set(value) {
            field = value
            timeMs = 0L
            lastFrameNs = System.nanoTime()
            requestRender()
        }

    @Volatile
    var timeMs: Long = 0L

    @Volatile
    var playing: Boolean = true

    var onTimeTick: ((Long) -> Unit)? = null
    private var viewW = 1
    private var viewH = 1
    private var lastFrameNs = 0L
    private var lastUiPostMs = 0L

    private val tickRunnable = Runnable {
        onTimeTick?.invoke(timeMs)
    }

    init {
        setEGLContextClientVersion(2)
        preserveEGLContextOnPause = true
        setRenderer(object : Renderer {
            override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
                runCatching { glRenderer.init() }
                lastFrameNs = System.nanoTime()
            }

            override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
                viewW = width.coerceAtLeast(1)
                viewH = height.coerceAtLeast(1)
            }

            override fun onDrawFrame(gl: GL10?) {
                val active = scene ?: return
                val nowNs = System.nanoTime()
                if (playing && lastFrameNs != 0L) {
                    val dt = ((nowNs - lastFrameNs) / 1_000_000L).coerceIn(0L, 100L)
                    timeMs = (timeMs + dt) % active.totalTimeMs
                }
                lastFrameNs = nowNs
                runCatching { glRenderer.render(active, timeMs, viewW, viewH) }
                val nowMs = nowNs / 1_000_000L
                if (playing && nowMs - lastUiPostMs >= 33L) {
                    lastUiPostMs = nowMs
                    post(tickRunnable)
                }
            }
        })
        renderMode = RENDERMODE_CONTINUOUSLY
    }

    fun setPlayingState(play: Boolean) {
        playing = play
        lastFrameNs = System.nanoTime()
        renderMode = if (play) RENDERMODE_CONTINUOUSLY else RENDERMODE_WHEN_DIRTY
        requestRender()
    }

    fun seekToMs(ms: Long) {
        val active = scene ?: return
        timeMs = ms.coerceIn(0L, active.totalTimeMs)
        lastFrameNs = System.nanoTime()
        requestRender()
    }

    fun refreshFrame() {
        requestRender()
    }

    override fun onDetachedFromWindow() {
        queueEvent { runCatching { glRenderer.release() } }
        super.onDetachedFromWindow()
    }
}
