package com.amstudio.engine

import app.absentmotion.engine.NativeEngine
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.Reader
import java.util.Locale

fun String.finiteFloat(): Float? = toFloatOrNull()?.takeIf { it.isFinite() }

fun formatFloats(values: FloatArray): String = values.joinToString(",") { value ->
    val clean = if (value == 0f || !value.isFinite()) 0f else value
    val text = String.format(Locale.US, "%.6f", clean)
    text.trimEnd('0').trimEnd('.').ifEmpty { "0" }
}

data class AmKeyframe(
    val t: Float,
    val v: String,
    val e: String? = null,
    val gen: String? = null,
    val extra: Map<String, String> = emptyMap(),
)

data class AmXmlNode(
    val name: String,
    val attrs: Map<String, String> = emptyMap(),
    val children: List<AmXmlNode> = emptyList(),
    val text: String = "",
) {
    operator fun get(attr: String): String? = attrs[attr]

    fun child(name: String): AmXmlNode? = children.firstOrNull { it.name == name }

    fun with(attr: String, value: String?): AmXmlNode =
        copy(attrs = if (value == null) attrs - attr else attrs + (attr to value))

    fun withChild(name: String, node: AmXmlNode?): AmXmlNode {
        val index = children.indexOfFirst { it.name == name }
        return copy(
            children = when {
                node == null -> children.filterNot { it.name == name }
                index < 0 -> children + node
                else -> children.toMutableList().also { it[index] = node }
            },
        )
    }

    fun toXml(): String = buildString {
        append("<?xml version='1.0' encoding='UTF-8' ?>\n")
        writeTo(this, 0)
    }

    private fun writeTo(out: Appendable, depth: Int) {
        repeat(depth) { out.append("  ") }
        out.append('<').append(name)
        for ((key, value) in attrs) {
            out.append(' ').append(key).append("=\"")
            escapeXml(out, value)
            out.append('"')
        }
        if (children.isEmpty() && text.isEmpty()) {
            out.append(" />\n")
            return
        }
        out.append('>')
        if (children.isEmpty()) {
            escapeXml(out, text)
        } else {
            out.append('\n')
            for (child in children) child.writeTo(out, depth + 1)
            repeat(depth) { out.append("  ") }
        }
        out.append("</").append(name).append(">\n")
    }

    companion object {
        private const val MAX_DEPTH = 256
        private const val IMPORT_NODES = 500_000

        fun parse(xml: String, maxNodes: Int = IMPORT_NODES): AmXmlNode {
            val cleaned = xml.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
            return parse(cleaned.reader(), maxNodes)
        }

        fun parse(source: Reader, maxNodes: Int = IMPORT_NODES): AmXmlNode {
            val factory = XmlPullParserFactory.newInstance()
            factory.isNamespaceAware = false
            val parser = factory.newPullParser()
            parser.setInput(source)
            while (parser.eventType != XmlPullParser.START_TAG) {
                if (parser.eventType == XmlPullParser.END_DOCUMENT) {
                    throw IllegalArgumentException("XML kosong")
                }
                parser.next()
            }
            return readNode(parser, 1, intArrayOf(maxNodes))
        }

        private fun readNode(parser: XmlPullParser, depth: Int, budget: IntArray): AmXmlNode {
            if (depth > MAX_DEPTH) throw IllegalArgumentException("XML terlalu dalam")
            if (--budget[0] < 0) throw IllegalArgumentException("Terlalu banyak node XML")
            val name = parser.name
            val count = parser.attributeCount
            val attrs = when (count) {
                0 -> emptyMap()
                1 -> mapOf(parser.getAttributeName(0) to parser.getAttributeValue(0))
                else -> LinkedHashMap<String, String>(count + count / 3 + 1).apply {
                    for (i in 0 until count) put(parser.getAttributeName(i), parser.getAttributeValue(i))
                }
            }
            var children: ArrayList<AmXmlNode>? = null
            var text: StringBuilder? = null
            while (true) {
                when (parser.next()) {
                    XmlPullParser.START_TAG -> {
                        val child = readNode(parser, depth + 1, budget)
                        (children ?: ArrayList<AmXmlNode>().also { children = it }).add(child)
                    }
                    XmlPullParser.TEXT -> {
                        val chunk = parser.text ?: ""
                        if (chunk.isNotEmpty() && (name == "content" || !(chunk.isBlank() && (chunk.indexOf('\n') >= 0 || chunk.indexOf('\t') >= 0)))) {
                            (text ?: StringBuilder().also { text = it }).append(chunk)
                        }
                    }
                    XmlPullParser.END_TAG -> break
                    XmlPullParser.END_DOCUMENT -> break
                }
            }
            return AmXmlNode(name, attrs, children ?: emptyList(), text?.toString() ?: "")
        }

        private fun escapeXml(out: Appendable, value: String) {
            for (ch in value) {
                when (ch) {
                    '&' -> out.append("&amp;")
                    '<' -> out.append("&lt;")
                    '>' -> out.append("&gt;")
                    '"' -> out.append("&quot;")
                    else -> out.append(ch)
                }
            }
        }
    }
}

private val KnownKeyAttributes = setOf("t", "v", "e", "gen")
private const val HOLD_EASING = "hold"

private fun AmXmlNode.keyTime(): Float? = (this["t"]?.toFloatOrNull() ?: 0f).takeIf { it.isFinite() }

val AmXmlNode.keyframes: List<AmKeyframe>
    get() = children.filter { it.name == "kf" }.mapNotNull { n ->
        n.keyTime()?.let { AmKeyframe(it, n["v"] ?: "", n["e"], n["gen"], n.attrs - KnownKeyAttributes) }
    }.sortedBy { it.t }

val AmXmlNode.isKeyframed: Boolean
    get() = children.any { it.name == "kf" && it.keyTime() != null }

fun AmXmlNode.withKeyframes(keys: List<AmKeyframe>): AmXmlNode = copy(
    attrs = attrs - "value",
    children = children.filterNot { it.name == "kf" } + keys.sortedBy { it.t }.map { k ->
        val nextAttrs = linkedMapOf("t" to String.format(Locale.US, "%.6f", k.t), "v" to k.v)
        if (k.e != null) nextAttrs["e"] = k.e
        if (k.gen != null) nextAttrs["gen"] = k.gen
        nextAttrs.putAll(k.extra)
        AmXmlNode("kf", nextAttrs)
    },
)

fun AmXmlNode.valueAt(time: Float): String? {
    val keys = keyframes
    if (keys.isEmpty()) return this["value"]
    if (!time.isFinite()) return if (time > 0f) keys.last().v else keys.first().v
    val t = loopTime(time, keys.first().t, keys.last().t)
    if (!t.isFinite() || t <= keys.first().t) return keys.first().v
    if (t >= keys.last().t) return keys.last().v
    val next = keys.indexOfFirst { it.t > t }
    if (next <= 0) return keys.last().v
    val a = keys[next - 1]
    val b = keys[next]
    val u = (t - a.t) / (b.t - a.t)
    val easing = b.e
    if (easing == HOLD_EASING) return a.v
    val factor = if (easing.isNullOrEmpty()) u else NativeEngine.ease(easing, u)
    return blendValue(a.v, b.v, factor)
}

private fun AmXmlNode.loopTime(t: Float, start: Float, end: Float): Float {
    val mode = when (this["loop"]) {
        "repeat" -> 1
        "pingpong" -> 2
        else -> return t
    }
    val span = end - start
    if (span <= 1e-6f || t < start) return t
    val pause = (this["loopPause"]?.toFloatOrNull()?.takeIf { it.isFinite() } ?: 0f).coerceIn(0f, 0.95f)
    val cycle = if (mode == 2) 2 * span + pause else span + pause
    val phase = (t - start) % cycle
    return when {
        phase < span -> start + phase
        mode == 1 || phase < span + pause -> end
        phase < 2 * span + pause -> start + (2 * span + pause - phase)
        else -> start
    }
}

private fun blendValue(a: String, b: String, factor: Float): String {
    if (a.startsWith("#") && b.startsWith("#")) {
        val ca = parseHexColor(a)
        val cb = parseHexColor(b)
        if (ca != null && cb != null) {
            val out = IntArray(4) { i ->
                (ca[i] + (cb[i] - ca[i]) * factor).toInt().coerceIn(0, 255)
            }
            return out.joinToString("", "#") { it.toString(16).padStart(2, '0') }
        }
    }
    val pa = a.split(',').map { it.trim().finiteFloat() }
    val pb = b.split(',').map { it.trim().finiteFloat() }
    if (pa.size == pb.size && pa.all { it != null } && pb.all { it != null }) {
        return formatFloats(FloatArray(pa.size) { i -> pa[i]!! + (pb[i]!! - pa[i]!!) * factor })
    }
    return if (factor < 0.5f) a else b
}

private fun parseHexColor(raw: String): IntArray? {
    val hex = raw.trim().removePrefix("#").let { if (it.length == 6) "ff$it" else it }
    if (hex.length != 8) return null
    val parts = IntArray(4)
    for (i in 0 until 4) {
        parts[i] = hex.substring(i * 2, i * 2 + 2).toIntOrNull(16) ?: return null
    }
    return parts
}

@JvmInline
value class AmScene(val node: AmXmlNode) {
    val title: String get() = node["title"] ?: ""
    val width: Int get() = node["width"]?.toIntOrNull() ?: 1080
    val height: Int get() = node["height"]?.toIntOrNull() ?: 1920
    val fps: Int get() = node["fps"]?.toIntOrNull()?.takeIf { it > 0 } ?: 30
    val totalTime: Int get() = node["totalTime"]?.toIntOrNull() ?: 0
    val fromAlight: Boolean
        get() = node["am"]?.startsWith("com.alightcreative") == true ||
            node["alightImport"] == "true" ||
            node["amver"].let { it != null && it != NATIVE_AMVER }

    companion object {
        const val NATIVE_AMVER = "1002592"
        val LAYER_TAGS = setOf(
            "shape", "text", "image", "video", "audio",
            "nullobj", "embedScene", "camera", "light", "drawing", "model",
        )

        fun parse(xml: String): AmScene = AmScene(AmXmlNode.parse(xml))
    }
}
