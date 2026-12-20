package com.amstudio.app

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.util.zip.ZipInputStream

object PresetImporter {
    private const val STORAGE_HOST = "firebasestorage.googleapis.com"
    private const val STORAGE_ROOT = "/v0/b/alight-creative.appspot.com/o/"
    private const val MAX_BYTES = 128L * 1024L * 1024L
    private val sharePathRegex = Regex("^/am/(share/u/[A-Za-z0-9_-]{1,128}/p/[A-Za-z0-9_-]{1,128})/?$")

    private fun isAllowedHost(host: String?): Boolean {
        val h = host?.lowercase() ?: return false
        return h == "alight.link" || h == "alight.page.link" || h == "alightcreative.com" || h == "www.alightcreative.com"
    }

    private fun buildPackageUrl(uri: URI): String? {
        val path = uri.rawPath ?: return null
        val match = sharePathRegex.matchEntire(path) ?: return null
        val encoded = match.groupValues[1].replace("/", "%2F")
        return "https://$STORAGE_HOST$STORAGE_ROOT$encoded%2Fprojectfiles.zip?alt=media"
    }

    fun resolvePackageUrl(input: String): String {
        val trimmed = input.trim()
        val uri = URI(if (trimmed.startsWith("http")) trimmed else "https://$trimmed")
        require(isAllowedHost(uri.host)) { "Bukan link share Alight Motion" }
        buildPackageUrl(uri)?.let { return it }

        val conn = (uri.toURL().openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 15_000
            readTimeout = 15_000
            requestMethod = "GET"
        }
        return try {
            conn.inputStream.use { it.read() }
            val resolved = conn.url.toURI()
            buildPackageUrl(resolved) ?: error("Short link tidak mengarah ke preset Alight Motion")
        } finally {
            conn.disconnect()
        }
    }

    fun importFromShareLink(context: Context, shareUrl: String, onStatus: (String) -> Unit): SceneDoc {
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
                error("Gagal mengunduh preset (${conn.responseCode})")
            }
            val length = conn.contentLengthLong
            if (length > MAX_BYTES) error("Ukuran preset melebihi batas 128 MB")
            return conn.inputStream.use { stream ->
                importFromZipStream(context, stream, onStatus)
            }
        } finally {
            conn.disconnect()
        }
    }

    fun importFromZipUri(context: Context, uri: Uri, onStatus: (String) -> Unit): SceneDoc {
        val stream = context.contentResolver.openInputStream(uri) ?: error("File ZIP tidak dapat dibaca")
        return stream.use { importFromZipStream(context, it, onStatus) }
    }

    private fun importFromZipStream(context: Context, stream: InputStream, onStatus: (String) -> Unit): SceneDoc {
        val sessionDir = File(context.cacheDir, "preset_${System.currentTimeMillis()}").apply { mkdirs() }
        var xmlText: String? = null
        val savedMedia = mutableMapOf<String, File>()

        ZipInputStream(stream).use { zis ->
            var entry = zis.nextEntry
            var total = 0L
            while (entry != null) {
                if (!entry.isDirectory) {
                    val base = File(entry.name).name
                    if (base.isNotBlank() && !base.startsWith(".")) {
                        val outFile = File(sessionDir, base.replace(Regex("[^A-Za-z0-9._@-]"), "_"))
                        if (outFile.canonicalPath.startsWith(sessionDir.canonicalPath + File.separator)) {
                            outFile.outputStream().use { out ->
                                val buf = ByteArray(16384)
                                var read = zis.read(buf)
                                while (read > 0) {
                                    total += read
                                    if (total > MAX_BYTES) error("Isi ZIP melebihi batas")
                                    out.write(buf, 0, read)
                                    read = zis.read(buf)
                                }
                            }
                            if (base.lowercase().endsWith(".xml") && xmlText == null) {
                                xmlText = outFile.readText(Charsets.UTF_8)
                            } else {
                                savedMedia[base.lowercase()] = outFile
                            }
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val xml = xmlText ?: error("Tidak ada file XML dalam paket preset")
        onStatus("Memuat XML dan gambar...")
        val scene = XmlSceneParser.parse(xml)
        for ((name, file) in savedMedia) {
            if (name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".png") || name.endsWith(".webp")) {
                val bmp = decodeScaled(file, 1280)
                if (bmp != null) scene.bitmaps[name] = bmp
            }
        }
        return scene
    }

    fun decodeScaled(file: File, maxDim: Int): android.graphics.Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        var sample = 1
        while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeFile(file.absolutePath, opts)
    }

    fun decodeScaledUri(context: Context, uri: Uri, maxDim: Int): android.graphics.Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    }
}
