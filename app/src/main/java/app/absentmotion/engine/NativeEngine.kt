package app.absentmotion.engine

import android.graphics.Bitmap
import android.graphics.Rect
import android.hardware.HardwareBuffer
import android.view.Surface
import com.amstudio.app.Easing
import org.json.JSONObject
import java.io.File

class NativeEngine(val backend: Backend) : AutoCloseable {
    enum class Backend { GRAPHITE, GANESH, GL }

    private var handle: Long = nativeCreate(backend.ordinal)
    val failed: Boolean get() = handle == 0L || nativeFailed(handle)
    val info: String get() = if (handle == 0L) "{}" else nativeInfo(handle)
    val openGl: Boolean get() = runCatching { JSONObject(info).optString("backend") == "gl" }.getOrDefault(backend == Backend.GL)
    val maxPictureSize: Int get() = if (handle == 0L) 4096 else nativeMaxPictureSize(handle)

    fun attach(surface: Surface, forEncoder: Boolean): Long {
        check(handle != 0L) { "Engine closed" }
        return nativeAttach(handle, surface, forEncoder).also { check(it != 0L) { "attach failed" } }
    }

    fun detach(target: Long) {
        if (handle != 0L && target != 0L) nativeDetach(handle, target)
    }

    fun timing(target: Long): String = if (handle == 0L || target == 0L) "" else nativeTiming(handle, target)

    fun setScene(xml: String, keepHeld: Boolean = false) {
        check(handle != 0L) { "Engine closed" }
        nativeSetScene(handle, xml.toByteArray(Charsets.UTF_8), keepHeld)?.let { throw IllegalArgumentException(it) }
    }

    fun setSceneFile(file: File, keepHeld: Boolean = false) {
        check(handle != 0L) { "Engine closed" }
        nativeSetSceneFile(handle, file.absolutePath.toByteArray(Charsets.UTF_8), keepHeld)?.let { throw IllegalArgumentException(it) }
    }

    fun loadEffect(xml: String): String {
        check(handle != 0L) { "Engine closed" }
        return nativeLoadEffect(handle, xml.toByteArray(Charsets.UTF_8))
    }

    fun forgetHeld() {
        if (handle != 0L) nativeForgetHeld(handle)
    }

    fun setPicture(uri: String, bitmap: Bitmap?, layerId: Long = 0L): Boolean {
        if (handle == 0L) return false
        return nativeSetPicture(
            handle,
            uri.toByteArray(Charsets.UTF_8),
            layerId,
            bitmap,
            null,
            bitmap?.hasAlpha() == false,
            0,
            0,
            0,
            0,
            0,
            0,
        )
    }

    fun setPicture(
        uri: String,
        buffer: HardwareBuffer,
        layerId: Long = 0L,
        opaque: Boolean = true,
        standard: Int = 0,
        range: Int = 0,
        crop: Rect? = null,
    ): Boolean {
        if (handle == 0L) return false
        return nativeSetPicture(
            handle,
            uri.toByteArray(Charsets.UTF_8),
            layerId,
            null,
            buffer,
            opaque,
            standard,
            range,
            crop?.left ?: 0,
            crop?.top ?: 0,
            crop?.right ?: 0,
            crop?.bottom ?: 0,
        )
    }

    fun renderScene(
        target: Long,
        timeMs: Double,
        scale: Float,
        dx: Float,
        dy: Float,
        background: Int,
        selectedId: Long = 0L,
        handles: Int = 0,
    ): Int {
        if (handle == 0L || target == 0L) return -1
        return nativeRenderScene(
            handle,
            target,
            timeMs,
            scale,
            dx,
            dy,
            background,
            selectedId,
            handles,
            false,
            1,
            0f,
            0,
            null,
            FloatArray(0),
            0f,
        )
    }

    fun setCameraView(on: Boolean) {
        if (handle != 0L) nativeSetCameraView(handle, on)
    }

    fun setAccurateBlur(on: Boolean) {
        if (handle != 0L) nativeSetAccurateBlur(handle, on)
    }

    fun renderFrame(target: Long, timeMs: Double, background: Int, presentTimeNs: Long): Int {
        if (handle == 0L || target == 0L) return -1
        return nativeRenderFrame(handle, target, timeMs, background, presentTimeNs)
    }

    fun renderBuffer(buffer: HardwareBuffer, timeMs: Double, background: Int): Int {
        if (handle == 0L) return -1
        return nativeRenderBuffer(handle, buffer, timeMs, background)
    }

    fun releaseBuffers() {
        if (handle != 0L) nativeReleaseBuffers(handle)
    }

    fun trim() {
        if (handle != 0L) nativeTrim(handle)
    }

    fun still(timeMs: Double, width: Int, height: Int): ByteArray? {
        if (handle == 0L) return null
        return nativeStill(handle, timeMs, width, height)
    }

    fun previewStill(timeMs: Double, width: Int, height: Int, accurateBlur: Boolean): ByteArray? {
        if (handle == 0L) return null
        return nativePreviewStill(handle, timeMs, width, height, accurateBlur)
    }

    override fun close() {
        if (handle != 0L) {
            nativeDestroy(handle)
            handle = 0L
        }
    }

    companion object {
        val isLoaded: Boolean = runCatching {
            System.loadLibrary("amengine")
            true
        }.getOrDefault(false)

        fun ease(easing: String, u: Float): Float {
            if (easing.isEmpty()) return u
            return if (isLoaded) {
                runCatching { nativeEase(easing, floatArrayOf(u))[0] }
                    .getOrElse { Easing.eval(Easing.parse(easing), u.toDouble()).toFloat() }
            } else {
                Easing.eval(Easing.parse(easing), u.toDouble()).toFloat()
            }
        }

        fun vulkanDevice(): String? = if (isLoaded) runCatching { nativeVulkanDevice() }.getOrNull() else null

        fun stopPreview() {
            if (isLoaded) runCatching { nativeStopPreview() }
        }

        fun usePipelineCache(cacheDir: File, version: Int) {
            if (!isLoaded) return
            val dir = File(cacheDir, "gpu-$version")
            cacheDir.listFiles { f -> f.isDirectory && f.name.startsWith("gpu-") && f != dir }?.forEach { it.deleteRecursively() }
            val files = dir.listFiles().orEmpty()
            files.filter { ".tmp" in it.name }.forEach { it.delete() }
            val programs = files.filter { it.name.startsWith("p") && ".tmp" !in it.name }.sortedByDescending { it.lastModified() }
            var kept = 0L
            for (file in programs) {
                kept += file.length()
                if (kept > 32L shl 20) file.delete()
            }
            if (dir.isDirectory || dir.mkdirs()) {
                nativeSetPipelineDir(dir.absolutePath)
            }
        }

        @JvmStatic private external fun nativeCreate(backend: Int): Long
        @JvmStatic private external fun nativeSetPipelineDir(dir: String)
        @JvmStatic private external fun nativeDestroy(engine: Long)
        @JvmStatic private external fun nativeInfo(engine: Long): String
        @JvmStatic private external fun nativeFailed(engine: Long): Boolean
        @JvmStatic private external fun nativeAttach(engine: Long, surface: Surface, forEncoder: Boolean): Long
        @JvmStatic private external fun nativeDetach(engine: Long, target: Long)
        @JvmStatic private external fun nativeTiming(engine: Long, target: Long): String
        @JvmStatic private external fun nativeSetScene(engine: Long, xml: ByteArray, keepHeld: Boolean): String?
        @JvmStatic private external fun nativeSetSceneFile(engine: Long, path: ByteArray, keepHeld: Boolean): String?
        @JvmStatic private external fun nativeLoadEffect(engine: Long, xml: ByteArray): String
        @JvmStatic private external fun nativeForgetHeld(engine: Long)
        @JvmStatic private external fun nativeMaxPictureSize(engine: Long): Int
        @JvmStatic private external fun nativeSetPicture(
            engine: Long,
            uri: ByteArray,
            layerId: Long,
            bitmap: Bitmap?,
            buffer: HardwareBuffer?,
            opaque: Boolean,
            standard: Int,
            range: Int,
            left: Int,
            top: Int,
            right: Int,
            bottom: Int,
        ): Boolean
        @JvmStatic private external fun nativeRenderScene(
            engine: Long,
            target: Long,
            timeMs: Double,
            scale: Float,
            dx: Float,
            dy: Float,
            background: Int,
            selectedId: Long,
            handles: Int,
            pixels: Boolean,
            pixelDivisor: Int,
            gridSpacing: Float,
            solo: Int,
            soloIds: LongArray?,
            guides: FloatArray,
            refPx: Float,
        ): Int
        @JvmStatic private external fun nativeSetCameraView(engine: Long, on: Boolean)
        @JvmStatic private external fun nativeSetAccurateBlur(engine: Long, on: Boolean)
        @JvmStatic external fun nativeStopPreview()
        @JvmStatic private external fun nativeRenderFrame(
            engine: Long,
            target: Long,
            timeMs: Double,
            background: Int,
            presentTimeNs: Long,
        ): Int
        @JvmStatic private external fun nativeRenderBuffer(engine: Long, buffer: HardwareBuffer, timeMs: Double, background: Int): Int
        @JvmStatic private external fun nativeReleaseBuffers(engine: Long)
        @JvmStatic private external fun nativeTrim(engine: Long)
        @JvmStatic private external fun nativeEase(easing: String, us: FloatArray): FloatArray
        @JvmStatic private external fun nativeVulkanDevice(): String?
        @JvmStatic private external fun nativeStill(engine: Long, timeMs: Double, width: Int, height: Int): ByteArray?
        @JvmStatic private external fun nativePreviewStill(engine: Long, timeMs: Double, width: Int, height: Int, accurateBlur: Boolean): ByteArray?
    }
}
