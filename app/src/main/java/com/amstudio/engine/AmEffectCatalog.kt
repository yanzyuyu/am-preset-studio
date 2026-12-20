package com.amstudio.engine

import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.util.Base64
import java.util.Locale

data class AmEffectParam(
    val id: String,
    val label: String,
    val kind: String,
    val default: String,
    val min: Float = -Float.MAX_VALUE,
    val max: Float = Float.MAX_VALUE,
    val step: Float = 0.01f,
    val percent: Boolean = false,
    val options: List<String> = emptyList(),
    val legacyDefault: String? = null,
) {
    val type: String
        get() = when (kind) {
            "point" -> "vec2"
            "wheel" -> "vec3"
            "color" -> "color"
            "switch" -> "bool"
            "text" -> "string"
            else -> "float"
        }

    val missingDefault: String get() = legacyDefault ?: default

    companion object {
        private val Kinds = setOf("float", "angle", "point", "wheel", "color", "switch", "choice", "text")

        fun format(id: String, kind: String, d: Any?): String = when (kind) {
            "point" -> (d as JSONArray).let { formatFloats(floatArrayOf(it.getDouble(0).toFloat(), it.getDouble(1).toFloat())) }
            "wheel" -> (d as JSONArray).let { a ->
                formatFloats(floatArrayOf(a.getDouble(0).toFloat().mod(360f), a.getDouble(1).toFloat().coerceIn(0f, 1f), a.getDouble(2).toFloat().coerceIn(-1f, 1f)))
            }
            "color" -> (d as String).lowercase(Locale.US).let { if (it.length == 7) "#ff" + it.drop(1) else it }
            "switch" -> (d == true || (d as? Number)?.toInt() == 1).toString()
            "text" -> d as String
            else -> formatFloats(floatArrayOf((d as Number).toFloat()))
        }

        fun parse(json: JSONObject): AmEffectParam {
            val id = json.getString("id")
            val kind = json.getString("type")
            require(kind in Kinds) { "$id: unknown type $kind" }
            val d = json.opt("default")
            val default = format(id, kind, d)
            val legacyDefault = if (json.has("legacyDefault")) format(id, kind, json.get("legacyDefault")) else null
            if (kind == "choice") {
                val options = json.getJSONArray("options").let { a -> List(a.length()) { a.getString(it) } }
                return AmEffectParam(id, json.optString("label", id), kind, default, 0f, options.size - 1f, 1f, options = options, legacyDefault = legacyDefault)
            }
            val min = json.optDouble("min", -Float.MAX_VALUE.toDouble()).toFloat()
            val max = json.optDouble("max", Float.MAX_VALUE.toDouble()).toFloat()
            return AmEffectParam(
                id = id,
                label = json.optString("label", id),
                kind = kind,
                default = default,
                min = min,
                max = max,
                step = json.optDouble("step", 0.01).toFloat(),
                percent = json.optBoolean("percent"),
                legacyDefault = legacyDefault,
            )
        }
    }
}

data class AmEffectPass(
    val target: String,
    val sksl: String?,
    val blur: String?,
    val downsample: Int,
    val condition: Pair<String, Float>?,
)

data class AmEffectDefinition(
    val id: String,
    val key: String,
    val name: String,
    val category: String?,
    val params: List<AmEffectParam>,
    val sksl: String? = null,
    val native: Boolean = false,
    val passes: List<AmEffectPass> = emptyList(),
    val images: Map<String, String> = emptyMap(),
    val repeat: String? = null,
    val condition: Pair<String, Float>? = null,
) {
    fun runtimeXml(): String = AmXmlNode(
        "effect",
        listOfNotNull(
            "id" to id,
            sksl?.let { "sksl" to it },
            repeat?.let { "repeat" to it },
            condition?.let { "when" to it.first },
            condition?.let { "above" to it.second.toString() },
        ).toMap(),
        params.map { AmXmlNode("param", mapOf("name" to it.id, "value" to it.missingDefault)) } +
            passes.map { p ->
                AmXmlNode(
                    "pass",
                    listOfNotNull(
                        "target" to p.target,
                        p.sksl?.let { "sksl" to it },
                        p.blur?.let { "blur" to it },
                        "downsample" to "${p.downsample}",
                        p.condition?.let { "when" to it.first },
                        p.condition?.let { "above" to it.second.toString() },
                    ).toMap(),
                )
            } +
            images.map { (name, png) -> AmXmlNode("image", mapOf("name" to name, "png" to png)) },
    ).toXml()

    companion object {
        fun parse(json: JSONObject, openImage: ((String) -> InputStream)?): AmEffectDefinition {
            val key = json.getString("id")
            val category = json.optString("category").takeIf { it.isNotBlank() }
            val paramsArray = json.optJSONArray("params") ?: JSONArray()
            val native = json.optBoolean("native")
            val sksl = json.optString("sksl").takeIf { it.isNotBlank() }
            require(native || sksl != null) { "$key: no shader" }
            val parsedParams = List(paramsArray.length()) { AmEffectParam.parse(paramsArray.getJSONObject(it)) }
            val nameRegex = Regex("[A-Za-z][A-Za-z0-9_]{0,31}")
            val pngRegex = Regex("[a-z0-9_-]+\\.png")
            val numbers = parsedParams.filter { it.kind == "float" || it.kind == "angle" || it.kind == "choice" || it.kind == "switch" }.map { it.id }.toSet()
            fun number(id: String) = id.also { require(it in numbers) { "$key: $it is not a number setting" } }
            fun condition(o: JSONObject?) = o?.let { number(it.getString("param")) to it.getDouble("above").toFloat() }
            val taken = mutableSetOf("image", "backdrop")
            val images = json.optJSONObject("images")?.let { o ->
                o.keys().asSequence().toList().associateWith { n ->
                    require(nameRegex.matches(n) && taken.add(n)) { "$key: image name $n" }
                    val file = o.getString(n)
                    require(pngRegex.matches(file) && openImage != null) { "$key: missing image $file" }
                    val bytes = openImage(file).use { it.readBytes() }
                    Base64.getEncoder().encodeToString(bytes)
                }
            }.orEmpty()
            val passes = (json.optJSONArray("passes") ?: JSONArray()).let { arr ->
                List(arr.length()) { i ->
                    val p = arr.getJSONObject(i)
                    val target = p.getString("target")
                    val passSksl = p.optString("sksl").takeIf { it.isNotBlank() }
                    val passBlur = p.optString("blur").takeIf { it.isNotBlank() }
                    val downsample = p.optInt("downsample", 1).coerceIn(1, 8)
                    val passCond = condition(p.optJSONObject("when"))
                    AmEffectPass(target, passSksl, passBlur, downsample, passCond)
                }
            }
            val repeat = json.optString("repeat").takeIf { it.isNotBlank() }
            val cond = condition(json.optJSONObject("when"))
            return AmEffectDefinition(
                id = "absent.$key",
                key = key,
                name = json.optString("name", key),
                category = category,
                params = parsedParams,
                sksl = if (native) null else sksl,
                native = native,
                passes = passes,
                images = images,
                repeat = repeat,
                condition = cond,
            )
        }
    }
}

class AmEffectCatalog(val definitions: List<AmEffectDefinition>) {
    private val byId = definitions.associateBy { it.id }

    fun find(id: String): AmEffectDefinition? = byId[id]

    companion object {
        fun parse(open: (String) -> InputStream): AmEffectCatalog {
            fun text(path: String) = open(path).bufferedReader().use { it.readText() }
            val keys = JSONArray(text("index.json"))
            val defs = List(keys.length()) { keys.getString(it) }.mapNotNull { key ->
                runCatching { AmEffectDefinition.parse(JSONObject(text("$key.json")), open) }.getOrNull()
            }
            return AmEffectCatalog(defs)
        }
    }
}
