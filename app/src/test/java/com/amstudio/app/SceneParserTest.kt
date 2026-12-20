package com.amstudio.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SceneParserTest {
    @Test
    fun parsesDemoXmlWithoutCrashing() {
        val scene = XmlSceneParser.parse(XmlSceneParser.demoXml())
        assertEquals(1080, scene.width)
        assertEquals(1920, scene.height)
        assertEquals(60, scene.fps)
        assertTrue(scene.layers.size >= 4)
        val cc = scene.layers.firstOrNull { it.id == "master-cc" }
        assertNotNull(cc)
        assertTrue(cc!!.hasLiftEffect())
        assertTrue(cc.effects.all { it.enabled })
    }

    @Test
    fun treatsLocallyAppliedFalseAsEnabledAndHiddenTrueAsDisabled() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <scene title="FxTest" width="1080" height="1920" fps="60" totalTime="2000">
              <shape id="s1" startTime="0" endTime="2000" fillType="color" s=".rect">
                <property name="size" type="vec2" value="540,960" />
                <effect id="com.alightcreative.effects.lift" locallyApplied="false" />
                <effect id="com.alightcreative.effects.wavewarp2" locallyApplied="false" hidden="true" />
                <effect id="com.alightcreative.effects.exposure" locallyApplied="false" />
              </shape>
            </scene>
        """.trimIndent()
        val scene = XmlSceneParser.parse(xml)
        val fx = scene.layers.first().effects
        assertEquals(3, fx.size)
        assertTrue(fx[0].enabled)
        assertEquals("lift", fx[0].id)
        assertFalse(fx[1].enabled)
        assertEquals("wavewarp", fx[1].id)
        assertTrue(fx[2].enabled)
        assertEquals("exposure", fx[2].id)
    }

    @Test
    fun extractsSharePathAndAmMediaSlotsInsideGroups() {
        val url = "Cek preset https://alightcreative.com/am/share/u/G3W9Wo3AyDa2FJWOonU4SIFSpsz1/p/biNhy33lnT-fe05252e8238a0ef keren"
        val extracted = PresetImporter.extractUrlFromText(url)
        assertNotNull(extracted)
        assertEquals(
            "share/u/G3W9Wo3AyDa2FJWOonU4SIFSpsz1/p/biNhy33lnT-fe05252e8238a0ef",
            PresetImporter.extractSharePath(extracted!!),
        )

        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <scene title="GroupTest" width="1080" height="1920" fps="60" totalTime="4000">
              <media uri="am:ABC123.png" filename="ABC123.PNG" type="image/png" width="1080" height="1920" />
              <embedScene id="g1" label="Group 1" startTime="0" endTime="4000" inTime="0">
                <scene width="1080" height="1920" totalTime="4000">
                  <shape id="img1" startTime="0" endTime="2000" fillType="media" fillImage="am:ABC123.png" s=".rect">
                    <property name="size" type="vec2" value="540,960" />
                  </shape>
                </scene>
              </embedScene>
              <shape id="img2" startTime="2000" endTime="4000" fillType="media" fillImage="am:ABC123.png" s=".rect">
                <property name="size" type="vec2" value="540,960" />
              </shape>
            </scene>
        """.trimIndent()
        val scene = XmlSceneParser.parse(xml)
        val slots = scene.collectMediaSlots()
        assertEquals(1, slots.size)
        assertEquals(2, slots.first().layerIds.size)
        assertEquals("abc123.png", slots.first().slotKey)
    }

    @Test
    fun resolvesParentedTransformWithoutNaN() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <scene title="ParentTest" width="1080" height="1920" fps="60" totalTime="2000">
              <nullobj id="n1" startTime="0" endTime="2000">
                <transform>
                  <location value="540,960,0" />
                  <scale value="2,2" />
                  <rotation value="90" />
                </transform>
              </nullobj>
              <shape id="c1" parent="n1" startTime="0" endTime="2000" fillType="color" s=".rect">
                <transform>
                  <location value="100,0,0" />
                  <scale value="0.5,0.5" />
                  <rotation value="0" />
                </transform>
              </shape>
            </scene>
        """.trimIndent()
        val scene = XmlSceneParser.parse(xml)
        val child = scene.layers.first { it.id == "c1" }
        val p = scene.resolveWorldPlacement(scene.layers, child, 500L)
        assertEquals(540f, p.x, 0.5f)
        assertEquals(1160f, p.y, 0.5f)
        assertEquals(1f, p.scaleX, 0.01f)
        assertEquals(90f, p.rotationDeg, 0.01f)
    }

    @Test
    fun parsesRealDownloadsPresetsIfAvailable() {
        val downloads = File("C:\\Users\\stock\\Downloads")
        if (!downloads.exists()) return
        val xmlFiles = downloads.listFiles { f -> f.isFile && f.name.endsWith(".xml", ignoreCase = true) }.orEmpty()
        for (file in xmlFiles) {
            val scene = XmlSceneParser.parse(file.readText(Charsets.UTF_8))
            assertTrue("${file.name} should have layers", scene.layers.isNotEmpty())
            val slots = scene.collectMediaSlots()
            assertTrue("${file.name} should have media slots", slots.isNotEmpty())
            val all = scene.allLayersFlattened()
            for (step in 0..20) {
                val ms = (scene.totalTimeMs * step) / 20L
                for (layer in all) {
                    val p = scene.resolveWorldPlacement(scene.layers, layer, ms)
                    assertTrue(p.x.isFinite() && p.y.isFinite() && p.scaleX.isFinite() && p.opacity.isFinite())
                }
            }
        }
    }
}
