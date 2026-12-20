package com.amstudio.app

import android.graphics.Color
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs

object XmlSceneParser {
    private val layerTags = setOf("shape", "image", "text", "nullobj", "embedscene", "video", "audio")

    private fun parseFloats(raw: String?, fallback: FloatArray): FloatArray {
        if (raw.isNullOrBlank()) return fallback
        val trimmed = raw.trim()
        if (trimmed == "true") return floatArrayOf(1f)
        if (trimmed == "false") return floatArrayOf(0f)
        val nums = trimmed.split(",").mapNotNull { it.trim().toFloatOrNull() }
        return if (nums.isNotEmpty()) nums.toFloatArray() else fallback
    }

    private fun parseColor(raw: String?, fallback: Int): Int {
        if (raw.isNullOrBlank()) return fallback
        return runCatching {
            val clean = if (raw.startsWith("#")) raw else "#$raw"
            Color.parseColor(clean)
        }.getOrDefault(fallback)
    }

    private fun childElement(parent: Element, tag: String): Element? {
        val nodes = parent.childNodes
        for (i in 0 until nodes.length) {
            val n = nodes.item(i)
            if (n is Element && n.tagName == tag) return n
        }
        return null
    }

    private fun childProperty(parent: Element, name: String): Element? {
        val nodes = parent.childNodes
        for (i in 0 until nodes.length) {
            val n = nodes.item(i)
            if (n is Element && n.tagName == "property" && n.getAttribute("name") == name) return n
        }
        return null
    }

    private fun parseAnim(el: Element?, fallback: FloatArray): AnimProp {
        if (el == null) return AnimProp(fallback)
        val keys = mutableListOf<KeyframeSpec>()
        val nodes = el.childNodes
        for (i in 0 until nodes.length) {
            val c = nodes.item(i)
            if (c is Element && c.tagName == "kf") {
                val t = c.getAttribute("t").toFloatOrNull() ?: continue
                val v = parseFloats(c.getAttribute("v"), fallback)
                val e = Easing.parse(c.getAttribute("e"))
                keys.add(KeyframeSpec(t, v, e))
            }
        }
        keys.sortBy { it.t }
        val direct = if (el.hasAttribute("value")) parseFloats(el.getAttribute("value"), fallback) else fallback
        return AnimProp(if (keys.isNotEmpty()) keys.first().values else direct, keys)
    }

    private fun normalizeEffectId(rawId: String): String {
        val tail = rawId.substringAfterLast('.').lowercase()
        return when (tail) {
            "boxblur2" -> "boxblur"
            "gaussianblur" -> "blur"
            "wavewarp2" -> "wavewarp"
            "oscillate3", "oscillate2" -> "oscillate"
            "swing2" -> "swing"
            "swirl4", "swirl2" -> "swirl"
            "tile", "tiles2" -> "tiles"
            "colorhot", "colorhot2" -> "exposure"
            "lumakey3" -> "lumakey"
            else -> tail
        }
    }

    private fun shortName(raw: String): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\')
        return if (base.length > 36) base.take(33) + "..." else base
    }

    fun parse(xmlText: String): SceneDoc {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        }
        val doc = factory.newDocumentBuilder().parse(ByteArrayInputStream(xmlText.toByteArray(Charsets.UTF_8)))
        val root = doc.documentElement ?: error("XML kosong")
        if (!root.tagName.equals("scene", ignoreCase = true)) {
            error("Root XML harus <scene>")
        }

        val width = (root.getAttribute("width").toIntOrNull() ?: 1080).coerceIn(64, 4096)
        val height = (root.getAttribute("height").toIntOrNull() ?: 1080).coerceIn(64, 4096)
        val fps = (root.getAttribute("fps").toIntOrNull() ?: 60).coerceIn(15, 60)
        val totalTimeMs = (root.getAttribute("totalTime").toLongOrNull() ?: 4000L).coerceAtLeast(500L)
        val bgColor = parseColor(root.getAttribute("bgcolor"), Color.parseColor("#FF12141A"))
        val title = root.getAttribute("title").ifBlank { "Untitled Scene" }

        val mediaMap = mutableMapOf<String, MediaEntry>()
        val children = root.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node is Element && node.tagName.equals("media", ignoreCase = true)) {
                val uri = node.getAttribute("uri")
                if (uri.isNotBlank()) {
                    mediaMap[uri] = MediaEntry(
                        uri = uri,
                        filename = node.getAttribute("filename").ifBlank { node.getAttribute("title") },
                        type = node.getAttribute("type"),
                        width = node.getAttribute("width").toIntOrNull() ?: 0,
                        height = node.getAttribute("height").toIntOrNull() ?: 0,
                    )
                }
            }
        }

        val layers = mutableListOf<LayerItem>()
        for (i in 0 until children.length) {
            val el = children.item(i)
            if (el !is Element) continue
            val tag = el.tagName.lowercase()
            if (tag !in layerTags) continue

            val fillType = el.getAttribute("fillType").lowercase()
            val fillImage = el.getAttribute("fillImage")
            val fillVideo = el.getAttribute("fillVideo")
            val mediaUri = fillImage.ifBlank { fillVideo.ifBlank { el.getAttribute("src") } }
            val mediaInfo = mediaMap[mediaUri]
            val shapeCode = el.getAttribute("s").ifBlank { ".rect" }

            val kind = when (tag) {
                "shape" -> when {
                    fillType == "media" || mediaUri.isNotBlank() -> {
                        if (fillVideo.isNotBlank() || mediaInfo?.type?.startsWith("video/") == true) "video" else "image"
                    }
                    shapeCode == ".circle" || shapeCode == ".oval" -> "circle"
                    else -> "rect"
                }
                "embedscene" -> "group"
                "nullobj" -> "null"
                else -> tag
            }

            val label = el.getAttribute("label").ifBlank {
                if (!mediaInfo?.filename.isNullOrBlank()) shortName(mediaInfo!!.filename) else "$kind ${layers.size + 1}"
            }

            val transformEl = childElement(el, "transform")
            val loc = parseAnim(transformEl?.let { childElement(it, "location") }, floatArrayOf(width * 0.5f, height * 0.5f, 0f))
            val scl = parseAnim(transformEl?.let { childElement(it, "scale") }, floatArrayOf(1f, 1f))
            val rot = parseAnim(transformEl?.let { childElement(it, "rotation") }, floatArrayOf(0f))
            val op = parseAnim(transformEl?.let { childElement(it, "opacity") }, floatArrayOf(1f))

            val sizeEl = childElement(el, "size") ?: childProperty(el, "size")
            val rawSize = sizeEl?.let { parseFloats(it.getAttribute("value"), floatArrayOf()) }
            val layerW: Float
            val layerH: Float
            if (rawSize != null && rawSize.size >= 2 && rawSize[0] > 0f && rawSize[1] > 0f) {
                val mult = if (sizeEl.tagName == "size") 1f else 2f
                layerW = abs(rawSize[0]) * mult
                layerH = abs(rawSize[1]) * mult
            } else if (kind == "image" || kind == "video") {
                layerW = (mediaInfo?.width?.takeIf { it > 0 } ?: width).toFloat()
                layerH = (mediaInfo?.height?.takeIf { it > 0 } ?: height).toFloat()
            } else {
                layerW = 280f
                layerH = 280f
            }

            val fillColorEl = childElement(el, "fillColor")
            val fillColor = parseColor(fillColorEl?.getAttribute("value"), Color.parseColor("#FF3B7BF6"))
            val contentEl = childElement(el, "content")

            val effects = mutableListOf<EffectItem>()
            val inner = el.childNodes
            for (j in 0 until inner.length) {
                val fx = inner.item(j)
                if (fx !is Element || fx.tagName != "effect") continue
                val rawId = fx.getAttribute("id")
                val params = mutableMapOf<String, AnimProp>()
                val props = fx.childNodes
                for (k in 0 until props.length) {
                    val p = props.item(k)
                    if (p is Element && p.tagName == "property") {
                        val name = p.getAttribute("name")
                        if (name.isNotBlank()) params[name] = parseAnim(p, floatArrayOf(0f))
                    }
                }
                effects.add(
                    EffectItem(
                        id = normalizeEffectId(rawId),
                        rawId = rawId,
                        enabled = fx.getAttribute("locallyApplied") != "false",
                        params = params,
                    ),
                )
            }

            layers.add(
                LayerItem(
                    id = el.getAttribute("id").ifBlank { "layer-${layers.size + 1}" },
                    kind = kind,
                    shape = shapeCode,
                    label = label,
                    visible = el.getAttribute("hidden") != "true",
                    startTimeMs = el.getAttribute("startTime").toLongOrNull() ?: 0L,
                    endTimeMs = el.getAttribute("endTime").toLongOrNull() ?: totalTimeMs,
                    blend = el.getAttribute("blending").ifBlank { "normal" }.lowercase(),
                    mediaUri = mediaUri,
                    mediaFilename = mediaInfo?.filename.orEmpty(),
                    mediaFillMode = el.getAttribute("mediaFillMode").ifBlank { "fill" }.lowercase(),
                    width = layerW,
                    height = layerH,
                    fillColor = fillColor,
                    text = contentEl?.textContent?.trim().orEmpty(),
                    location = loc,
                    scale = scl,
                    rotation = rot,
                    opacity = op,
                    effects = effects,
                ),
            )
        }

        return SceneDoc(
            title = title,
            width = width,
            height = height,
            fps = fps,
            totalTimeMs = totalTimeMs,
            bgColor = bgColor,
            layers = layers,
            mediaMap = mediaMap,
            sourceXml = xmlText,
        )
    }

    fun demoXml(): String = """
        <?xml version="1.0" encoding="UTF-8"?>
        <scene title="AM Studio Demo" width="1080" height="1920" fps="60" totalTime="4000" bgcolor="#FF12141A">
          <shape id="bg-card" label="Backdrop Card" s=".rect" startTime="0" endTime="4000">
            <size value="780,1040" />
            <fillColor value="#FF1E2433" />
            <transform>
              <location value="540,960,0" />
              <scale value="1,1" />
              <rotation value="0" />
              <opacity value="1" />
            </transform>
          </shape>
          <shape id="hero-card" label="Motion Card" s=".roundrect" startTime="0" endTime="4000">
            <size value="560,560" />
            <fillColor value="#FF4C7EF3" />
            <transform>
              <location>
                <kf t="0" v="540,920,0" />
                <kf t="0.5" v="540,800,0" e="cubicBezier 0.22 1 0.36 1" />
                <kf t="1" v="540,920,0" e="cubicBezier 0.45 0 0.55 1" />
              </location>
              <scale>
                <kf t="0" v="0.92,0.92" />
                <kf t="0.5" v="1.08,1.08" e="cubicBezier 0.22 1 0.36 1" />
                <kf t="1" v="0.92,0.92" e="cubicBezier 0.45 0 0.55 1" />
              </scale>
              <rotation>
                <kf t="0" v="-5" />
                <kf t="0.5" v="5" e="cubicBezier 0.4 0 0.2 1" />
                <kf t="1" v="-5" e="cubicBezier 0.4 0 0.2 1" />
              </rotation>
              <opacity value="1" />
            </transform>
          </shape>
          <text id="title-txt" label="Headline" startTime="0" endTime="4000">
            <content>60fps Native Studio</content>
            <size value="860,160" />
            <fillColor value="#FFEEF1F6" />
            <transform>
              <location>
                <kf t="0" v="540,1420,0" />
                <kf t="0.4" v="540,1360,0" e="bounce 0.6 0.45" />
                <kf t="1" v="540,1360,0" />
              </location>
              <scale value="1,1" />
              <rotation value="0" />
              <opacity value="1" />
            </transform>
          </text>
        </scene>
    """.trimIndent()
}
