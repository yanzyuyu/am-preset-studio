package com.amstudio.app

import com.amstudio.engine.AmMigrationBrain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SceneParserTest {
    private fun loadBrain(): AmMigrationBrain {
        val dir = listOf(
            File("src/main/assets/effects"),
            File("app/src/main/assets/effects"),
        ).firstOrNull { it.isDirectory }
            ?: error("assets/effects directory not found")
        return AmMigrationBrain.fromStreams { name -> File(dir, name).inputStream() }
    }

    @Test
    fun loadsFullEffectCatalogAndRuntimeXml() {
        val brain = loadBrain()
        assertTrue("Expected 250+ effects, got ${brain.catalog.definitions.size}", brain.catalog.definitions.size >= 250)
        for (def in brain.catalog.definitions) {
            val xml = def.runtimeXml()
            assertTrue("${def.id} runtimeXml should start with xml header", xml.contains("<effect id=\"absent."))
        }
    }

    @Test
    fun parsesAndMigratesDemoXmlWithoutCrashing() {
        val brain = loadBrain()
        val scene = XmlSceneParser.parse(XmlSceneParser.demoXml(), brain)
        assertEquals(1080, scene.width)
        assertEquals(1920, scene.height)
        assertEquals(60, scene.fps)
        assertTrue(scene.layers.size >= 4)
        val cc = scene.layers.firstOrNull { it.id == "104" }
        assertNotNull(cc)
        assertTrue(cc!!.hasLiftEffect())
        assertTrue(cc.effects.all { it.enabled })
        val migratedXml = scene.migratedRoot?.toXml().orEmpty()
        assertTrue(migratedXml.contains("alightImport=\"true\""))
        assertTrue(migratedXml.contains("id=\"absent.backdrop\""))
        assertTrue(migratedXml.contains("id=\"absent.wavewarp\""))
        assertTrue(migratedXml.contains("id=\"absent.gaussianblur\""))
    }

    @Test
    fun buildEngineXmlPreservesKeyframesAndMigratedEffects() {
        val brain = loadBrain()
        val scene = XmlSceneParser.parse(XmlSceneParser.demoXml(), brain)
        val hero = scene.layers.first { it.id == "102" }
        hero.userOffsetX = 40f
        hero.userOpacity = 0.8f
        val out = XmlSceneParser.buildEngineXml(scene, null)
        assertTrue(out.contains("<kf "))
        assertTrue(out.contains("id=\"absent.wavewarp\""))
        assertTrue(out.contains("id=\"absent.backdrop\""))
        assertTrue(out.contains("v=\"580,900,0\""))
    }

    @Test
    fun treatsLocallyAppliedFalseAsEnabledAndHiddenTrueAsDisabled() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <scene title="FxTest" width="1080" height="1920" fps="60" totalTime="2000">
              <shape id="1" startTime="0" endTime="2000" fillType="color" s=".rect">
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
              <embedScene id="10" label="Group 1" startTime="0" endTime="4000" inTime="0">
                <scene width="1080" height="1920" totalTime="4000">
                  <shape id="11" startTime="0" endTime="2000" fillType="media" fillImage="am:ABC123.png" s=".rect">
                    <property name="size" type="vec2" value="540,960" />
                  </shape>
                </scene>
              </embedScene>
              <shape id="12" startTime="2000" endTime="4000" fillType="media" fillImage="am:ABC123.png" s=".rect">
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
    fun parsesAndMigratesRealDownloadsPresetsIfAvailable() {
        val downloads = File("C:\\Users\\stock\\Downloads")
        if (!downloads.exists()) return
        val xmlFiles = downloads.listFiles { f -> f.isFile && f.name.endsWith(".xml", ignoreCase = true) }.orEmpty()
        val brain = loadBrain()
        for (file in xmlFiles) {
            val raw = file.readText(Charsets.UTF_8)
            val result = brain.migrate(raw)
            assertTrue("${file.name} should convert effects", result.converted.isNotEmpty())
            val scene = XmlSceneParser.parse(raw, brain)
            assertTrue("${file.name} should have layers", scene.layers.isNotEmpty())
            assertTrue("${file.name} should have media slots", scene.collectMediaSlots().isNotEmpty())
            val engineXml = XmlSceneParser.buildEngineXml(scene, null)
            assertTrue("${file.name} should contain alightImport", engineXml.contains("alightImport=\"true\""))
        }
    }
}
