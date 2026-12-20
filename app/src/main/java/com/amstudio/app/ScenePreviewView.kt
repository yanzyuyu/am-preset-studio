package com.amstudio.app

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.View

class ScenePreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {
    var scene: SceneDoc? = null
        set(value) {
            field = value
            timeMs = 0L
            invalidate()
        }

    var timeMs: Long = 0L
    var playing: Boolean = true
    var onTimeTick: ((Long) -> Unit)? = null
    private var lastFrameNs: Long = 0L

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val active = scene ?: return
        val now = System.nanoTime()
        if (lastFrameNs != 0L && playing) {
            val dtMs = ((now - lastFrameNs) / 1_000_000L).coerceIn(0L, 100L)
            timeMs = (timeMs + dtMs) % active.totalTimeMs
            onTimeTick?.invoke(timeMs)
        }
        lastFrameNs = now
        SceneRenderer.render(canvas, width, height, active, timeMs)
        if (playing) {
            postInvalidateOnAnimation()
        }
    }

    fun setPlayingState(play: Boolean) {
        playing = play
        lastFrameNs = System.nanoTime()
        invalidate()
    }
}
