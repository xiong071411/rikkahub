package me.rerere.rikkahub.data.sync.v2

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import me.rerere.ai.core.ReasoningLevel
import me.rerere.rikkahub.data.datastore.DisplaySetting
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SyncServerConfig
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.utils.JsonInstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.uuid.Uuid

class SyncSettingsContractTest {
    @OptIn(ExperimentalSerializationApi::class)
    @Test
    fun `every settings field must declare its sync policy`() {
        val descriptor = Settings.serializer().descriptor
        val actual = (0 until descriptor.elementsCount).map { descriptor.getElementName(it) }.toSet() + "init"
        assertEquals(emptySet<String>(), SyncSettingsContract.sharedFields.intersect(SyncSettingsContract.localOnlyFields.keys))
        assertEquals(actual, SyncSettingsContract.sharedFields + SyncSettingsContract.localOnlyFields.keys)
        assertTrue(SyncSettingsContract.localOnlyFields.values.all { it.isNotBlank() })
    }

    @Test
    fun `new device receives all shared settings while keeping device credentials and local font sizes`() {
        val source = Settings(
            dynamicColor = false, themeId = "my-theme",
            displaySetting = DisplaySetting(
                messageJumperOnLeft = true,
                showMessageJumper = false,
                fontSizeRatio = 1.3f,
                messageBlockTitleFontSizeRatio = 1.5f,
                compactConversationMap = true,
                autoHideStudyTopBar = true,
                disableAutoShowIme = true,
                enableReadingResume = false,
                enableChemicalStructureRendering = true,
            ),
            fastModelReasoningLevel = ReasoningLevel.HIGH,
            memoryMergeModelId = Uuid.random(), memoryMergeFallbackModelId = Uuid.random(), learningMemorySearch = false,
            memoryModelId = Uuid.random(), memoryModelReasoningLevel = ReasoningLevel.HIGH,
            serverMemoryConsolidation = false,
            imageGenerationModelId = Uuid.random(), translateModeId = Uuid.random(), translateThinkingBudget = 2048,
            ocrModelId = Uuid.random(), searchServiceSelected = 1,
            enableAutoCompress = true, autoCompressThreshold = 0.9f,
            selectedTTSProviderId = Uuid.random(), selectedASRProviderId = Uuid.random(),
            enableTitleDatePrefix = true,
            titlePrompt = "", webServerAccessPassword = "source-private-password",
        )
        val target = Settings(
            displaySetting = DisplaySetting(
                fontSizeRatio = 0.85f,
                messageBlockTitleFontSizeRatio = 0.75f,
                compactConversationMap = false,
                autoHideStudyTopBar = false,
                disableAutoShowIme = false,
            ),
            syncServerConfig = SyncServerConfig(authToken = "target-only-token"),
            webServerAccessPassword = "target-private",
        )
        val extras = SyncSettingsContract.buildExtraSettings(source, JsonInstant, null)
        val changes = extras.map { (key, payload) -> SyncSettingsContract.Change("extra_setting", key, "upsert", payload) }
        val actual = SyncSettingsContract.applyChanges(target, changes, JsonInstant, File("/device/files"))
        val expectedJson = JsonInstant.encodeToJsonElement(source).jsonObject
        val actualJson = JsonInstant.encodeToJsonElement(actual).jsonObject
        (SyncSettingsContract.sharedFields - setOf("assistants", "providers", "displaySetting")).forEach { field ->
            assertEquals(field, expectedJson[field], actualJson[field])
        }
        val expectedDisplayWithoutFontSize = expectedJson.getValue("displaySetting").jsonObject
            .filterKeys { it !in SyncSettingsContract.localOnlyDisplayFields }
        val actualDisplayWithoutFontSize = actualJson.getValue("displaySetting").jsonObject
            .filterKeys { it !in SyncSettingsContract.localOnlyDisplayFields }
        assertEquals(expectedDisplayWithoutFontSize, actualDisplayWithoutFontSize)

        assertEquals(target.syncServerConfig, actual.syncServerConfig)
        assertEquals("target-private", actual.webServerAccessPassword)
        assertFalse(extras.values.joinToString().contains("source-private-password"))
        assertFalse(extras.getValue(SyncSettingsContract.PREFERENCES_KEY).contains("fontSizeRatio"))
        assertFalse(extras.getValue(SyncSettingsContract.PREFERENCES_KEY).contains("messageBlockTitleFontSizeRatio"))
        assertFalse(extras.getValue(SyncSettingsContract.PREFERENCES_KEY).contains("compactConversationMap"))
        assertFalse(extras.getValue(SyncSettingsContract.PREFERENCES_KEY).contains("autoHideStudyTopBar"))
        assertFalse(extras.getValue(SyncSettingsContract.PREFERENCES_KEY).contains("disableAutoShowIme"))
        assertEquals(0.85f, actual.displaySetting.fontSizeRatio, 0.0001f)
        assertEquals(0.75f, actual.displaySetting.messageBlockTitleFontSizeRatio, 0.0001f)
        assertFalse(actual.displaySetting.compactConversationMap)
        assertFalse(actual.displaySetting.autoHideStudyTopBar)
        assertFalse(actual.displaySetting.disableAutoShowIme)
        assertTrue(actual.displaySetting.messageJumperOnLeft)
        assertFalse(actual.displaySetting.enableReadingResume)
        assertTrue(actual.displaySetting.enableChemicalStructureRendering)
    }

    @Test
    fun `legacy cloud preferences carrying fontSizeRatio do not overwrite local device font sizes`() {
        val current = Settings(
            displaySetting = DisplaySetting(
                showMessageJumper = true,
                fontSizeRatio = 0.9f,
                messageBlockTitleFontSizeRatio = 1.25f,
                compactConversationMap = true,
                autoHideStudyTopBar = true,
                disableAutoShowIme = true,
            ),
        )
        val legacyPayload = """{"displaySetting":{"showMessageJumper":false,"fontSizeRatio":1.75,"messageBlockTitleFontSizeRatio":1.8,"compactConversationMap":false,"autoHideStudyTopBar":false,"disableAutoShowIme":false}}"""
        val result = SyncSettingsContract.applyChanges(
            current,
            listOf(SyncSettingsContract.Change("extra_setting", SyncSettingsContract.PREFERENCES_KEY, "upsert", legacyPayload)),
            JsonInstant,
            File("/files"),
        )
        assertFalse(result.displaySetting.showMessageJumper)
        assertEquals(0.9f, result.displaySetting.fontSizeRatio, 0.0001f)
        assertEquals(1.25f, result.displaySetting.messageBlockTitleFontSizeRatio, 0.0001f)
        assertTrue(result.displaySetting.compactConversationMap)
        assertTrue(result.displaySetting.autoHideStudyTopBar)
        assertTrue(result.displaySetting.disableAutoShowIme)
    }

    @Test
    fun `partial preferences preserve missing fields and reject local fields`() {
        val current = Settings(themeId = "keep", webServerAccessPassword = "device-secret")
        val result = SyncSettingsContract.applyChanges(current, listOf(
            SyncSettingsContract.Change("extra_setting", SyncSettingsContract.PREFERENCES_KEY, "upsert", """{"dynamicColor":false,"webServerAccessPassword":"injected"}"""),
        ), JsonInstant, File("/files"))
        assertEquals("keep", result.themeId)
        assertEquals("device-secret", result.webServerAccessPassword)
        assertFalse(result.dynamicColor)
    }
}
