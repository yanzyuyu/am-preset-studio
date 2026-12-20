package com.amstudio.app

import com.amstudio.engine.AmEffectCatalog
import com.amstudio.engine.AmMigrationBrain
import com.amstudio.engine.AmScene
import com.amstudio.engine.AmXmlNode
import com.amstudio.engine.formatFloats
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

object XmlSceneParser {
    private val docCounter = AtomicLong(1L)

    private class RawNode(
        val name: String,
        val attrs: Map<String, String>,
    ) {
        val children = mutableListOf<RawNode>()
        val text = StringBuilder()

        fun attr(key: String): String = attrs[key].orEmpty()
        fun child(tag: String): RawNode? = children.firstOrNull { it.name == tag }
        fun prop(propName: String): RawNode? = children.firstOrNull { it.name == "property" && it.attr("name") == propName }
    }

    private fun parseTree(xmlText: String): RawNode {
        val cleaned = xmlText.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        val factory = XmlPullParserFactory.newInstance()
        factory.isNamespaceAware = false
        val parser = factory.newPullParser()
        parser.setInput(StringReader(cleaned))

        val stack = ArrayDeque<RawNode>()
        var root: RawNode? = null
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val attrs = LinkedHashMap<String, String>(parser.attributeCount)
                    for (i in 0 until parser.attributeCount) {
                        val k = parser.getAttributeName(i) ?: continue
                        attrs[k] = parser.getAttributeValue(i) ?: ""
                    }
                    val node = RawNode(parser.name ?: "", attrs)
                    if (stack.isEmpty()) {
                        root = node
                    } else if (stack.size < 64) {
                        stack.last().children.add(node)
                    }
                    stack.addLast(node)
                }
                XmlPullParser.TEXT -> {
                    val txt = parser.text
                    if (!txt.isNullOrEmpty() && stack.isNotEmpty()) {
                        stack.last().text.append(txt)
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (stack.isNotEmpty()) stack.removeLast()
                }
            }
            event = parser.next()
        }
        return root ?: error("XML kosong")
    }

    private fun parseFloatArray(raw: String?, fallback: FloatArray): FloatArray {
        if (raw.isNullOrBlank()) return fallback
        val trimmed = raw.trim()
        if (trimmed.equals("true", ignoreCase = true)) return floatArrayOf(1f)
        if (trimmed.equals("false", ignoreCase = true)) return floatArrayOf(0f)
        if (trimmed.startsWith("#")) {
            val c = parseArgbColor(trimmed, 0xFF3B7BF6.toInt())
            return argbToFloatArray(c)
        }
        val nums = trimmed.split(",").mapNotNull { it.trim().toFloatOrNull() }.filter { it.isFinite() }
        return if (nums.isNotEmpty()) nums.toFloatArray() else fallback
    }

    private fun parseAnim(node: RawNode?, fallback: FloatArray): AnimProp {
        if (node == null) return AnimProp(fallback)
        val keys = mutableListOf<KeyframeSpec>()
        for (c in node.children) {
            if (c.name != "kf") continue
            val t = c.attr("t").toFloatOrNull() ?: continue
            if (!t.isFinite()) continue
            val v = parseFloatArray(c.attrs["v"], fallback)
            val e = Easing.parse(c.attrs["e"])
            keys.add(KeyframeSpec(t, v, e))
        }
        keys.sortBy { it.t }
        val direct = if (node.attrs.containsKey("value")) parseFloatArray(node.attrs["value"], fallback) else fallback
        return AnimProp(if (keys.isNotEmpty()) keys.first().values else direct, keys)
    }

    private fun normalizeEffectId(rawId: String): String {
        val tail = rawId.substringAfterLast('.').lowercase()
        return when (tail) {
            "wavewarp2" -> "wavewarp"
            "circularripple2" -> "circularripple"
            "gaussianblur" -> "blur"
            "boxblur2" -> "boxblur"
            "motionblur2", "motionblur3", "motionblur4", "dblur" -> "motionblur"
            "zoomblur3" -> "zoomblur"
            "oscillate2", "oscillate3" -> "oscillate"
            "swing2" -> "swing"
            "shake2", "autoshake", "randomdisplace" -> "shake"
            "swirl2", "swirl4" -> "swirl"
            "tile", "tiles2" -> "tiles"
            "lumakey2", "lumakey3" -> "lumakey"
            "colorhot", "colorhot2" -> "colorhot"
            "flip", "flip2" -> "mirror"
            "blink2" -> "blink"
            "longshadow2", "edgeglow", "glowscan" -> "glow"
            "colortint" -> "colorize"
            "colortune" -> "brightcont"
            else -> tail
        }
    }

    private fun shortFilename(raw: String): String {
        val base = raw.removePrefix("am:").substringAfterLast('/').substringAfterLast('\\')
        return if (base.length > 34) base.take(31) + "..." else base
    }

    private fun parseSceneLayers(
        sceneNode: RawNode,
        sceneWidth: Int,
        sceneHeight: Int,
        totalTimeMs: Long,
        mediaMap: Map<String, MediaEntry>,
        layerIndexBase: IntArray,
        catalog: AmEffectCatalog?,
    ): MutableList<LayerItem> {
        val layers = mutableListOf<LayerItem>()
        for (el in sceneNode.children) {
            val tag = el.name
            val tagLower = tag.lowercase()
            if (tagLower !in setOf("shape", "text", "embedscene", "nullobj", "image", "video", "audio")) continue

            val id = el.attr("id").ifBlank { "layer-${layerIndexBase[0] + 1}" }
            layerIndexBase[0] += 1
            val parentId = el.attr("parent").takeIf { it.isNotBlank() && it != "0" }
            val startTimeMs = el.attr("startTime").toLongOrNull() ?: 0L
            val endTimeMs = (el.attr("endTime").toLongOrNull() ?: totalTimeMs).coerceAtLeast(startTimeMs)
            val visible = el.attr("hidden") != "true"
            val blend = el.attr("blending").ifBlank { "normal" }.lowercase()
            val fillType = el.attr("fillType").lowercase()
            val fillImage = el.attr("fillImage")
            val fillVideo = el.attr("fillVideo")
            val mediaUri = fillImage.ifBlank { fillVideo.ifBlank { el.attr("src") } }
            val mediaEntry = mediaMap[mediaUri]
            val mediaFilename = when {
                mediaEntry != null && mediaEntry.filename.isNotBlank() -> mediaEntry.filename
                mediaUri.startsWith("am:") -> mediaUri.removePrefix("am:")
                else -> ""
            }
            val shapeCode = el.attr("s").ifBlank { ".rect" }

            val kind = when (tagLower) {
                "shape" -> when {
                    fillType == "media" || mediaUri.isNotBlank() -> {
                        val isVideo = fillVideo.isNotBlank() ||
                            mediaEntry?.type?.startsWith("video/") == true ||
                            mediaFilename.endsWith(".mp4", ignoreCase = true)
                        if (isVideo) "video" else "image"
                    }
                    shapeCode == ".circle" || shapeCode == ".oval" || shapeCode == ".ellipse" -> "circle"
                    else -> "rect"
                }
                "embedscene" -> "group"
                "nullobj" -> "null"
                else -> tagLower
            }

            val label = el.attr("label").trim().ifBlank {
                val entryTitle = mediaEntry?.title.orEmpty().trim()
                when {
                    entryTitle.isNotBlank() -> shortFilename(entryTitle)
                    mediaFilename.isNotBlank() -> shortFilename(mediaFilename)
                    kind == "image" -> "Image ${layerIndexBase[0]}"
                    kind == "video" -> "Video ${layerIndexBase[0]}"
                    kind == "group" -> "Group ${layerIndexBase[0]}"
                    kind == "null" -> "Null ${layerIndexBase[0]}"
                    kind == "text" -> "Text ${layerIndexBase[0]}"
                    kind == "audio" -> "Audio"
                    else -> "Shape ${layerIndexBase[0]}"
                }
            }

            val transform = el.child("transform")
            val defaultLoc = if (parentId != null) {
                floatArrayOf(0f, 0f, 0f)
            } else {
                floatArrayOf(sceneWidth * 0.5f, sceneHeight * 0.5f, 0f)
            }
            val loc = parseAnim(transform?.child("location"), defaultLoc)
            val piv = parseAnim(transform?.child("pivot"), floatArrayOf(0f, 0f))
            val scl = parseAnim(transform?.child("scale"), floatArrayOf(1f, 1f))
            val rot = parseAnim(transform?.child("rotation"), floatArrayOf(0f))
            val op = parseAnim(transform?.child("opacity"), floatArrayOf(1f))

            val directSize = el.child("size")
            val propSize = el.prop("size")
            val sizeAnim = when {
                directSize != null -> {
                    val base = parseFloatArray(directSize.attrs["value"], floatArrayOf(200f, 200f))
                    AnimProp(floatArrayOf(abs(base.getOrElse(0) { 200f }) * 0.5f, abs(base.getOrElse(1) { 200f }) * 0.5f))
                }
                propSize != null -> parseAnim(propSize, floatArrayOf(100f, 100f))
                else -> AnimProp(floatArrayOf(100f, 100f))
            }

            val cornerRadiusAnim = parseAnim(el.prop("cornerRadius"), floatArrayOf(25f))
            val fillColorNode = el.child("fillColor")
            val defaultFill = if (kind == "text") 0xFFEEF1F6.toInt() else 0xFF3B7BF6.toInt()
            val fillColorAnim = parseAnim(fillColorNode, argbToFloatArray(defaultFill))
            val fillColorInt = floatArrayToArgb(fillColorAnim.defaultValues, defaultFill)

            val mediaCrop = el.attrs["mediaCrop"]?.let { raw ->
                val v = parseFloatArray(raw, floatArrayOf())
                if (v.size == 4) v else null
            }

            val contentNode = el.child("content")
            val textContent = contentNode?.text?.toString()?.trim().orEmpty()
            val textSizePx = ((el.attr("size").toFloatOrNull() ?: 18f) * 3f).coerceIn(12f, 220f)
            val textWrapWidth = (el.attr("wrapWidth").toFloatOrNull() ?: 512f).coerceIn(64f, 4096f)
            val textAlign = el.attr("align").ifBlank { "center" }.lowercase()

            val effects = mutableListOf<EffectItem>()
            for (c in el.children) {
                if (c.name != "effect") continue
                val rawId = c.attr("id")
                val props = mutableMapOf<String, AnimProp>()
                for (p in c.children) {
                    if (p.name != "property") continue
                    val pName = p.attr("name")
                    if (pName.isNotBlank()) {
                        props[pName] = parseAnim(p, floatArrayOf(0f))
                    }
                }
                val fxDef = catalog?.find(rawId)
                effects.add(
                    EffectItem(
                        id = normalizeEffectId(rawId),
                        rawId = rawId,
                        enabled = c.attr("hidden") != "true",
                        params = props,
                        label = fxDef?.name ?: normalizeEffectId(rawId).uppercase(),
                    ),
                )
            }

            var groupChildren = mutableListOf<LayerItem>()
            var groupWidth = sceneWidth
            var groupHeight = sceneHeight
            val groupInTimeMs = el.attr("inTime").toLongOrNull() ?: 0L
            val groupSpeed = (el.attr("speed").toFloatOrNull() ?: 1f).takeIf { it > 0f && it.isFinite() } ?: 1f
            if (kind == "group") {
                val inner = el.child("scene")
                if (inner != null) {
                    groupWidth = (inner.attr("width").toIntOrNull() ?: sceneWidth).coerceIn(64, 4096)
                    groupHeight = (inner.attr("height").toIntOrNull() ?: sceneHeight).coerceIn(64, 4096)
                    val innerDuration = (inner.attr("totalTime").toLongOrNull() ?: totalTimeMs).coerceAtLeast(1L)
                    groupChildren = parseSceneLayers(inner, groupWidth, groupHeight, innerDuration, mediaMap, layerIndexBase, catalog)
                }
            }

            layers.add(
                LayerItem(
                    id = id,
                    parentId = parentId,
                    kind = kind,
                    shape = shapeCode,
                    label = label,
                    visible = visible,
                    startTimeMs = startTimeMs,
                    endTimeMs = endTimeMs,
                    blend = blend,
                    fillType = fillType,
                    mediaUri = mediaUri,
                    mediaFilename = mediaFilename,
                    mediaFillMode = el.attr("mediaFillMode").ifBlank { "fill" }.lowercase(),
                    mediaCrop = mediaCrop,
                    sizeAnim = sizeAnim,
                    cornerRadiusAnim = cornerRadiusAnim,
                    fillColorAnim = fillColorAnim,
                    fillColorInt = fillColorInt,
                    text = textContent,
                    textSizePx = textSizePx,
                    textWrapWidth = textWrapWidth,
                    textAlign = textAlign,
                    location = loc,
                    pivot = piv,
                    scale = scl,
                    rotation = rot,
                    opacity = op,
                    effects = effects,
                    groupChildren = groupChildren,
                    groupWidth = groupWidth,
                    groupHeight = groupHeight,
                    groupInTimeMs = groupInTimeMs,
                    groupSpeed = groupSpeed,
                ),
            )
        }
        return layers
    }

    fun parse(xmlText: String, brain: AmMigrationBrain? = null): SceneDoc {
        val migratedRoot: AmXmlNode? = if (brain != null) {
            runCatching { brain.migrate(xmlText).scene.node }.getOrElse { runCatching { AmXmlNode.parse(xmlText) }.getOrNull() }
        } else {
            runCatching { AmXmlNode.parse(xmlText) }.getOrNull()
        }
        val parseSource = migratedRoot?.toXml() ?: xmlText
        val root = parseTree(parseSource)
        if (!root.name.equals("scene", ignoreCase = true)) {
            error("Root XML harus <scene>")
        }

        val width = (root.attr("width").toIntOrNull() ?: 1080).coerceIn(64, 4096)
        val height = (root.attr("height").toIntOrNull() ?: 1920).coerceIn(64, 4096)
        val fps = (root.attr("fps").toIntOrNull() ?: 60).coerceIn(15, 60)
        val totalTimeMs = (root.attr("totalTime").toLongOrNull() ?: 4000L).coerceAtLeast(500L)
        val bgColor = parseArgbColor(root.attr("bgcolor"), 0xFF111318.toInt())
        val title = root.attr("title").ifBlank { "Untitled Scene" }

        val mediaMap = LinkedHashMap<String, MediaEntry>()
        for (c in root.children) {
            if (!c.name.equals("media", ignoreCase = true)) continue
            val uri = c.attr("uri")
            if (uri.isBlank()) continue
            mediaMap[uri] = MediaEntry(
                uri = uri,
                filename = c.attr("filename"),
                title = c.attr("title"),
                type = c.attr("type"),
                width = c.attr("width").toIntOrNull() ?: 0,
                height = c.attr("height").toIntOrNull() ?: 0,
            )
        }

        val layers = parseSceneLayers(root, width, height, totalTimeMs, mediaMap, intArrayOf(0), brain?.catalog)
        val audioUri = layers.firstOrNull { it.kind == "audio" }?.mediaUri.orEmpty()

        return SceneDoc(
            docId = docCounter.getAndIncrement(),
            title = title,
            width = width,
            height = height,
            fps = fps,
            totalTimeMs = totalTimeMs,
            bgColor = bgColor,
            layers = layers,
            mediaMap = mediaMap,
            audioUri = audioUri,
            sourceXml = xmlText,
            migratedRoot = migratedRoot,
        )
    }

    fun slotEngineUri(slotKey: String): String = "amstudio://slot/$slotKey"

    private fun shiftVec(raw: String, dx: Float, dy: Float): String {
        val parts = raw.split(',').map { it.trim().toFloatOrNull() ?: 0f }.toFloatArray()
        if (parts.isNotEmpty()) parts[0] += dx
        if (parts.size >= 2) parts[1] += dy
        return formatFloats(parts)
    }

    private fun scaleVec(raw: String, factor: Float): String {
        val parts = raw.split(',').map { it.trim().toFloatOrNull() ?: 1f }.toFloatArray()
        for (i in 0 until minOf(2, parts.size)) parts[i] *= factor
        return formatFloats(parts)
    }

    private fun addScalar(raw: String, delta: Float): String {
        val parts = raw.split(',').map { it.trim().toFloatOrNull() ?: 0f }.toFloatArray()
        if (parts.isNotEmpty()) parts[0] += delta
        return formatFloats(parts)
    }

    private fun mulScalar(raw: String, factor: Float): String {
        val value = raw.trim().toFloatOrNull() ?: 1f
        return formatFloats(floatArrayOf((value * factor).coerceIn(0f, 1f)))
    }

    private fun transformProperty(node: AmXmlNode, op: (String) -> String): AmXmlNode {
        val nextAttrs = if (node.attrs.containsKey("value")) {
            node.attrs + ("value" to op(node.attrs["value"] ?: ""))
        } else {
            node.attrs
        }
        val nextChildren = node.children.map { child ->
            if (child.name == "kf" && child["v"] != null) child.with("v", op(child["v"]!!)) else child
        }
        return node.copy(attrs = nextAttrs, children = nextChildren)
    }

    private fun applyTransformEdits(transform: AmXmlNode, layer: LayerItem): AmXmlNode {
        var next = transform
        if (layer.userOffsetX != 0f || layer.userOffsetY != 0f) {
            val loc = next.child("location") ?: AmXmlNode("location", mapOf("value" to "0,0,0"))
            next = next.withChild("location", transformProperty(loc) { shiftVec(it, layer.userOffsetX, layer.userOffsetY) })
        }
        if (layer.userScale != 1f) {
            val scl = next.child("scale") ?: AmXmlNode("scale", mapOf("value" to "1,1"))
            next = next.withChild("scale", transformProperty(scl) { scaleVec(it, layer.userScale) })
        }
        if (layer.userRotation != 0f) {
            val rot = next.child("rotation") ?: AmXmlNode("rotation", mapOf("value" to "0"))
            next = next.withChild("rotation", transformProperty(rot) { addScalar(it, layer.userRotation) })
        }
        if (layer.userOpacity != 1f) {
            val op = next.child("opacity") ?: AmXmlNode("opacity", mapOf("value" to "1"))
            next = next.withChild("opacity", transformProperty(op) { mulScalar(it, layer.userOpacity) })
        }
        return next
    }

    private fun applyEffectsEdits(node: AmXmlNode, layer: LayerItem): AmXmlNode {
        var fxIndex = 0
        return node.copy(children = node.children.map { child ->
            if (child.name != "effect") return@map child
            val fx = layer.effects.getOrNull(fxIndex++) ?: return@map child
            var next = child.with("hidden", if (fx.enabled) "false" else "true")
            if (fx.userParamOverrides.isNotEmpty()) {
                next = next.copy(children = next.children.map { p ->
                    val name = p["name"]
                    val overrideVal = if (p.name == "property" && name != null) fx.userParamOverrides[name] else null
                    if (overrideVal != null) {
                        val formatted = formatFloats(floatArrayOf(overrideVal))
                        p.copy(attrs = p.attrs + ("value" to formatted), children = emptyList())
                    } else p
                })
            }
            next
        })
    }

    fun buildEngineXml(scene: SceneDoc, mediaRepo: MediaRepository?): String {
        val baseRoot = scene.migratedRoot ?: runCatching { AmXmlNode.parse(scene.sourceXml) }.getOrNull()
            ?: return exportModifiedXml(scene)

        val layerById = scene.allLayersFlattened().associateBy { it.id }
        val slotsByLayerId = HashMap<String, MediaSlot>()
        for (slot in scene.collectMediaSlots()) {
            for (lid in slot.layerIds) slotsByLayerId[lid] = slot
        }
        val extraMedia = LinkedHashMap<String, Pair<Int, Int>>()

        fun patchNode(node: AmXmlNode): AmXmlNode {
            if (node.name == "scene") {
                return node.copy(children = node.children.map(::patchNode))
            }
            if (node.name !in AmScene.LAYER_TAGS) {
                return node
            }
            val id = node["id"].orEmpty()
            val layer = layerById[id] ?: return node.copy(children = node.children.map {
                if (it.name == "scene") patchNode(it) else it
            })

            var next = node.with("hidden", if (layer.visible) "false" else "true")

            if (mediaRepo != null && (layer.kind == "image" || layer.kind == "video")) {
                val slot = slotsByLayerId[id]
                val userBmp = layer.overrideMediaKey?.let { mediaRepo.findBitmapByRawKey(it) }
                    ?: slot?.let { mediaRepo.findBitmapForSlot(it, scene) }
                    ?: mediaRepo.findBitmap(layer)
                val targetUri = if (slot != null && (layer.overrideMediaKey != null || userBmp == null)) {
                    slotEngineUri(slot.slotKey)
                } else {
                    (next["fillImage"] ?: next["fillVideo"]).orEmpty().ifBlank { slot?.sampleUri.orEmpty() }
                }
                if (targetUri.isNotBlank()) {
                    next = next.with("fillType", "media").with("fillImage", targetUri).with("fillVideo", null)
                    val w = userBmp?.width ?: 720
                    val h = userBmp?.height ?: 960
                    extraMedia[targetUri] = w to h
                }
            }

            if (layer.textEdited) {
                val content = next.child("content")
                next = if (content != null) {
                    next.withChild("content", content.copy(text = layer.text))
                } else {
                    next.withChild("content", AmXmlNode("content", text = layer.text))
                }
            }

            if (layer.textSizeEdited && next.name == "text") {
                next = next.with("size", formatFloats(floatArrayOf(layer.textSizePx / 3f)))
            }

            if (next.name == "text" && mediaRepo != null) {
                val fontFile = mediaRepo.findFontFile(next["font"])
                if (fontFile != null && fontFile.exists()) {
                    next = next.with("_fontPath", fontFile.absolutePath)
                }
            }

            if (layer.colorEdited) {
                next = next.withChild("fillColor", AmXmlNode("fillColor", mapOf("value" to formatArgbColor(layer.fillColorInt))))
            }

            val existingTransform = next.child("transform")
            if (existingTransform != null || layer.userOffsetX != 0f || layer.userOffsetY != 0f || layer.userScale != 1f || layer.userRotation != 0f || layer.userOpacity != 1f) {
                next = next.withChild("transform", applyTransformEdits(existingTransform ?: AmXmlNode("transform"), layer))
            }

            next = applyEffectsEdits(next, layer)

            return next.copy(children = next.children.map { child ->
                if (child.name == "scene") patchNode(child) else child
            })
        }

        val patchedRoot = patchNode(baseRoot)
        if (extraMedia.isEmpty()) return patchedRoot.toXml()

        val keptChildren = patchedRoot.children.filterNot { it.name == "media" && it["uri"] in extraMedia.keys }
        val declared = extraMedia.map { (uri, wh) ->
            AmXmlNode(
                "media",
                mapOf(
                    "uri" to uri,
                    "width" to wh.first.toString(),
                    "height" to wh.second.toString(),
                    "orientation" to "0",
                ),
            )
        }
        return patchedRoot.copy(children = declared + keptChildren).toXml()
    }

    private fun escapeXml(value: String): String {
        return value
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
    }

    fun exportModifiedXml(scene: SceneDoc): String {
        return buildEngineXml(scene, null)
    }

    fun demoXml(): String = """
        <?xml version="1.0" encoding="UTF-8"?>
        <scene title="AM Studio Demo" am="com.alightcreative.motion" width="1080" height="1920" fps="60" totalTime="4000" bgcolor="#FF111318">
          <shape id="101" label="Backdrop Plate" s=".rect" startTime="0" endTime="4000" fillType="color">
            <property name="size" type="vec2" value="410,560" />
            <fillColor value="#FF1C2230" />
            <transform>
              <location value="540,940,0" />
              <scale value="1,1" />
              <rotation value="0" />
              <opacity value="1" />
            </transform>
          </shape>
          <shape id="102" label="Wave Card" s=".roundrect" startTime="0" endTime="4000" fillType="color">
            <property name="size" type="vec2" value="280,280" />
            <property name="cornerRadius" type="float" value="48" />
            <fillColor value="#FF4C7EF3" />
            <transform>
              <location>
                <kf t="0" v="540,900,0" />
                <kf t="0.5" v="540,780,0" e="cubicBezier 0.22 1 0.36 1" />
                <kf t="1" v="540,900,0" e="cubicBezier 0.45 0 0.55 1" />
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
            <effect id="com.alightcreative.effects.wavewarp2" locallyApplied="false">
              <property name="phase">
                <kf t="0" v="0" />
                <kf t="1" v="2" e="linear" />
              </property>
              <property name="spacing" value="12" />
              <property name="magnitude" value="14" />
            </effect>
          </shape>
          <shape id="103" label="Soft Glow" s=".circle" startTime="0" endTime="4000" fillType="color" blending="screen">
            <property name="size" type="vec2" value="170,170" />
            <fillColor value="#FFE28748" />
            <transform>
              <location>
                <kf t="0" v="450,820,0" />
                <kf t="0.5" v="640,940,0" e="elastic 0.45 0.35 0.8" />
                <kf t="1" v="450,820,0" e="cubicBezier 0.35 0 0.25 1" />
              </location>
              <scale value="1,1" />
              <rotation value="0" />
              <opacity value="0.78" />
            </transform>
            <effect id="com.alightcreative.effects.gaussianblur" locallyApplied="false">
              <property name="strength" value="0.22" />
            </effect>
          </shape>
          <shape id="104" label="Master CC" s=".rect" startTime="0" endTime="4000" fillType="color">
            <property name="size" type="vec2" value="540,960" />
            <fillColor value="#FFFFFFFF" />
            <transform>
              <location value="540,960,0" />
              <scale value="1,1" />
              <rotation value="0" />
              <opacity value="1" />
            </transform>
            <effect id="com.alightcreative.effects.lift" locallyApplied="false" />
            <effect id="com.alightcreative.effects.vignette" locallyApplied="false">
              <property name="size" value="0.92" />
              <property name="feather" value="0.65" />
              <property name="strength" value="0.45" />
            </effect>
          </shape>
          <text id="105" label="Headline" startTime="0" endTime="4000" size="24" wrapWidth="820" align="center">
            <content>AM Preset Studio</content>
            <fillColor value="#FFEEF1F6" />
            <transform>
              <location>
                <kf t="0" v="540,1390,0" />
                <kf t="0.4" v="540,1340,0" e="bounce 0.6 0.45" />
                <kf t="1" v="540,1340,0" />
              </location>
              <scale value="1,1" />
              <rotation value="0" />
              <opacity value="1" />
            </transform>
          </text>
        </scene>
    """.trimIndent()
}
