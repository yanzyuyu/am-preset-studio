package com.amstudio.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.amstudio.engine.AmMigrationBrain
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.util.zip.ZipInputStream

object PresetImporter {
    private const val STORAGE_HOST = "firebasestorage.googleapis.com"
    private const val STORAGE_ROOT = "/v0/b/alight-creative.appspot.com/o/"
    private const val MAX_BYTES = 128L * 1024L * 1024L
    private const val MAX_REDIRECT_HOPS = 8
    private const val MAX_HTML_BYTES = 131_072
    private val urlTokenRegex = Regex("""https?://[^\s"'<>]+""", RegexOption.IGNORE_CASE)
    private val sharePathRegex = Regex("""/am/(share/u/[A-Za-z0-9_-]{1,128}/p/[A-Za-z0-9_-]{1,128})""")

    private fun isAllowedHost(host: String?): Boolean {
        val h = host?.lowercase() ?: return false
        return h == "alight.link" || h == "alight.page.link" || h == "alightcreative.com" || h == "www.alightcreative.com"
    }

    fun extractSharePath(text: String): String? {
        return sharePathRegex.find(text)?.groupValues?.get(1)
    }

    fun extractUrlFromText(text: String): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        val match = urlTokenRegex.find(trimmed)?.value?.trimEnd('.', ',', ')', ']', '!', '?', ';')
        if (match != null) return match
        if (trimmed.startsWith("alight.link/") || trimmed.startsWith("alight.page.link/") || trimmed.startsWith("alightcreative.com/")) {
            return "https://$trimmed"
        }
        return null
    }

    private fun buildPackageUrlFromSharePath(sharePath: String): String {
        val encoded = sharePath.replace("/", "%2F")
        return "https://$STORAGE_HOST$STORAGE_ROOT$encoded%2Fprojectfiles.zip?alt=media"
    }

    fun resolvePackageUrl(rawInput: String): String {
        val urlText = extractUrlFromText(rawInput) ?: error("Tidak ditemukan URL preset")
        var current = URI(urlText)
        if (current.scheme == "http") {
            current = URI("https:" + current.rawSchemeSpecificPart)
        }
        require(isAllowedHost(current.host)) { "Link bukan dari Alight Motion" }

        extractSharePath(current.rawPath.orEmpty())?.let {
            return buildPackageUrlFromSharePath(it)
        }

        for (hop in 0 until MAX_REDIRECT_HOPS) {
            val conn = (current.toURL().openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 15_000
                requestMethod = "GET"
                setRequestProperty("User-Agent", "Mozilla/5.0 (Android) AMPresetStudio/3.0")
            }
            try {
                val code = conn.responseCode
                if (code in setOf(301, 302, 303, 307, 308)) {
                    val loc = conn.getHeaderField("Location") ?: break
                    val next = current.resolve(loc)
                    if (!isAllowedHost(next.host)) break
                    extractSharePath(next.rawPath.orEmpty())?.let {
                        return buildPackageUrlFromSharePath(it)
                    }
                    current = next
                    continue
                }
                if (code == HttpURLConnection.HTTP_OK) {
                    val html = conn.inputStream.use { inp ->
                        val out = ByteArray(MAX_HTML_BYTES)
                        var offset = 0
                        while (offset < out.size) {
                            val r = inp.read(out, offset, out.size - offset)
                            if (r <= 0) break
                            offset += r
                        }
                        String(out, 0, offset, Charsets.UTF_8)
                    }
                    extractSharePath(html)?.let { return buildPackageUrlFromSharePath(it) }
                    error("Halaman tidak memuat ID preset Alight Motion")
                }
                error("Gagal mengakses short link (HTTP $code)")
            } finally {
                conn.disconnect()
            }
        }
        error("Short link gagal diarahkan ke preset Alight Motion")
    }

    fun importFromShareLink(
        context: Context,
        shareUrl: String,
        mediaRepo: MediaRepository,
        onStatus: (String) -> Unit,
    ): SceneDoc {
        onStatus("Memeriksa link preset...")
        val pkgUrl = resolvePackageUrl(shareUrl)
        onStatus("Mengunduh paket preset...")
        val conn = (URI(pkgUrl).toURL().openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 60_000
            requestMethod = "GET"
        }
        try {
            if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                error("Gagal mengunduh preset (HTTP ${conn.responseCode})")
            }
            if (conn.contentLengthLong > MAX_BYTES) {
                error("Ukuran preset melebihi 128 MB")
            }
            return conn.inputStream.use { stream ->
                importFromZipStream(context, stream, mediaRepo, onStatus)
            }
        } finally {
            conn.disconnect()
        }
    }

    fun importFromZipUri(
        context: Context,
        uri: Uri,
        mediaRepo: MediaRepository,
        onStatus: (String) -> Unit,
    ): SceneDoc {
        val stream = context.contentResolver.openInputStream(uri) ?: error("File ZIP tidak dapat dibaca")
        return stream.use { importFromZipStream(context, it, mediaRepo, onStatus) }
    }

    private fun prepareCacheDir(context: Context): File {
        val root = File(context.cacheDir, "preset_active")
        if (root.exists()) {
            runCatching { root.deleteRecursively() }
        }
        root.mkdirs()
        return root
    }

    private fun importFromZipStream(
        context: Context,
        stream: InputStream,
        mediaRepo: MediaRepository,
        onStatus: (String) -> Unit,
    ): SceneDoc {
        val sessionDir = prepareCacheDir(context)
        var xmlText: String? = null
        val savedFiles = mutableMapOf<String, File>()

        ZipInputStream(stream).use { zis ->
            var entry = zis.nextEntry
            var totalBytes = 0L
            val buf = ByteArray(16384)
            while (entry != null) {
                if (!entry.isDirectory) {
                    val base = File(entry.name).name
                    if (base.isNotBlank() && !base.startsWith(".")) {
                        val safeName = base.replace(Regex("[^A-Za-z0-9._@-]"), "_")
                        val outFile = File(sessionDir, safeName)
                        if (outFile.canonicalPath.startsWith(sessionDir.canonicalPath + File.separator)) {
                            outFile.outputStream().use { out ->
                                var read = zis.read(buf)
                                while (read > 0) {
                                    totalBytes += read
                                    if (totalBytes > MAX_BYTES) error("Isi paket melebihi 128 MB")
                                    out.write(buf, 0, read)
                                    read = zis.read(buf)
                                }
                            }
                            if (base.lowercase().endsWith(".xml") && xmlText == null) {
                                xmlText = outFile.readText(Charsets.UTF_8)
                            } else {
                                savedFiles[base] = outFile
                            }
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val xml = xmlText ?: error("Tidak ada file XML di dalam paket preset")
        onStatus("Membaca XML dan bahan media...")
        val scene = XmlSceneParser.parse(xml, AmMigrationBrain.get(context))
        mediaRepo.clear()

        val audioKey = mediaRepo.normalizeKey(scene.audioUri)
        for ((name, file) in savedFiles) {
            val lower = name.lowercase()
            when {
                lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") || lower.endsWith(".webp") -> {
                    MediaRepository.decodeUprightFile(file, 2048)?.let { mediaRepo.putBitmap(name, it) }
                }
                lower.endsWith(".ttf") || lower.endsWith(".otf") -> {
                    mediaRepo.putFontFile(name, file)
                }
                lower.endsWith(".mp4") || lower.endsWith(".mov") || lower.endsWith(".mkv") -> {
                    mediaRepo.putVideoFile(name, file)
                    extractVideoFrame(file)?.let { mediaRepo.putBitmap(name, it) }
                    if (audioKey.isNotBlank() && mediaRepo.normalizeKey(name) == audioKey) {
                        mediaRepo.audioFile = file
                    }
                }
                lower.endsWith(".mp3") || lower.endsWith(".m4a") || lower.endsWith(".wav") || lower.endsWith(".aac") -> {
                    if (mediaRepo.audioFile == null || mediaRepo.normalizeKey(name) == audioKey) {
                        mediaRepo.audioFile = file
                    }
                }
            }
        }
        return scene
    }

    fun extractVideoFrame(file: File): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    fun decodeScaled(file: File, maxDim: Int): Bitmap? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            var sample = 1
            while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        }.getOrNull()
    }

    fun decodeScaledUri(context: Context, uri: Uri, maxDim: Int): Bitmap? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        }.getOrNull()
    }
}
